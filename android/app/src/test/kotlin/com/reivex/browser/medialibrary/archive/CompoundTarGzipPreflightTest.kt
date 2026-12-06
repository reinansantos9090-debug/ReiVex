package com.reivex.browser.medialibrary.archive

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipException

class CompoundTarGzipPreflightTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun recognizesOnlyCompoundTarSuffixes() {
        assertTrue(CompoundTarGzipPreflight.matches("project.TAR.GZ"))
        assertTrue(CompoundTarGzipPreflight.matches("project.tGz"))
        assertFalse(CompoundTarGzipPreflight.matches("project.gz"))
        assertFalse(CompoundTarGzipPreflight.matches("project.tar"))
        assertFalse(CompoundTarGzipPreflight.matches("project.tgz.zip"))
    }

    @Test fun stagesExactlyTheVerifiedTarAndReturnsItsStrictPlan() {
        val source = tar("file.txt")
        val stage = temp.newFile()
        val plan = prepare(gzip(source), stage, outputLimit = source.size.toLong())
        assertEquals(listOf("file.txt"), plan.map(TarPlannedEntry::name))
        assertEquals(1L, plan.single().size)
        assertArrayEquals(source, stage.readBytes())
        assertEquals(listOf(stage.name), temp.root.list()?.toList())
    }

    @Test fun damagedGzipTrailerFailsBeforeUnsafeTarCanBeAcceptedOrPlanned() {
        val compressed = gzip(tar("../outside")).apply {
            this[size - 8] = (this[size - 8].toInt() xor 0x01).toByte()
        }
        assertThrows(ZipException::class.java) { prepare(compressed, temp.newFile()) }
    }

    @Test fun rejectsUnsafeTypesPathsAndTruncatedTarInsideValidGzip() {
        assertThrows(IllegalArgumentException::class.java) { prepare(gzip(tar("../outside")), temp.newFile()) }
        assertThrows(IllegalArgumentException::class.java) { prepare(gzip(tar("linked", '2')), temp.newFile()) }
        assertThrows(IllegalArgumentException::class.java) { prepare(gzip(tar("pax", 'x')), temp.newFile()) }
        assertThrows(EOFException::class.java) { prepare(gzip(tar("file.txt").copyOf(700)), temp.newFile()) }
    }

    @Test fun appliesBothByteLimitsAndKeepsInputPreserved() {
        val source = tar("file.txt")
        val compressed = gzip(source)
        val baseline = compressed.copyOf()
        assertThrows(GzipExtractionLimit::class.java) {
            prepare(compressed, temp.newFile(), outputLimit = source.size - 1L)
        }
        assertThrows(GzipExtractionLimit::class.java) {
            prepare(compressed, temp.newFile(), compressedLimit = compressed.size - 1L)
        }
        assertArrayEquals(baseline, compressed)
    }

    @Test fun propagatesCancellationAndOneOverallDeadline() {
        val compressed = gzip(tar("file.txt"))
        val stage = temp.newFile()
        assertThrows(CancellationException::class.java) {
            prepare(compressed, stage, checkActive = { throw CancellationException("cancelled") })
        }
        assertEquals(0L, stage.length())
        var tick = 0
        assertThrows(GzipExtractionTimeout::class.java) {
            prepare(compressed, stage, now = {
                if (tick++ == 0) 0L else GzipDocumentExtractor.MAX_DURATION_NANOS + 1L
            })
        }
    }

    @Test fun refusesAnExistingNonemptyStageWithoutOverwritingIt() {
        val stage = temp.newFile().apply { writeText("preserve") }
        assertThrows(IllegalArgumentException::class.java) { prepare(gzip(tar("file.txt")), stage) }
        assertEquals("preserve", stage.readText())
    }

    private fun prepare(
        compressed: ByteArray,
        stage: File,
        outputLimit: Long = SafeTarPolicy.MAX_ARCHIVE_BYTES,
        compressedLimit: Long = GzipDocumentExtractor.MAX_COMPRESSED_BYTES,
        now: () -> Long = { 0L },
        checkActive: () -> Unit = {},
    ): List<TarPlannedEntry> = compressed.inputStream().use {
        CompoundTarGzipPreflight.prepare(it, stage, outputLimit, 0L, checkActive, now, compressedLimit)
    }

    private fun gzip(bytes: ByteArray): ByteArray = ByteArrayOutputStream().let { out ->
        GZIPOutputStream(out).use { it.write(bytes) }
        out.toByteArray()
    }

    private fun tar(name: String, type: Char = '0'): ByteArray {
        val header = ByteArray(512)
        fun field(offset: Int, text: String) = text.toByteArray(Charsets.US_ASCII).copyInto(header, offset)
        field(0, name)
        field(100, "0000644\u0000")
        field(108, "0000000\u0000")
        field(116, "0000000\u0000")
        field(124, "00000000001\u0000")
        field(136, "00000000000\u0000")
        field(148, "        ")
        header[156] = type.code.toByte()
        field(257, "ustar\u0000")
        field(263, "00")
        field(148, header.sumOf { it.toInt() and 0xff }.toString(8).padStart(6, '0') + "\u0000 ")
        return header + ByteArray(512).also { it[0] = 'x'.code.toByte() } + ByteArray(1024)
    }
}
