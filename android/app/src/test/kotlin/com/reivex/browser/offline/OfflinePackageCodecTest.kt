package com.reivex.browser.offline

import java.io.File
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.TemporaryFolder
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.json.JSONArray
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class OfflinePackageCodecTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun roundTripsSelectedPagesWithSanitizedLocalMetadata() {
        val root = temp.newFolder("profile")
        val stage = temp.newFolder("export")
        val archive = File(root, "a".repeat(32) + ".mhtml").apply { writeText("local mhtml bytes") }
        val page = OfflinePage(
            id = archive.name.removeSuffix(".mhtml"),
            title = "  My page\u202e ",
            site = "example.test",
            savedAt = 1234L,
            bytes = archive.length(),
            collection = " Trips ",
            tags = listOf("one", "one", "two"),
            notes = "private note",
            isRead = true,
            isArticle = false,
        )

        val bundle = File(stage, "selected.rvex")
        OfflinePackageCodec.encode(
            listOf(OfflinePackageCodec.ExportItem(page, archive)), root, bundle, stage,
        )
        val importStage = temp.newFolder("import")
        val decoded = OfflinePackageCodec.decode(bundle, importStage, nowMillis = 5000L)

        assertEquals(1, decoded.pages.size)
        val imported = decoded.pages.single()
        assertEquals("My page", imported.title)
        assertEquals("example.test", imported.site)
        assertEquals(listOf("one", "two"), imported.tags)
        assertEquals("private note", imported.notes)
        assertTrue(imported.isRead)
        assertEquals("local mhtml bytes", imported.archive.readText())
        assertFalse(imported.archive.name.contains("../"))
    }

    @Test fun cancellationDuringDigestLeavesNoPrivatePackageAndAllowsRetry() {
        assertCancelledExportCanBeRetried(duringZipWrite = false)
    }

    @Test fun cancellationDuringZipWriteRemovesPartAndAllowsRetry() {
        assertCancelledExportCanBeRetried(duringZipWrite = true)
    }

    private fun assertCancelledExportCanBeRetried(duringZipWrite: Boolean) {
        val root = temp.newFolder("profile")
        val stage = temp.newFolder("export")
        val bytes = ByteArray(128 * 1024) { it.toByte() }
        val archive = File(root, "a".repeat(32) + ".mhtml").apply { writeBytes(bytes) }
        val page = OfflinePage(archive.nameWithoutExtension, "Article", "example.test", 1L, archive.length(),
            notes = "Keep this note", isArticle = true)
        val items = listOf(OfflinePackageCodec.ExportItem(page, archive))
        val bundle = File(stage, "collection.zip")
        val part = File(stage, "collection.zip.part")
        val cancellation = CancellationException("stop this export")
        var checkpoints = 0

        val failure = assertThrows(CancellationException::class.java) {
            OfflinePackageCodec.encode(items, root, bundle, stage) {
                // Each phase has one or two pre-loop checks. Four checkpoints reach the
                // middle of its buffer loop for this multi-buffer fixture.
                if (part.isFile == duringZipWrite && ++checkpoints == 4) throw cancellation
            }
        }
        assertSame(cancellation, failure)
        assertTrue(stage.list().orEmpty().isEmpty())
        assertArrayEquals(bytes, archive.readBytes())

        OfflinePackageCodec.encode(items, root, bundle, stage)
        val decoded = OfflinePackageCodec.decode(bundle, temp.newFolder("decoded")).pages.single()
        assertArrayEquals(bytes, decoded.archive.readBytes())
        assertEquals("Keep this note", decoded.notes)
        assertTrue(decoded.isArticle)
    }

    @Test fun rejectsTraversalEntry() {
        val packageFile = File(temp.root, "bad.zip")
        ZipOutputStream(packageFile.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("../escape")); zip.write(byteArrayOf(1)); zip.closeEntry()
        }
        val stage = temp.newFolder("stage")
        assertThrows(java.io.IOException::class.java) {
            OfflinePackageCodec.decode(packageFile, stage)
        }
        assertTrue(stage.list().orEmpty().isEmpty())
    }

    @Test fun rejectsBadHashAndRemovesStagedBytes() {
        val manifest = JSONObject()
            .put("format", "reivex-offline")
            .put("version", OfflinePackageCodec.VERSION)
            .put("pages", JSONArray().put(
                JSONObject()
                    .put("entry", "pages/00000000.mhtml")
                    .put("bytes", 3)
                    .put("sha256", "0".repeat(64))
                    .put("title", "Page")
                    .put("site", "example.test")
                    .put("savedAt", 10)
                    .put("collection", "Salvos")
                    .put("tags", JSONArray())
                    .put("notes", "")
                    .put("isRead", false)
                    .put("isArticle", false),
            ))
        val packageFile = File(temp.root, "bad-hash.zip")
        ZipOutputStream(packageFile.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json")); zip.write(manifest.toString().toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("pages/00000000.mhtml")); zip.write("abc".toByteArray()); zip.closeEntry()
        }
        val stage = temp.newFolder("stage")
        assertThrows(java.io.IOException::class.java) {
            OfflinePackageCodec.decode(packageFile, stage)
        }
        assertTrue(stage.list().orEmpty().isEmpty())
    }

    @Test fun enforcesPageCountOnExport() {
        val root = temp.newFolder("profile")
        val stage = temp.newFolder("export")
        val archive = File(root, "a".repeat(32) + ".mhtml").apply { writeText("mhtml") }
        val page = OfflinePage(archive.nameWithoutExtension, "A", "example.test", 1L, archive.length())
        assertThrows(IllegalArgumentException::class.java) {
            OfflinePackageCodec.encode(emptyList(), root, File(stage, "out.rvex"), stage)
        }
        assertFalse(File(stage, "out.rvex").exists())
    }

    @Test fun rejectsExcessEntriesBeforeOpeningThePackageIndex() {
        val packageFile = File(temp.root, "oversized-index.zip")
        ZipOutputStream(packageFile.outputStream()).use { zip ->
            repeat(OfflinePackageCodec.MAX_PAGES + 2) { index ->
                zip.putNextEntry(ZipEntry("page-$index"))
                zip.closeEntry()
            }
        }
        val stage = temp.newFolder("stage")
        val failure = assertThrows(java.io.IOException::class.java) {
            OfflinePackageCodec.decode(packageFile, stage)
        }
        assertEquals("Invalid ZIP directory size", failure.message)
        assertTrue(stage.list().orEmpty().isEmpty())
    }
}
