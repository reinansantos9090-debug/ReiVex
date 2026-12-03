package com.reivex.browser.portability

import android.content.Context
import com.reivex.browser.downloads.BrowserStartLink
import com.reivex.browser.downloads.BrowserStartPageStore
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
}
