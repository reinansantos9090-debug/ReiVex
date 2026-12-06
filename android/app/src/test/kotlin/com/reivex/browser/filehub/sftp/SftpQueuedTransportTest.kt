package com.reivex.browser.filehub.sftp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SftpQueuedTransportTest {
    @Test fun receivesFromZeroInPacedChunksAndConfirmsEofBeforeReturning() = runBlocking {
        val fixtures = ByteArray(23) { it.toByte() }
        val transport = Transport(fixtures)
        val output = ByteArrayOutputStream()
        val readSizes = ArrayList<Int>()
        var finished = false
        scoped(transport).openReviewed(entry(fixtures.size), {}).use { read ->
            val count = copyReviewedSftpBody(read.size, { minOf(it, 4) },
                read = { buffer, size ->
                    readSizes += size
                    read.read(buffer, size)
                },
                finish = {
                    read.verifyEnd()
                    finished = true
                },
                writeChunk = { buffer, size ->
                    assertFalse(finished)
                    output.write(buffer, 0, size)
                },
            )
            assertEquals(fixtures.size.toLong(), count)
            assertTrue(finished)
        }
        assertEquals(listOf(4, 4, 4, 4, 4, 3), readSizes)
        assertEquals(1, transport.opens)
        assertArrayEquals(sha256(fixtures), sha256(output.toByteArray()))
    }

    @Test fun rejectsChangedAttributesBeforeOpeningOrDeliveringChunks() = runBlocking {
        val fixtures = byteArrayOf(10, 15)
        val changedBefore = Transport(fixtures).apply { modified++ }
        val changedAfterOpen = Transport(fixtures).apply { onOpen = { modified++ } }
        for ((transport, expectedOpens) in listOf(changedBefore to 0, changedAfterOpen to 1)) {
            val error = runCatching { scoped(transport).openReviewed(entry(2), {}) }.exceptionOrNull()
            assertEquals(SftpFailure.CHANGED, (error as SftpReadException).reason)
            assertEquals(expectedOpens, transport.opens)
        }
    }

    @Test fun failsOnTruncationGrowthOrChangedEndEvenIfSomeBytesWereStaged() = runBlocking {
        val short = Transport(byteArrayOf(1, 2), advertisedSize = 3L)
        val extra = Transport(byteArrayOf(1, 2, 3, 4), advertisedSize = 3L)
        val changed = Transport(byteArrayOf(1, 2, 3), advertisedSize = 3L)
        for (transport in listOf(short, extra, changed)) {
            var bytesStaged = 0
            val error = runCatching {
                scoped(transport).openReviewed(entry(3), {}).use { read ->
                    copyReviewedSftpBody(read.size, { it }, read::read,
                        finish = {
                            if (transport === changed) transport.modified++
                            read.verifyEnd()
                        },
                        writeChunk = { _, size -> bytesStaged += size },
                    )
                }
            }.exceptionOrNull()
            assertEquals(SftpFailure.CHANGED, (error as SftpReadException).reason)
            assertTrue(bytesStaged in 2..3)
        }
    }

    @Test fun cancellationWhileThrottledDoesNotReadAgainOrConfirmTheEnd() = runBlocking {
        val consumerEntered = CompletableDeferred<Unit>()
        var reads = 0
        var finished = false
        val job = async {
            copyReviewedSftpBody(2L, { 1 },
                read = { _, _ -> reads++; 1 },
                finish = { finished = true },
                writeChunk = { _, _ -> consumerEntered.complete(Unit); awaitCancellation() },
            )
        }
        withTimeout(2_000L) { consumerEntered.await() }
        job.cancelAndJoin()
        assertEquals(1, reads)
        assertFalse(finished)
    }

    @Test fun invalidReadBudgetDoesNotIssueMoreRemoteReads() = runBlocking {
        var reads = 0
        val failing = runCatching {
            copyReviewedSftpBody(1L, { it + 1 }, { _, _ -> reads++; 0 }, {}, { _, _ -> })
        }
        assertTrue(failing.exceptionOrNull() is IllegalArgumentException)
        assertEquals(0, reads)
    }

    private fun scoped(transport: Transport): SftpScopedFiles =
        SftpScopedFiles(transport, requireNotNull(SftpPath.parse("/share")))

    private fun entry(size: Int): SftpEntry =
        SftpEntry(requireNotNull(SftpPath.parse("/share/f.bin")), false, size.toLong(), 7)

    private fun sha256(content: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(content)

    private class Transport(
        private val content: ByteArray,
        private val advertisedSize: Long = content.size.toLong(),
    ) : SftpReadTransport {
        var modified = 7
        var opens = 0
        var onOpen: () -> Unit = {}

        override fun lstat(path: String): SftpAttributes = when (path) {
            "/share" -> SftpAttributes(SftpAttributes.Type.DIRECTORY)
            "/share/f.bin" -> SftpAttributes(SftpAttributes.Type.FILE, advertisedSize, modified)
            else -> error("Unexpected request: $path")
        }
        override fun canonicalPath(path: String): String = path
        override fun list(path: String, visit: (String, SftpAttributes) -> Boolean) =
            error("A queued file must not require directory enumeration.")

        override fun openRead(path: String): InputStream {
            assertEquals("/share/f.bin", path)
            opens++
            onOpen()
            return ByteArrayInputStream(content)
        }
    }
}
