package com.reivex.browser.activity

import android.app.Application
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class ActivityRepositoryTest {
    @Test fun persistentFeedDeduplicatesAndTracksReadAndClear() = runBlocking {
        val repository = ActivityRepository.get(RuntimeEnvironment.getApplication())
        repository.clear()
        val event = ActivityEvent("download:3:done", ActivityKind.DOWNLOAD, "Download concluído")
        assertTrue(repository.record(event))
        assertFalse(repository.record(event))
        assertEquals(event, repository.observe().first().single())
        repository.markRead(event.key)
        assertTrue(repository.observe().first().single().isRead)
        repository.clear()
        assertTrue(repository.observe().first().isEmpty())
        assertTrue(repository.setRecording(setOf(ActivityKind.PROJECT)))
        try {
            assertFalse(repository.record(event))
            assertTrue(repository.record(ActivityEvent("project:2:new", ActivityKind.PROJECT, "Projeto criado")))
            assertEquals(ActivityKind.PROJECT, repository.observe().first().single().kind)
        } finally {
            repository.setRecording(ActivityKind.entries.toSet())
            repository.clear()
        }
    }
    @Test fun clearingDownloaderHistoryPreservesLegacyEvents() = runBlocking {
        val repository = ActivityRepository.get(RuntimeEnvironment.getApplication())
        repository.clear()
        repository.setRecording(ActivityKind.entries.toSet())
        try {
            repository.record(ActivityEvent("browser:test", ActivityKind.BROWSER, "Favorito"))
            repository.record(ActivityEvent("download:test", ActivityKind.DOWNLOAD, "Arquivo"))
            repository.record(ActivityEvent("project:test", ActivityKind.PROJECT, "Projeto"))
            assertEquals(downloadActivityKinds, repository.observe(downloadActivityKinds).first().map { it.kind }.toSet())
            repository.clear(emptySet())
            assertEquals(3, repository.observe().first().size)
            repository.clear(downloadActivityKinds)
            assertTrue(repository.observe(downloadActivityKinds).first().isEmpty())
            assertEquals(ActivityKind.PROJECT, repository.observe().first().single().kind)
        } finally {
            repository.clear()
        }
    }
}
