package com.reivex.browser.offline

import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class OfflinePackageImportCancellationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun cancellationBeforeOpeningZipPropagatesBeforeReadingItsDirectory() {
        val packageFile = temp.newFile("unread.zip").apply { writeText("invalid ZIP") }
        val stage = temp.newFolder("decoded")
        val cancelled = CancellationException("Cancelled before opening ZIP")

        val failure = assertThrows(CancellationException::class.java) {
            OfflinePackageCodec.decode(packageFile, stage) { throw cancelled }
        }

        assertSame(cancelled, failure)
        assertTrue(stage.list()!!.isEmpty())
    }

    @Test fun cancellationDuringInflationRemovesCompletedAndPartialPayloads() {
        val root = temp.newFolder("profile")
        val exportStage = temp.newFolder("encoded")
        val first = File(root, "a".repeat(32) + ".mhtml").apply { writeText("first page") }
        val second = File(root, "b".repeat(32) + ".mhtml").apply { writeBytes(ByteArray(96 * 1024)) }
        val items = listOf(first, second).map { archive ->
            val page = OfflinePage(archive.nameWithoutExtension, "Page", "example.test", 1L, archive.length())
            OfflinePackageCodec.ExportItem(page, archive)
        }
        val packageFile = File(exportStage, "library.zip")
        OfflinePackageCodec.encode(items, root, packageFile, exportStage)
        val stage = temp.newFolder("decoded")
        val completed = File(stage, "import-00000000.mhtml")
        val partial = File(stage, "import-00000001.mhtml")
        val cancelled = CancellationException("Cancelled during inflation")

        val failure = assertThrows(CancellationException::class.java) {
            OfflinePackageCodec.decode(packageFile, stage) {
                val bytesWritten = partial.length()
                if (bytesWritten > 0) {
                    assertEquals(first.length(), completed.length())
                    assertTrue(bytesWritten < second.length())
                    throw cancelled
                }
            }
        }

        assertSame(cancelled, failure)
        assertTrue(stage.list()!!.isEmpty())
    }
}
