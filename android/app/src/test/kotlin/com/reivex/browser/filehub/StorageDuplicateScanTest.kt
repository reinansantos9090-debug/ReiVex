package com.reivex.browser.filehub

import java.io.FilterInputStream
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageDuplicateScanTest {
    private val dataset = listOf(candidate("copy-a"), candidate("copy-b"), candidate("other"))

    @Test fun groupsByContentAndDoesNotOpenUniqueSizesOrTreatAliasesAsCopies() {
        val opened = mutableListOf<String>()
        val result = StorageDuplicateScan.scan(
            dataset + listOf(candidate("alias"), candidate("unique", 9), candidate("unknown", null)),
            open = { reference ->
                opened += reference
                when (reference) {
                    "copy-a", "alias" -> fixture("copy-a", 1)
                    "copy-b" -> fixture("copy-b", 2)
                    "other" -> fixture("other", 3)
                    else -> error("No payload should be opened for unique or unknown sizes")
                }
            },
            checkActive = {},
        )

        assertEquals(listOf("copy-a", "copy-b"), result.groups.single().files.map { it.id })
        assertEquals(listOf("copy-a", "copy-b", "other", "alias", "copy-a", "copy-b"), opened)
        assertEquals(1, result.skipped)
        assertEquals(1, result.aliases)
        assertEquals(0, result.overBudget)
    }

    @Test fun removesUnavailableAndChangedFilesBeforePublishing() {
        val reopened = mutableMapOf<String, Int>()
        val result = StorageDuplicateScan.scan(
            dataset.take(2) + listOf(candidate("changed-in-read"), candidate("missing"), candidate("short")),
            open = { reference ->
                val count = reopened.getOrDefault(reference, 0)
                reopened[reference] = count + 1
                when (reference) {
                    "copy-a" -> fixture("copy-a", 1)
                    "copy-b" -> fixture("copy-b", 2, revision = count.toLong())
                    "changed-in-read" -> fixture("copy-a", 3, revisionAfterRead = 1)
                    "short" -> fixture("other", 4, truncate = true)
                    else -> null
                }
            },
            checkActive = {},
        )
        assertTrue(result.groups.isEmpty())
        assertEquals(4, result.skipped)
        assertEquals(0, result.overBudget)
    }

    @Test fun respectsRecordAndByteCapsWithoutOpeningOverBudgetFiles() {
        val opened = mutableListOf<String>()
        val result = StorageDuplicateScan.scan(dataset, open = {
            opened += it
            fixture(it, 1)
        }, checkActive = {}, limits = StorageDuplicateScan.Limits(records = 2, bytes = 6))

        assertEquals(listOf("copy-a"), opened)
        assertEquals(2, result.overBudget)
        assertEquals(0, result.skipped)
        assertTrue(result.groups.isEmpty())
    }

    @Test fun deadlineAfterReadClosesTheStreamAndSkipsRemainingCandidates() {
        var clock = 0L
        var opened = 0
        var closed = false
        val result = StorageDuplicateScan.scan(dataset.take(2), open = {
            opened++
            fixture(it, 1, onRead = { clock = 5 }, onClose = { closed = true })
        }, checkActive = {}, limits = StorageDuplicateScan.Limits(nanos = 5), now = { clock })

        assertEquals(1, opened)
        assertTrue(closed)
        assertEquals(2, result.overBudget)
        assertTrue(result.groups.isEmpty())
    }

    @Test fun foregroundCancellationPropagatesAndClosesTheStream() {
        var cancelled = false
        var closed = false
        val stop = CancellationException("test cancellation")
        val thrown = assertThrows(CancellationException::class.java) {
            StorageDuplicateScan.scan(dataset.take(2), open = {
                fixture(it, 1, onRead = { cancelled = true }, onClose = { closed = true })
            }, checkActive = { if (cancelled) throw stop })
        }

        assertSame(stop, thrown)
        assertTrue(closed)
    }

    private fun candidate(id: String, size: Long? = 6) = StorageDuplicateScan.Candidate(id, "$id.txt", size, id)

    private fun fixture(
        file: String,
        inode: Long,
        revision: Long = 0,
        revisionAfterRead: Long = revision,
        truncate: Boolean = false,
        onRead: () -> Unit = {},
        onClose: () -> Unit = {},
    ): StorageDuplicateScan.ReadableFile {
        val raw = checkNotNull(javaClass.getResourceAsStream("/storage-duplicate-$file.txt"))
        var currentRevision = revision
        var readAlready = false
        return object : StorageDuplicateScan.ReadableFile {
            override val input = object : FilterInputStream(raw) {
                override fun read(bytes: ByteArray, off: Int, len: Int): Int {
                    if (truncate && readAlready) return -1
                    val read = super.read(bytes, off, if (truncate) minOf(3, len) else len)
                    readAlready = true
                    currentRevision = revisionAfterRead
                    onRead()
                    return read
                }
            }
            override fun stamp(): StorageDuplicateScan.Stamp {
                val time = StorageDuplicateScan.FileTime(1, currentRevision)
                return StorageDuplicateScan.Stamp(StorageDuplicateScan.FileIdentity(1, inode), 6, time, time)
            }
            override fun close() {
                input.close()
                onClose()
            }
        }
    }
}
