package com.reivex.browser.portability

import android.content.Context
import com.reivex.browser.downloads.BrowserStartLink
import com.reivex.browser.downloads.BrowserStartPageStore
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [35])
class BrowserFavoritesBackupRepositoryTest {
    @Test fun importPersistsWithoutChangingFavoriteDetailsHistoryOrOtherPreferences() {
        val app = RuntimeEnvironment.getApplication()
        val store = BrowserStartPageStore(app)
        val prefs = app.getSharedPreferences("reivex.start_page", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("unrelated", "keep").commit()
        val recent = "https://history.test/never-back-up"
        store.recordVisit(recent, "Private page title", 123L)
        val oldFavorite = BrowserStartLink("https://example.com/account?token=secret", "Account name", 10L)
        store.toggleFavorite(oldFavorite)
        val repo = BrowserFavoritesBackupRepository(store)
        val exported = repo.export()
        val text = exported.toString(Charsets.UTF_8)
        assertFalse(text.contains("history.test"))
        assertFalse(text.contains("Account name"))
        assertFalse(text.contains("secret"))

        val file = BrowserFavoritesBackup.encode(listOf("https://example.com", "https://new.test"))
        val preview = repo.preview(file.inputStream())
        val otherInstance = BrowserStartPageStore(app)
        assertEquals(listOf(oldFavorite), otherInstance.favorites()) // preview is read-only
        assertEquals(1, repo.apply(preview))
        assertEquals(
            listOf(oldFavorite, BrowserStartLink("https://new.test", "new.test")),
            otherInstance.favorites(),
        )
        assertEquals("keep", prefs.getString("unrelated", null))
        assertEquals(recent, otherInstance.recents().single().url)

        val anotherFile = BrowserFavoritesBackup.encode(listOf("https://another.test"))
        val stale = repo.preview(anotherFile.inputStream())
        assertTrue(otherInstance.updateFavorite(oldFavorite.url, oldFavorite.url, "Changed title"))
        assertEquals(PortableBackupException.Reason.STALE,
            assertThrows(PortableBackupException::class.java) { repo.apply(stale) }.reason)
        assertFalse(otherInstance.favorites().any { it.url == "https://another.test" })
    }

    @Test fun htmlImportTargetsOnlySelectedProfileAndPreservesTitlesAndFlatFolderPath() {
        val app = RuntimeEnvironment.getApplication()
        val workspace = UUID.randomUUID().toString()
        val activeStore = BrowserStartPageStore(app, workspace)
        val defaultStore = BrowserStartPageStore(app)
        val existing = BrowserStartLink("https://existing.example/account?token=local", "Existing title")
        activeStore.toggleFavorite(existing)
        defaultStore.toggleFavorite(BrowserStartLink("https://default.example", "Default profile"))
        val repo = BrowserFavoritesBackupRepository(activeStore)
        val html = """<!DOCTYPE NETSCAPE-Bookmark-file-1><DL><p>
            <DT><H3>Work</H3><DL><p>
              <DT><H3>Research</H3><DL><p>
                <DT><A HREF="https://github.com/example/project?access_token=private#fragment">Read &amp; Review</A>
              </DL><p>
            </DL><p></DL><p>"""
        val preview = repo.previewHtml(html.byteInputStream())
        assertEquals(1, preview.additions.size)
        assertEquals("Read & Review", preview.additions.single().title)
        assertEquals("Work / Research", preview.additions.single().folderName)
        assertEquals(listOf(existing), activeStore.favorites()) // preview did not write
        assertEquals(1, repo.applyHtml(preview))

        val activeFavorites = activeStore.favorites()
        assertEquals("Existing title", activeFavorites.first().title)
        val added = activeFavorites.single { it.url == "https://github.com/example/project" }
        assertEquals("Read & Review", added.title)
        val addedFolder = activeStore.favoriteFolders().single()
        assertEquals("Work / Research", addedFolder.name)
        assertEquals(addedFolder.id, added.folderId)
        assertEquals(listOf(BrowserStartLink("https://default.example", "Default profile")), defaultStore.favorites())

        val htmlExport = repo.exportHtml().toString(Charsets.UTF_8)
        assertTrue(htmlExport.contains("Read &amp; Review"))
        assertTrue(htmlExport.contains("Work / Research"))
        assertFalse(htmlExport.contains("access_token"))
        assertFalse(htmlExport.contains("fragment"))
        assertFalse(htmlExport.contains("token=local"))
        val jsonExport = repo.export().toString(Charsets.UTF_8)
        assertFalse(jsonExport.contains("Read & Review"))
        assertFalse(jsonExport.contains("access_token"))
    }

    @Test fun htmlImportMergesDuplicatesAndRejectsStalePreviewWithoutWriting() {
        val app = RuntimeEnvironment.getApplication()
        val store = BrowserStartPageStore(app, UUID.randomUUID().toString())
        val current = BrowserStartLink("https://same.example/private?key=1", "Keep this title")
        store.toggleFavorite(current)
        val repo = BrowserFavoritesBackupRepository(store)
        val html = """<DL><A HREF="https://same.example/private?token=2">Duplicate</A>
            <A HREF="https://new.example/path">New</A></DL>"""
        val preview = repo.previewHtml(html.byteInputStream())
        assertEquals(1, preview.duplicates)
        assertEquals(1, preview.additions.size)
        assertEquals(listOf(current), store.favorites())
        store.createFavoriteFolder("Changed")
        val error = assertThrows(PortableBackupException::class.java) { repo.applyHtml(preview) }
        assertEquals(PortableBackupException.Reason.STALE, error.reason)
        assertEquals(listOf(current), store.favorites())
        assertFalse(store.favorites().any { it.url == "https://new.example/path" })
    }
}
