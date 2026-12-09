package com.reivex.browser.filehub.sftp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SftpReadPolicyTest {
    @Test fun fingerprintVerifiesExactKeyHostAndPort() {
        val key = byteArrayOf(0, 12, -42, 2)
        val pin = fingerprint(key)
        val endpoint = requireNotNull(SftpEndpoint.parse("Example.ORG", "2222", pin))
        assertEquals("example.org", endpoint.host)
        assertTrue(endpoint.matches("[example.org]:2222", key))
        assertFalse(endpoint.matches("[example.org]:22", key))
        assertFalse(endpoint.matches("[another.example]:2222", key))
        assertFalse(endpoint.matches("[example.org]:2222", key + 1.toByte()))
    }

    @Test fun rejectsMalformedEndpointAndPin() {
        val pin = fingerprint(byteArrayOf(1))
        listOf("sftp://example.org", "user@example.org", "example.org/a", "example.org#x").forEach {
            assertNull(SftpEndpoint.parse(it, "22", pin))
        }
        assertNull(SftpEndpoint.parse("example.org", "0", pin))
        assertNull(SftpEndpoint.parse("example.org", "65536", pin))
        assertNull(SftpEndpoint.parse("example.org", "22", "MD5:" + "00:".repeat(16)))
        assertNull(SftpEndpoint.parse("example.org", "22", "SHA256:" + "A".repeat(42) + "B"))
        assertEquals("[::1]:22", SftpEndpoint.parse("[::1]", "22", pin)?.pinScope)
    }

    @Test fun pathUsesSegmentBoundariesAndRejectsAmbiguousNames() {
        val root = path("/home/files")
        assertFalse(root.contains(path("/home/files-other")))
        assertTrue(root.contains(path("/home/files/day")))
        assertNull(path("/home/files-other").parentWithin(root))
        assertNull(root.parentWithin(root))
        assertEquals(root, path("/home/files/day").parentWithin(root))
        listOf(".", "..", "a/b", "a\\b", "x*y", "x?y", "bad\u0000name", "bad\uD800", "bad\u202Ename",
            "x".repeat(256)).forEach {
            assertNull("Name should not escape literal interpretation", root.child(it))
        }
        assertNull(SftpPath.parse("home/files"))
        assertNull(SftpPath.parse("/home//files"))
        assertNull(SftpPath.parse("/home/files/../secret"))
        assertEquals("/home/files/relatório 🎬.txt", root.child("relatório 🎬.txt")?.absolute)
    }

    @Test fun neverQueriesOutsideRootOrNavigatesThroughSymlinks() {
        val transport = Fixture()
        val files = SftpScopedFiles(transport, path("/shared"))
        assertFailure(SftpFailure.PATH) { files.list(path("/shared-alias")) }
        assertTrue(transport.inspected.isEmpty())

        transport.attributes["/shared/indirect"] = SftpAttributes(SftpAttributes.Type.UNSUPPORTED)
        transport.attributes["/shared/indirect/sub"] = dir
        assertFailure(SftpFailure.PATH) { files.list(path("/shared/indirect/sub")) }
        assertFalse("/shared/indirect/sub" in transport.inspected)
        assertEquals(0, transport.listCalls)

        transport.attributes["/shared/alias"] = dir
        transport.remapped["/shared/alias"] = "/outside"
        assertFailure(SftpFailure.PATH) { files.list(path("/shared/alias")) }
        assertEquals(0, transport.listCalls)
    }

    @Test fun boundsLargeListingsAndSkipsDuplicateAndUnsupportedEntries() {
        val transport = Fixture().apply {
            children = sequenceOf(
                ".." to dir, "linked" to SftpAttributes(SftpAttributes.Type.UNSUPPORTED),
                "dup.bin" to file, "dup.bin" to file, "folder" to dir,
            ) + (0..8_000).asSequence().map { "file-$it.txt" to file }
        }
        val result = SftpScopedFiles(transport, path("/shared")).list(path("/shared"))
        assertEquals(500, result.entries.size)
        assertEquals("folder", result.entries.first().name)
        assertTrue(result.truncated)
        assertEquals(500, result.entries.map { it.name }.toSet().size)
        assertFalse(result.entries.any { it.name == "linked" })
        assertTrue(transport.visited < 510)
    }

    @Test fun limitsScanEvenWhenNoEntryIsDisplayable() {
        val transport = Fixture().apply { children = generateSequence { ".." to dir } }
        val result = SftpScopedFiles(transport, path("/shared")).list(path("/shared"))
        assertEquals(4_001, transport.visited)
        assertTrue(result.truncated)
        assertTrue(result.entries.isEmpty())
    }

    @Test fun checksReviewedFileBeforeOpeningDestination() {
        val transport = Fixture()
        val files = SftpScopedFiles(transport, path("/shared"))
        transport.attributes["/shared/item.txt"] = file.copy(size = 4)
        assertFailure(SftpFailure.CHANGED) { files.save(entry, { error("must not create sink") }, {}, {}) }
        assertEquals(0, transport.opens)

        transport.attributes["/shared/item.txt"] = SftpAttributes(SftpAttributes.Type.UNSUPPORTED)
        assertFailure(SftpFailure.PATH) { files.save(entry, { error("must not create sink") }, {}, {}) }
        assertEquals(0, transport.opens)
    }

    @Test fun revalidatesImmediatelyAfterOpenBeforeWritingAnyBytes() {
        val transport = Fixture().apply { afterOpen = { remapped["/shared/item.txt"] = "/other" } }
        val files = SftpScopedFiles(transport, path("/shared"))
        assertFailure(SftpFailure.PATH) { files.save(entry, { error("must not create sink") }, {}, {}) }
        assertEquals(1, transport.opens)
    }

    @Test fun writesExactlyTheExpectedSizeAndRejectsTruncationAndGrowth() {
        val fixture = Fixture()
        val files = SftpScopedFiles(fixture, path("/shared"))
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Long>()
        assertEquals(3L, files.save(entry, { output }, {}, progress::add))
        assertArrayEquals("abc".toByteArray(), output.toByteArray())
        assertEquals(listOf(3L), progress)

        fixture.payload = "ab".toByteArray()
        assertFailure(SftpFailure.CHANGED) { files.save(entry, { ByteArrayOutputStream() }, {}, {}) }
        fixture.payload = "abcd".toByteArray()
        assertFailure(SftpFailure.CHANGED) { files.save(entry, { ByteArrayOutputStream() }, {}, {}) }
    }

    @Test fun checksCancellationBeforeOpeningRemoteStream() {
        val fixture = Fixture()
        val files = SftpScopedFiles(fixture, path("/shared"))
        assertThrows(InterruptedException::class.java) {
            files.save(entry, { error("must not create sink") }, { throw InterruptedException() }, {})
        }
        assertEquals(0, fixture.opens)
    }

    private fun assertFailure(expected: SftpFailure, action: () -> Unit) {
        assertEquals(expected, assertThrows(SftpReadException::class.java, action).reason)
    }

    private class Fixture : SftpReadTransport {
        val attributes = mutableMapOf("/shared" to dir, "/shared/item.txt" to file)
        val remapped = mutableMapOf<String, String>()
        val inspected = mutableListOf<String>()
        var listCalls = 0
        var visited = 0
        var opens = 0
        var children = emptySequence<Pair<String, SftpAttributes>>()
        var payload = "abc".toByteArray()
        var afterOpen: Fixture.() -> Unit = {}

        override fun lstat(path: String): SftpAttributes {
            inspected += path
            return requireNotNull(attributes[path])
        }

        override fun canonicalPath(path: String) = remapped[path] ?: path

        override fun list(path: String, visit: (String, SftpAttributes) -> Boolean) {
            listCalls++
            for ((name, attributes) in children) {
                visited++
                if (!visit(name, attributes)) return
            }
        }

        override fun openRead(path: String): ByteArrayInputStream {
            opens++
            afterOpen()
            return ByteArrayInputStream(payload)
        }
    }

    private companion object {
        fun path(path: String): SftpPath = requireNotNull(SftpPath.parse(path))
        val dir = SftpAttributes(SftpAttributes.Type.DIRECTORY)
        val file = SftpAttributes(SftpAttributes.Type.FILE, size = 3, modified = 100)
        val entry = SftpEntry(path("/shared/item.txt"), isDirectory = false, size = 3, modified = 100)
        fun fingerprint(key: ByteArray) =
            "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(key)
            )
    }
}
