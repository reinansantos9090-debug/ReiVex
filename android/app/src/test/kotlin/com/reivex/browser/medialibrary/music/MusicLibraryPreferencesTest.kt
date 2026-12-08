package com.reivex.browser.medialibrary.music

import org.junit.Assert.*
import org.junit.Test

class MusicLibraryPreferencesTest {
    @Test fun favoriteIntentIsIdempotentAndDoesNotChangePlaylists() {
        val initial = MusicLibraryPreferences().create("Favoritas")
        val enabled = initial.setFavorite("one", true)
        assertEquals(setOf("one"), enabled.favorites)
        assertEquals(initial.playlists, enabled.playlists)
        assertEquals(enabled, enabled.setFavorite("one", true))
        assertEquals(initial, enabled.setFavorite("one", false))
    }

    @Test fun playlistOrderIsStableAndTrackReferencesAreUnique() {
        val playlist = MusicLibraryPreferences().create(" Músicas ")
        val id = playlist.playlists.single().id
        val withTracks = playlist.add(id, "b").add(id, "a").add(id, "b")
        assertEquals("Músicas", withTracks.playlists.single().name)
        assertEquals(listOf("b", "a"), withTracks.playlists.single().tracks)
        assertEquals(listOf("a"), withTracks.remove(id, "b").playlists.single().tracks)
    }
    @Test fun queueActionResolvesTheShownTrackAfterOtherRowsMoveOrDisappear() {
        val live = listOf("second", "first", "third")
        assertEquals(1, currentMusicQueueIndex("first", 0, live.size, live::get))
        assertNull(currentMusicQueueIndex("removed", 1, live.size, live::get))
    }
}
