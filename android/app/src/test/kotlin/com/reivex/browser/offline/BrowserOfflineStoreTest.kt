package com.reivex.browser.offline

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class BrowserOfflineStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun storesOnlySafeLabelsAndKeepsSnapshotsSeparateByProfile() {
        val a = BrowserOfflineStore(temp.root, "default")
        val b = BrowserOfflineStore(temp.root, "work")
        val part = a.reserve().apply { writeText("local snapshot contents") }
        val page = a.finish(part, "Título\n \u202eseparado", "example.test")
        assertEquals("Título separado", page.title)
        assertFalse(part.exists())
        assertEquals(listOf(page), BrowserOfflineStore(temp.root, "default").list())
        assertEquals("local snapshot contents", a.file(page.id)?.readText())
        assertTrue(b.list().isEmpty())
        assertNull(b.file(page.id))
        assertEquals("", b.searchText(page.id))
        assertNull(a.file("../${page.id}"))
        assertTrue(a.delete(page.id))
        assertNull(a.file(page.id))
        assertTrue(a.list().isEmpty())
        assertFalse(File(temp.root, "${profileDir("default")}/${page.id}.search.json").exists())
    }

    @Test fun maxSnapshotSizeDoesNotPersistAnArchive() {
        val a = BrowserOfflineStore(temp.root, "default")
        val part = a.reserve()
        RandomAccessFile(part, "rw").use { it.setLength(BrowserOfflineStore.MAX_PAGE + 1L) }
        assertThrows(OfflineLimitException::class.java) { a.finish(part, "Título", "example.test") }
        assertTrue(a.list().isEmpty())
    }

    @Test fun siteLabelNeverIncludesUserInfoQueriesFragmentsOrInternalSchemes() {
        assertEquals("example.test", offlineSite("https://example.test/path?token=123#private"))
        assertNull(offlineSite("https://user:pw@example.test/path"))
        assertNull(offlineSite("file:///tmp/archive.html"))
        assertNull(offlineSite("data:text/html,secret"))
        assertNull(offlineSite("javascript:alert(1)"))
    }

    @Test fun clearingOneWorkspaceDoesNotDeleteTheOtherWorkspace() {
        val a = BrowserOfflineStore(temp.root, "default")
        val b = BrowserOfflineStore(temp.root, "work")
        a.finish(a.reserve().apply { writeText("a") }, "A", "example.test")
        b.finish(b.reserve().apply { writeText("b") }, "B", "example.test")
        a.searchText(a.list().single().id)
        assertTrue(a.clear())
        assertTrue(a.list().isEmpty())
        assertEquals("B", b.list().single().title)
    }

    @Test fun buildsProfileLocalSearchCacheAndPersistsMetadataUpdates() {
        val a = BrowserOfflineStore(temp.root, "default")
        val b = BrowserOfflineStore(temp.root, "work")
        val archive = """MIME-Version: 1.0
Content-Type: multipart/related; boundary="bound"

--bound
Content-Type: text/html; charset=UTF-8

<html><body><h1>Crème Brûlée</h1><p>Hidden saved-page phrase.</p></body></html>
--bound--
"""
        val page = a.finish(a.reserve().apply { writeText(archive) }, "Recipe", "example.test")
        assertTrue(OfflineSearchText.matches(a.searchText(page.id), "creme brulee"))
        assertTrue(OfflineSearchText.matches(a.searchText(page.id), "saved-page phrase"))
        assertEquals("", b.searchText(page.id))

        assertTrue(a.updateDetails(page.id, "Recipes", listOf("dessert", "café"), "Bake slowly"))
        assertTrue(a.setRead(page.id, true))
        val loaded = BrowserOfflineStore(temp.root, "default").list().single()
        assertEquals("Recipes", loaded.collection)
        assertEquals(listOf("dessert", "café"), loaded.tags)
        assertEquals("Bake slowly", loaded.notes)
        assertTrue(loaded.isRead)
        assertFalse(BrowserOfflineStore(temp.root, "work").list().any { it.id == page.id })

        assertTrue(a.delete(page.id))
        assertEquals("", a.searchText(page.id))
        assertNull(a.file(page.id))
    }

    @Test fun readsLegacyMetadataWithSafeDefaultsAndWritesItBackWithoutDroppingExistingFields() {
        val store = BrowserOfflineStore(temp.root, "legacy")
        val page = store.finish(store.reserve().apply { writeText("old mhtml") }, "Old", "old.example")
        val metadata = File(temp.root, "${profileDir("legacy")}/${page.id}.json")
        metadata.writeText(JSONObject().put("title", "Old").put("site", "old.example")
            .put("savedAt", page.savedAt).put("legacyField", "keep").toString())
        val old = store.list().single()
        assertEquals("Salvos", old.collection)
        assertTrue(old.tags.isEmpty())
        assertEquals("", old.notes)
        assertFalse(old.isRead)
        assertTrue(store.updateDetails(old.id, "Archive", listOf("one"), "note"))
        val upgraded = JSONObject(metadata.readText())
        assertEquals("keep", upgraded.getString("legacyField"))
        assertEquals("Archive", BrowserOfflineStore(temp.root, "legacy").list().single().collection)
    }

    private fun profileDir(workspace: String): String =
        MessageDigest.getInstance("SHA-256").digest(workspace.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}
