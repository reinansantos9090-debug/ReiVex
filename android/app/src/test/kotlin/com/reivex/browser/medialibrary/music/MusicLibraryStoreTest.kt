package com.reivex.browser.medialibrary.music

import android.app.Application
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MusicLibraryStoreTest {
    @Test fun editsFromTwoScreensPreserveBothChangesAndDoNotReviveDeletedPlaylists() {
        val first = MusicLibraryStore(RuntimeEnvironment.getApplication())
        val second = MusicLibraryStore(RuntimeEnvironment.getApplication())
        val stale = second.read()
        val list = first.update { it.create("Minha lista") }.playlists.single()
        val track = "content://music/song"
        val observed = mutableListOf<MusicLibraryPreferences>()
        val unsubscribe = first.observe { observed += first.read() }

        val changed = second.update { it.setFavorite(track, track !in stale.favorites) }
        assertEquals(setOf(track), changed.favorites)
        assertEquals(listOf(list), changed.playlists)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(changed, observed.last())
        unsubscribe()

        val withoutList = first.update { it.copy(playlists = it.playlists.filterNot { row -> row.id == list.id }) }
        assertTrue(withoutList.playlists.isEmpty())
        assertEquals(withoutList, second.update { it.add(list.id, track) })
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(changed, observed.last())
    }
}
