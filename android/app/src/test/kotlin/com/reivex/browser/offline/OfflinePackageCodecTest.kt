package com.reivex.browser.offline

import java.io.File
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

    @Test fun versionThreeRejectsNonIntegerOverlappingOrNonArticleHighlights() {
        val root = temp.newFolder("marked-profile")
        val stage = temp.newFolder("marked-export")
        val archive = File(root, "a".repeat(32) + ".mhtml").apply { writeText("one two") }
        val page = OfflinePage(archive.nameWithoutExtension, "Marked", "example.test", 1L, archive.length(),
            isArticle = true)
        val packageFile = File(stage, "original.zip")
        val ranges = listOf(OfflineArticleHighlightPolicy.PortableRange(0, 3))
        OfflinePackageCodec.encode(listOf(OfflinePackageCodec.ExportItem(page, archive)), root, packageFile, stage,
            makeHighlights = { _, hash -> OfflineArticleHighlightPolicy.PortableMarks(
                requireNotNull(OfflineArticleHighlightPolicy.portableBinding(hash, "one two", ranges)), ranges,
            ) })
        val original = java.util.zip.ZipFile(packageFile).use { zip ->
            zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().use { it.readText() }
        }
        assertEquals(ranges, OfflinePackageCodec.decode(packageFile, temp.newFolder()).pages.single().articleHighlights?.ranges)
        fun reject(change: (JSONObject) -> Unit) {
            val manifest = JSONObject(original)
            val row = manifest.getJSONArray("pages").getJSONObject(0)
            val entryName = row.getString("entry")
            change(row)
            val invalid = File(temp.newFolder(), "modified.zip")
            ZipOutputStream(invalid.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json")); zip.write(manifest.toString().toByteArray()); zip.closeEntry()
                zip.putNextEntry(ZipEntry(entryName)); zip.write(archive.readBytes()); zip.closeEntry()
            }
            val destination = temp.newFolder()
            assertThrows(java.io.IOException::class.java) { OfflinePackageCodec.decode(invalid, destination) }
            assertTrue(destination.list().orEmpty().isEmpty())
        }
        reject { it.getJSONObject("articleHighlights").put("ranges", JSONArray("[[0.5,3]]")) }
        reject { it.getJSONObject("articleHighlights").put("ranges", JSONArray("[[0,3],[2,4]]")) }
        reject { it.put("isArticle", false) }
    }

    @Test fun cancellationCleansUpPackageAndDecodedPayloadsWithoutWrapping() {
        val root = temp.newFolder("cancel-source")
        val stage = temp.newFolder("cancel-encode")
        val archive = File(root, "a".repeat(32) + ".mhtml").apply { writeText("local mhtml bytes") }
        val page = OfflinePage(archive.nameWithoutExtension, "Saved", "example.test", 1L, archive.length())
        val entries = listOf(OfflinePackageCodec.ExportItem(page, archive))
        val out = File(stage, "cancel.zip")
        val partial = File(stage, "cancel.zip.part")
        val cancellation = kotlinx.coroutines.CancellationException("cancel package")
        val encodeFailure = assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            OfflinePackageCodec.encode(entries, root, out, stage, checkpoint = {
                if (partial.isFile) throw cancellation
            })
        }
        assertTrue(encodeFailure === cancellation)
        assertFalse(out.exists())
        assertFalse(partial.exists())
        OfflinePackageCodec.encode(entries, root, out, stage)

        val payload = temp.newFolder("cancel-decode")
        val decodeFailure = assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            OfflinePackageCodec.decode(out, payload) {
                if (payload.listFiles().orEmpty().any { it.isFile }) throw cancellation
            }
        }
        assertTrue(decodeFailure === cancellation)
        assertTrue(payload.listFiles().orEmpty().isEmpty())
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
