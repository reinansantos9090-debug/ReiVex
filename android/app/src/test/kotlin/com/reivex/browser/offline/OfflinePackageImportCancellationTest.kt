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

    @Test fun cancellationDuringFinalCopyPreservesPreviouslySavedPages() {
        val library = temp.newFolder("library")
        val store = BrowserOfflineStore(library, "test")
        val saved = store.finish(store.reserve().apply { writeText("existing") }, "Existing", "example.test")
        val source = temp.newFolder("source")
        val archive = File(source, "a".repeat(32) + ".mhtml").apply { writeBytes(ByteArray(96 * 1024)) }
        val incoming = OfflinePage(archive.nameWithoutExtension, "Incoming", "example.test", 1L, archive.length())
        val output = temp.newFolder("encoded-final")
        val zip = File(output, "library.zip")
        OfflinePackageCodec.encode(listOf(OfflinePackageCodec.ExportItem(incoming, archive)), source, zip, output)
        val data = OfflinePackageCodec.decode(zip, temp.newFolder("decoded-final"))
        val cancelled = CancellationException("Cancelled during the final copy")

        val failure = assertThrows(CancellationException::class.java) {
            store.importPages(data) {
                if (library.walkTopDown().any { it.name.endsWith(".part.mhtml") && it.length() > 0L }) throw cancelled
            }
        }
        assertSame(cancelled, failure)
        assertEquals(listOf(saved.id), store.list().map { it.id })
        assertEquals("existing", store.file(saved.id)?.readText())
        assertTrue(library.walkTopDown().none { it.name.endsWith(".part.mhtml") })
    }
}
