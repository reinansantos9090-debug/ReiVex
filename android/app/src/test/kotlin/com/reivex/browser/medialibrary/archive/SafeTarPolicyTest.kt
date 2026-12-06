package com.reivex.browser.medialibrary.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class SafeTarPolicyTest {
    @Test fun acceptsUtf8UstarDirectoryAndFile() {
        val plan = SafeTarPolicy.plan(fixture(
            Entry("資料/", "", '5', ""),
            Entry("arquivo.txt", "資料", '0', "olá"),
        ).inputStream())
        assertEquals(listOf("資料/" to true, "資料/arquivo.txt" to false),
            plan.map { (it.name + if (it.directory) "/" else "") to it.directory })
        assertEquals(4L, plan.last().size)
    }

    @Test fun rejectsBadChecksumAndTruncatedData() {
        val good = fixture(Entry("a.txt", "", '0', "abc"))
        val bad = good.copyOf().also { it[0] = 'b'.code.toByte() }
        assertThrows(IllegalArgumentException::class.java) { SafeTarPolicy.plan(bad.inputStream()) }
        assertThrows(java.io.EOFException::class.java) { SafeTarPolicy.plan(good.copyOfRange(0, 700).inputStream()) }
    }

    @Test fun rejectsUnsafeTypesNamesAndExtensions() {
        assertThrows(IllegalArgumentException::class.java) { SafeTarPolicy.plan(fixture(Entry("../escape", "", '0', "x")).inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { SafeTarPolicy.plan(fixture(Entry("link", "", '2', "")).inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { SafeTarPolicy.plan(fixture(Entry("pax", "", 'x', "")).inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { SafeTarPolicy.plan(fixture(Entry("A", "", '0', "1"), Entry("a", "", '0', "2")).inputStream()) }
        assertThrows(IllegalArgumentException::class.java) { SafeTarPolicy.plan(fixture(Entry("same", "", '0', "x"), Entry("same/", "", '5', "")).inputStream()) }
    }

    @Test fun rejectsUnicodeNormalizationCollision() {
        assertThrows(IllegalArgumentException::class.java) {
            SafeTarPolicy.plan(fixture(Entry("café", "", '0', "a"), Entry("cafe\u0301", "", '0', "b")).inputStream())
        }
    }

    @Test fun rejectsDifferentlySpelledCaseAndUnicodeDirectoryPrefixes() {
        assertThrows(IllegalArgumentException::class.java) {
            SafeTarPolicy.plan(fixture(Entry("one", "Dir", '0', "a"), Entry("two", "dir", '0', "b")).inputStream())
        }
        assertThrows(IllegalArgumentException::class.java) {
            SafeTarPolicy.plan(fixture(Entry("one", "e\u0301", '0', "a"), Entry("two", "é", '0', "b")).inputStream())
        }
    }

    @Test fun enforcesEntryAndTotalLimitsBeforeExtraction() {
        val huge = header("big", "", '0', SafeTarPolicy.MAX_ENTRY_BYTES + 1, checksum = true) + ByteArray(1024)
        assertThrows(IllegalArgumentException::class.java) { SafeTarPolicy.plan(huge.inputStream()) }
    }

    @Test fun cleanupPolicyOnlyDeletesVerifiedRegularCreatedFiles() {
        assertEquals(true, TarCleanupPolicy.mayDeleteFile("created", "created", true))
        assertEquals(false, TarCleanupPolicy.mayDeleteFile("created", "replacement", true))
        assertEquals(false, TarCleanupPolicy.mayDeleteFile("created", null, true))
        assertEquals(false, TarCleanupPolicy.mayDeleteFile("created", "created", false))
    }

    @Test fun outputIdentityPolicyRejectsAliasesAndUntrackedDirectories() {
        assertEquals(true, TarOutputIdentityPolicy.isNewUnique("provider:child-2", "provider:source", setOf("provider:child-1")))
        assertEquals(false, TarOutputIdentityPolicy.isNewUnique("provider:source", "provider:source", emptySet()))
        assertEquals(false, TarOutputIdentityPolicy.isNewUnique("provider:child-1", "provider:source", setOf("provider:child-1")))
        assertEquals(false, TarOutputIdentityPolicy.isNewUnique(null, "provider:source", emptySet()))
        assertEquals(true, TarOutputIdentityPolicy.matchesCreatedDirectory("provider:dir", "provider:dir", true))
        assertEquals(false, TarOutputIdentityPolicy.matchesCreatedDirectory(null, "provider:dir", true))
        assertEquals(false, TarOutputIdentityPolicy.matchesCreatedDirectory("provider:dir", "provider:foreign", true))
        assertEquals(false, TarOutputIdentityPolicy.matchesCreatedDirectory("provider:file", "provider:file", false))
    }

    @Test fun spoolIsExactAndBounded() {
        val sourceBytes = fixture(Entry("note.txt", "", '0', "snapshot"))
        val staged = ByteArrayOutputStream()
        val tee = TarSpoolingInputStream(ByteArrayInputStream(sourceBytes), staged, sourceBytes.size.toLong(), {})
        val plan = SafeTarPolicy.plan(tee)
        assertEquals(1, plan.size)
        assertEquals(sourceBytes.size.toLong(), tee.copiedBytes)
        assertEquals(sourceBytes.toList(), staged.toByteArray().toList())
        assertThrows(TarExtractionLimit::class.java) {
            TarSpoolingInputStream(ByteArrayInputStream(sourceBytes), ByteArrayOutputStream(), sourceBytes.size - 1L, {})
                .readBytes()
        }
    }

    private data class Entry(val name: String, val prefix: String, val type: Char, val body: String)

    private fun fixture(vararg entries: Entry): ByteArray {
        val out = ByteArrayOutputStream()
        entries.forEach { entry ->
            val bytes = entry.body.toByteArray(Charsets.UTF_8)
            out.write(header(entry.name, entry.prefix, entry.type, bytes.size.toLong(), checksum = true))
            out.write(bytes)
            repeat(((512 - bytes.size % 512) % 512)) { out.write(0) }
        }
        out.write(ByteArray(1024))
        return out.toByteArray()
    }

    private fun header(name: String, prefix: String, type: Char, size: Long, checksum: Boolean): ByteArray {
        val h = ByteArray(512)
        field(h, 0, 100, name)
        octal(h, 100, 8, 420)
        octal(h, 108, 8, 0)
        octal(h, 116, 8, 0)
        octal(h, 124, 12, size)
        octal(h, 136, 12, 0)
        for (i in 148..155) h[i] = 32
        h[156] = type.code.toByte()
        field(h, 257, 6, "ustar\u0000")
        field(h, 263, 2, "00")
        field(h, 345, 155, prefix)
        if (checksum) {
            val sum = h.sumOf { it.toInt() and 0xff }
            val text = sum.toString(8).padStart(6, '0')
            field(h, 148, 6, text)
            h[154] = 0
            h[155] = 32
        }
        return h
    }

    private fun field(target: ByteArray, offset: Int, length: Int, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size <= length)
        bytes.copyInto(target, offset)
    }
    private fun octal(target: ByteArray, offset: Int, length: Int, value: Long) {
        val text = value.toString(8).padStart(length - 1, '0')
        field(target, offset, length, text + "\u0000")
    }
}
