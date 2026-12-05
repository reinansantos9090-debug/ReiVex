package com.reivex.browser.medialibrary.archive

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Base64
import java.util.concurrent.CancellationException

class SafeSevenZReaderTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun readsLzma2AndOnlyStagesSelectedRegularFilesWithSanitizedDisplayPaths() {
        val archive = writeArchive(
            listOf(
                Fixture("Áudio", directory = true),
                Fixture("Áudio/áudio.ogg", "not selected"),
                Fixture("Áudio/vi\u0301deo.mp4", "selected data"),
                Fixture("empty.txt"),
            ),
            SevenZMethod.LZMA2,
        )
        val cache = temp.newFolder()
        val reviewed = SafeSevenZReader.catalogue(archive)
        assertEquals(listOf("Áudio", "Áudio/áudio.ogg", "Áudio/vídeo.mp4", "empty.txt"), reviewed.map { it.name })
        assertTrue(reviewed.first().directory)
        assertEquals("selected data".length.toLong(), reviewed[2].size)
        SafeSevenZReader.stage(archive, reviewed, setOf(2, 3), cache).use { result ->
            assertEquals(listOf(2, 3), result.files.map { it.entry.index })
            val selected = result.files.first()
            assertArrayEquals("selected data".toByteArray(), selected.file.readBytes())
            assertArrayEquals(byteArrayOf(), result.files.last().file.readBytes())
            assertEquals("part-2.data", selected.file.name)
            assertFalse(File(cache, "Áudio").exists())
            assertEquals(2, selected.file.parentFile?.list()?.size)
        }
        assertTrue(cache.list().orEmpty().isEmpty())
    }

    @Test
    fun readsAnOfficialSolidLzma2ArchiveWithAnEncodedHeaderAndSkipsUnselectedOutput() {
        // Generated from two short public-domain fixture strings with official 7-Zip 26.06:
        // -mx=3 -m0=LZMA2 -ms=on -mmt=1 -mtm=off -mta=off -mtc=off -mhc=on
        val data = "N3q8ryccAASF2FlUkAAAAAAAAAAgAAAAAAAAAPB4SSjgAHAAM10AMxpKrAxyv2Kfb0KieejhIchMkLiKk7fBMp7zdP" +
            "VSnOwwMc8vAhxaGPKvyno2Q7+4otAAAAAAgTMHrg/Rp0+UoJCgd17FQBib5dyoWGEb5SRpkr58o6mHUIj+e3KIGP1/" +
            "iCSydwtNMepRwXUpTOgl4m/3Rtei9wagemSfBiRCcgO/HPsZMvtFoAAXBjsBCVUABwsBAAEjAwEBBV0AEAAADGYKAS" +
            "s7z6kAAA=="
        val archive = temp.newFile().apply { writeBytes(Base64.getDecoder().decode(data)) }
        val reviewed = SafeSevenZReader.catalogue(archive)
        assertEquals(listOf("alpha.txt", "beta.txt"), reviewed.map { it.name })
        assertEquals(listOf(0x26e43b7aL, 0x622efeecL), reviewed.map { it.crc32 })
        val cache = temp.newFolder()
        SafeSevenZReader.stage(archive, reviewed, setOf(1), cache).use { staged ->
            assertEquals(1, staged.files.size)
            assertEquals("second authorized sample: 012345678901234567890123456789\n", staged.files.single().file.readText())
        }
        assertTrue(cache.list().orEmpty().isEmpty())
    }

    @Test
    fun rejectsInvalidAndCollidingPathsAndUnsupportedSpecialItemsBeforeStaging() {
        for (entries in listOf(
            listOf(Fixture("../outside", "x")),
            listOf(Fixture("/absolute", "x")),
            listOf(Fixture("part\\section", "x")),
            listOf(Fixture("part", "a"), Fixture("part/section", "b")),
            listOf(Fixture("PHOTO/a", "a"), Fixture("photo/b", "b")),
            listOf(Fixture("cafe\u0301/x", "a"), Fixture("café/y", "b")),
            listOf(Fixture("link", "destination", attributes = 0xa1ff8000.toInt())),
            listOf(Fixture("reparse", "x", attributes = 0x400)),
            listOf(Fixture(List(17) { "nested" }.joinToString("/") + "/file", "x")),
        )) {
            val archive = writeArchive(entries)
            assertThrows(IllegalArgumentException::class.java) { SafeSevenZReader.catalogue(archive) }
        }
    }

    @Test
    fun rejectsTruncatedEnvelopeOversizedSourceAndExcessiveCatalogue() {
        val complete = writeArchive(listOf(Fixture("name", "actual body")))
        val truncated = temp.newFile().apply { writeBytes(complete.readBytes().dropLast(8).toByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { SafeSevenZReader.catalogue(truncated) }
        val huge = temp.newFile()
        RandomAccessFile(huge, "rw").use { it.setLength(SafeSevenZReader.MAX_SOURCE_BYTES + 1L) }
        assertThrows(IllegalArgumentException::class.java) { SafeSevenZReader.catalogue(huge) }
        val tooMany = writeArchive(List(SafeSevenZReader.MAX_ENTRIES + 1) { Fixture("source-$it") })
        assertThrows(IllegalArgumentException::class.java) { SafeSevenZReader.catalogue(tooMany) }
    }

    @Test
    fun corruptionOfAnUnselectedMemberFailsAndCleansAlreadyStagedPayload() {
        val archive = writeArchive(listOf(Fixture("first", "keep"), Fixture("second", "corrupt")))
        val reviewed = SafeSevenZReader.catalogue(archive)
        assertTrue(reviewed.all { it.crc32 == null }) // Commons exposes these CRCs only at the folder level.
        RandomAccessFile(archive, "rw").use {
            // Generated COPY fixture contents start after the fixed signature envelope.
            it.seek(32L + "keep".length)
            val original = it.readUnsignedByte()
            it.seek(32L + "keep".length)
            it.writeByte(original xor 1)
        }
        val cache = temp.newFolder()
        assertThrows(IOException::class.java) { SafeSevenZReader.stage(archive, reviewed, setOf(0), cache) }
        assertTrue(cache.list().orEmpty().isEmpty())
    }

    @Test
    fun cancellationCleansOwnedPathsButDoesNotRemoveUnrelatedCacheFiles() {
        val archive = writeArchive(listOf(Fixture("original", "keep")))
        val reviewed = SafeSevenZReader.catalogue(archive)
        val cache = temp.newFolder()
        val unrelated = File(cache, "other.data").apply { writeText("unrelated") }
        assertThrows(CancellationException::class.java) {
            SafeSevenZReader.stage(archive, reviewed, setOf(0), cache) {
                if (cache.listFiles().orEmpty().any { directory -> directory.list().orEmpty().isNotEmpty() }) {
                    throw CancellationException("Cancellation fixture")
                }
            }
        }
        assertEquals(listOf("other.data"), cache.list().orEmpty().toList())
        assertEquals("unrelated", unrelated.readText())
    }

    @Test
    fun refusesAStaleReviewAndDirectorySelectionBeforeStaging() {
        val first = writeArchive(listOf(Fixture("first", "original")))
        val different = writeArchive(listOf(Fixture("first", "different")))
        val reviewed = SafeSevenZReader.catalogue(first)
        val cache = temp.newFolder()
        assertThrows(IllegalArgumentException::class.java) {
            SafeSevenZReader.stage(different, reviewed, setOf(0), cache)
        }
        val directoryOnly = writeArchive(listOf(Fixture("directory", directory = true)))
        val dirs = SafeSevenZReader.catalogue(directoryOnly)
        assertThrows(IllegalArgumentException::class.java) {
            SafeSevenZReader.stage(directoryOnly, dirs, setOf(0), cache)
        }
        assertTrue(cache.list().orEmpty().isEmpty())
    }

    @Test
    fun refusesPasswordProtectedPayloadWithoutTryingAnyPassword() {
        val archive = temp.newFile()
        SevenZOutputFile(archive, "owned-fixture".toCharArray()).use {
            it.setContentCompression(SevenZMethod.COPY)
            writeEntry(it, Fixture("protected", "local fixture"))
        }
        val cache = temp.newFolder()
        assertThrows(IllegalArgumentException::class.java) { SafeSevenZReader.catalogue(archive) }
        assertTrue(cache.list().orEmpty().isEmpty())
    }

    @Test
    fun rejectsAComplexCoderChainBeforeBuildingItsDecoders() {
        val archive = temp.newFile()
        SevenZOutputFile(archive).use {
            it.setContentMethods(listOf(
                SevenZMethodConfiguration(SevenZMethod.LZMA2),
                SevenZMethodConfiguration(SevenZMethod.COPY),
            ))
            writeEntry(it, Fixture("chained-methods", "generated data"))
        }
        assertThrows(IllegalArgumentException::class.java) { SafeSevenZReader.catalogue(archive) }
    }

    private data class Fixture(
        val name: String,
        val body: String = "",
        val directory: Boolean = false,
        val attributes: Int? = null,
    )

    private fun writeArchive(fixtures: List<Fixture>, method: SevenZMethod = SevenZMethod.COPY): File =
        temp.newFile().also { file ->
            SevenZOutputFile(file).use { archive ->
                archive.setContentCompression(method)
                fixtures.forEach { writeEntry(archive, it) }
            }
        }

    private fun writeEntry(archive: SevenZOutputFile, fixture: Fixture) {
        archive.putArchiveEntry(SevenZArchiveEntry().apply {
            name = fixture.name
            isDirectory = fixture.directory
            fixture.attributes?.let {
                windowsAttributes = it
                hasWindowsAttributes = true
            }
        })
        if (fixture.body.isNotEmpty()) archive.write(fixture.body.toByteArray())
        archive.closeArchiveEntry()
    }
}
