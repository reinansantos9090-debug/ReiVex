package com.reivex.browser.downloads

import android.content.Context
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class BrowserP0LibraryTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var store: BrowserStartPageStore

    @Before fun initialize() {
        app.getSharedPreferences("reivex.start_page", Context.MODE_PRIVATE).edit().clear().commit()
        store = BrowserStartPageStore(app)
    }

    @Test fun legacyEntriesStayUndatedAndSurvivePeriodCleanup() {
        app.getSharedPreferences("reivex.start_page", Context.MODE_PRIVATE).edit()
            .putString("recents", """[{"url":"https://example.com/legacy","title":"Importado"}]""").commit()
        store.recordVisit("https://example.com/old", "Antigo", 100)
        store.recordVisit("https://example.com/new", "Novo", 300)
        store.clearRecentsSince(200)
        assertEquals(listOf(100L, null), store.recents().map { it.visitedAtMillis })
        assertEquals("Importado", store.recents().last().title)
    }

    @Test fun bookmarkEditsRejectDuplicateDestinationsAndKeepOrder() {
        store.toggleFavorite(BrowserStartLink("https://a.example", "A"))
        store.toggleFavorite(BrowserStartLink("https://b.example", "B"))
        assertFalse(store.updateFavorite("https://a.example", "https://b.example", "Duplicado"))
        assertFalse(store.updateFavorite("https://a.example", "Não é URL", "Inválido"))
        assertTrue(store.updateFavorite("https://a.example", "https://c.example", " C "))
        assertEquals(listOf("B", "C"), store.favorites().map { it.title })
        assertEquals("https://c.example", store.favorites().last().url)
    }
}
