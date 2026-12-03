package com.reivex.browser.downloads

import android.content.Context
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [35])
class BrowserFavoriteFoldersTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var store: BrowserStartPageStore

    @Before fun initialize() {
        app.getSharedPreferences("reivex.start_page", Context.MODE_PRIVATE).edit().clear().commit()
        store = BrowserStartPageStore(app)
    }

    @Test fun folderLifecyclePreservesLegacyAndMovedBookmarks() {
        val prefs = app.getSharedPreferences("reivex.start_page", Context.MODE_PRIVATE)
        prefs.edit().putString("favorites", """[{"url":"https://a.example","title":"A"}]""").commit()
        assertNull(store.favorites().single().folderId)
        val folder = store.createFavoriteFolder(" Estudos ")!!
        assertNull(store.createFavoriteFolder("estudos"))
        assertTrue(store.moveFavorite("https://a.example", folder.id))
        assertTrue(store.updateFavorite("https://a.example","https://b.example","B"))
        assertEquals(folder.id, BrowserStartPageStore(app).favorites().single().folderId)
        assertTrue(store.renameFavoriteFolder(folder.id, "Leitura"))
        assertEquals("Leitura", BrowserStartPageStore(app).favoriteFolders().single().name)
        assertTrue(store.deleteFavoriteFolder(folder.id))
        assertTrue(store.favoriteFolders().isEmpty())
        assertEquals(BrowserStartLink("https://b.example","B"), store.favorites().single())
    }

    @Test fun rejectsDanglingFolderAndLeavesImportedEntryUncategorized() {
        val folder = store.createFavoriteFolder("Vídeos")!!
        store.toggleFavorite(BrowserStartLink("https://a.example", "A"))
        assertFalse(store.moveFavorite("https://a.example", "missing"))
        assertTrue(store.moveFavorite("https://a.example", folder.id))
        store.importFavorites { listOf(BrowserStartLink("https://b.example", "B")) }
        assertEquals(folder.id, store.favorites()[0].folderId)
        assertNull(store.favorites()[1].folderId)
        assertTrue(store.moveFavorite("https://a.example", null))
        assertNull(store.favorites()[0].folderId)
    }
}
