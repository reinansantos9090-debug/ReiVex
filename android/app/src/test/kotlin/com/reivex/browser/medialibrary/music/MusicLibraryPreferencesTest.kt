package com.reivex.browser.medialibrary.music

import org.junit.Assert.*
import org.junit.Test

class MusicLibraryPreferencesTest {
    @Test fun favoritesCanBeToggledWithoutChangingPlaylists() {
        val initial = MusicLibraryPreferences().create("Favoritas")
        val enabled = initial.toggle("one")
        assertEquals(setOf("one"), enabled.favorites)
        assertEquals(initial.playlists, enabled.playlists)
        assertEquals(initial, enabled.toggle("one"))
    }

    @Test fun playlistOrderIsStableAndTrackReferencesAreUnique() {
        val playlist = MusicLibraryPreferences().create(" Músicas ")
        val id = playlist.playlists.single().id
        val withTracks = playlist.add(id, "b").add(id, "a").add(id, "b")
        assertEquals("Músicas", withTracks.playlists.single().name)
        assertEquals(listOf("b", "a"), withTracks.playlists.single().tracks)
        assertEquals(listOf("a"), withTracks.remove(id, "b").playlists.single().tracks)
    }
}
