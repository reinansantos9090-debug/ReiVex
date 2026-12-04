package com.reivex.browser.medialibrary.video.player

import android.app.Application
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PlayerLocalMetadataStoreTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val metadataFile get() = File(context.filesDir, "player_metadata.json")

    @Before
    fun clearPersistedMetadata() {
        metadataFile.delete()
        File(context.filesDir, "player_metadata.json.tmp").delete()
    }

    @Test
    fun validMarkerUpdatePersistsBothMarkers() {
        val store = PlayerLocalMetadataStore(context)
        val saved = store.setSegments("content://media/video/1", 1_000L, 2_000L, 3_000L, 4_000L, 10_000L)

        assertEquals(PlayerLocalMetadataStore.Segment(1_000L, 2_000L), saved.opening)
        assertEquals(PlayerLocalMetadataStore.Segment(3_000L, 4_000L), saved.ending)
        assertEquals(saved, store.get("content://media/video/1"))
    }

    @Test
    fun incompleteMarkerRejectsWholeOperationAndPreservesExistingMetadata() {
        val store = PlayerLocalMetadataStore(context)
        val before = store.setSegments("episode-a", 1_000L, 2_000L, 3_000L, 4_000L, 10_000L)
        store.addNote("episode-a", 1_500L, "nota preservada", nowMs = 42L)
        val withNote = store.get("episode-a")

        assertThrows(IllegalArgumentException::class.java) {
            store.setSegments("episode-a", 5_000L, null, 6_000L, 7_000L, 10_000L)
        }

        assertEquals(before.opening, store.get("episode-a").opening)
        assertEquals(withNote.notes, store.get("episode-a").notes)
    }

    @Test
    fun notesCanBeAddedDeletedAndPersistedByTimestamp() {
        val store = PlayerLocalMetadataStore(context)
        store.addNote("episode-a", 6_000L, "fim da cena", nowMs = 10L)
        store.addNote("episode-a", 2_000L, "detalhe", nowMs = 11L)

        val notes = store.get("episode-a").notes
        assertEquals(listOf("detalhe", "fim da cena"), notes.map { it.text })
        assertEquals(listOf(2_000L, 6_000L), notes.map { it.timestampMs })

        val updated = store.deleteNote("episode-a", notes.first().id)
        assertEquals(listOf("fim da cena"), updated.notes.map { it.text })
        assertEquals(updated, store.get("episode-a"))
    }

    @Test
    fun invalidInputDoesNotCreateMetadataFile() {
        val store = PlayerLocalMetadataStore(context)
        assertThrows(IllegalArgumentException::class.java) {
            store.setSegments("episode-a", 1_000L, null, null, null, 10_000L)
        }
        assertFalse(metadataFile.exists())
        assertTrue(PlayerLocalMetadataStore.isValidSegment(1_000L, 2_000L, 3_000L))
        assertFalse(PlayerLocalMetadataStore.isValidSegment(2_000L, 1_000L, 3_000L))
    }
}
