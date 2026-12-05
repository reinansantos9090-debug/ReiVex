package com.reivex.browser.profiles

import android.content.Context
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import com.reivex.browser.downloads.BrowserStartPageStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class BrowserProfileRepositoryTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var repository: BrowserProfileRepository

    @Before fun reset() {
        app.deleteSharedPreferences("reivex.browser_profiles")
        app.deleteSharedPreferences("reivex.browser_navigation")
        app.deleteSharedPreferences("reivex.start_page")
        repository = BrowserProfileRepository(app)
    }

    @Test fun profileWorkspaceKeysAreStableAndDefaultIsNotRemovable() {
        val created = requireNotNull(repository.create("Trabalho"))
        val again = BrowserProfileRepository(app).profile(created.id)

        assertEquals(created.workspaceKey, again?.workspaceKey)
        assertTrue(isProfileId(created.workspaceKey))
        assertNotEquals(DEFAULT_BROWSER_PROFILE_ID, created.workspaceKey)
        assertNull(BrowserProfile(DEFAULT_BROWSER_PROFILE_ID, "Padrão").webViewName)
        assertFalse(repository.requestDeletion(DEFAULT_BROWSER_PROFILE_ID))
    }

    @Test fun unsupportedAndFailedProfileOpeningNeverFallsBackToDefault() {
        val created = requireNotNull(repository.create("Separado"))
        val unsupported = FakeApi(supported = false)
        assertFalse(repository.ensureProfileOpen(created.id, unsupported))
        assertTrue(unsupported.events.isEmpty())

        val storageFailure = FakeApi(supported = true, openResult = false)
        assertFalse(repository.ensureProfileOpen(created.id, storageFailure))
        assertEquals(listOf("open:reivex-profile-${created.id}"), storageFailure.events)
        assertTrue(repository.ensureProfileOpen(DEFAULT_BROWSER_PROFILE_ID, storageFailure))
        assertEquals(listOf("open:reivex-profile-${created.id}"), storageFailure.events)
    }

    @Test fun pendingDeletionSurvivesLoadedProfileFailureAndRetriesAtStartup() {
        val created = requireNotNull(repository.create("Pessoal"))
        assertTrue(repository.select(created.id))
        assertTrue(repository.requestDeletion(created.id))
        assertEquals(DEFAULT_BROWSER_PROFILE_ID, repository.selectedId())
        assertEquals(listOf(DEFAULT_BROWSER_PROFILE_ID), repository.profiles().map { it.id })

        val retained = mutableListOf<String>()
        val loadedInMemory = FakeApi(supported = true, throwOnDelete = true)
        assertEquals(0, BrowserProfileRepository(app).recoverPendingDeletions(loadedInMemory) {
            retained += it
        })
        assertTrue(retained.isEmpty())
        assertEquals(listOf("delete:reivex-profile-${created.id}"), loadedInMemory.events)

        val nextProcess = FakeApi(supported = true, deleteResult = true)
        assertEquals(1, BrowserProfileRepository(app).recoverPendingDeletions(nextProcess) {
            retained += it
        })
        assertEquals(listOf("delete:reivex-profile-${created.id}"), nextProcess.events)
        assertEquals(listOf(created.id), retained)
        assertEquals(listOf(DEFAULT_BROWSER_PROFILE_ID), BrowserProfileRepository(app).profiles().map { it.id })
    }

    @Test fun unsupportedProviderLeavesPendingDeletionQueued() {
        val created = requireNotNull(repository.create("Sem provedor"))
        assertTrue(repository.requestDeletion(created.id))
        val unsupported = FakeApi(supported = false)
        assertEquals(0, repository.recoverPendingDeletions(unsupported))
        assertTrue(unsupported.events.isEmpty())
        assertEquals(listOf(DEFAULT_BROWSER_PROFILE_ID), BrowserProfileRepository(app).profiles().map { it.id })

        val supportedLater = FakeApi(supported = true, deleteResult = false)
        assertEquals(1, BrowserProfileRepository(app).recoverPendingDeletions(supportedLater))
        assertEquals(listOf("delete:reivex-profile-${created.id}"), supportedLater.events)
    }

    @Test fun startupDoesNotConsultWebViewWhenNoDeletionIsPending() {
        val api = object : BrowserProfileRemovalApi {
            override fun supportsMultiProfile(): Boolean = error("WebView should not be initialized")
            override fun deleteProfile(name: String): Boolean = error("No profile to delete")
        }
        assertEquals(emptyList<String>(), repository.schedulePendingDeletions(api))
    }

    @Test fun concurrentRepositoryInstancesDoNotLoseSuccessfulProfileCreations() {
        val ready = CountDownLatch(8)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(8)
        try {
            val futures = (0 until 8).map { index ->
                executor.submit<BrowserProfile?> {
                    ready.countDown()
                    check(start.await(5, TimeUnit.SECONDS))
                    BrowserProfileRepository(app).create("Concorrente " + index)
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            val created = futures.mapNotNull { it.get(5, TimeUnit.SECONDS) }
            val storedIds = BrowserProfileRepository(app).profiles().map { it.id }.toSet()

            assertTrue(created.isNotEmpty())
            assertTrue(storedIds.containsAll(created.map { it.id }))
        } finally {
            start.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun scheduledCleanupKeepsTombstoneDuringIoAndMergesConcurrentProfileCreation() {
        val deleted = requireNotNull(repository.create("A remover"))
        assertTrue(repository.requestDeletion(deleted.id))
        val scheduled = repository.schedulePendingDeletions(FakeApi(supported = true))
        assertEquals(listOf(deleted.id), scheduled)
        assertNull(repository.profile(deleted.id))

        val cleaning = CountDownLatch(1)
        val finishCleanup = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        val cleanup = executor.submit<Int> {
            repository.finishPendingDeletions(scheduled) {
                cleaning.countDown()
                check(finishCleanup.await(5, TimeUnit.SECONDS))
            }
        }
        try {
            assertTrue(cleaning.await(5, TimeUnit.SECONDS))
            val creation = executor.submit<BrowserProfile?> {
                BrowserProfileRepository(app).create("Criado durante limpeza")
            }
            val createdDuringCleanup = requireNotNull(creation.get(2, TimeUnit.SECONDS))
            finishCleanup.countDown()
            assertEquals(1, cleanup.get(5, TimeUnit.SECONDS))
            assertEquals(
                createdDuringCleanup.id,
                BrowserProfileRepository(app).profile(createdDuringCleanup.id)?.id,
            )
            assertNull(BrowserProfileRepository(app).profile(deleted.id))
        } finally {
            finishCleanup.countDown()
            executor.shutdownNow()
        }
    }

    @Test fun browserHistoryIsScopedToItsWorkspaceAndDefaultHistoryIsPreserved() {
        val profile = requireNotNull(repository.create("Arquivo"))
        val standard = BrowserStartPageStore(app)
        val separate = BrowserStartPageStore(app, profile.workspaceKey)

        standard.recordVisit("https://default.example/start", "Default", 10)
        separate.recordVisit("https://profile.example/start", "Profile", 20)

        assertEquals(listOf("https://default.example/start"), standard.recents().map { it.url })
        assertEquals(listOf("https://profile.example/start"), separate.recents().map { it.url })
    }

    @Test fun downloadsAreForwardedFromAvailablePersistentProfilesOnly() {
        assertTrue(BrowserProfileDownloadPolicy.forwardingEnabled(DEFAULT_BROWSER_PROFILE_ID))
        val named=requireNotNull(repository.create("Perfil persistente")).workspaceKey
        assertTrue(BrowserProfileDownloadPolicy.forwardingEnabled(named))
        assertFalse(BrowserProfileDownloadPolicy.forwardingEnabled(named,profileAvailable=false))
        assertFalse(BrowserProfileDownloadPolicy.forwardingEnabled("reivex-private-temporary"))
    }

    private class FakeApi(
        private val supported: Boolean,
        private val openResult: Boolean = true,
        private val deleteResult: Boolean = true,
        private val throwOnDelete: Boolean = false,
    ) : BrowserProfileProviderApi {
        val events = mutableListOf<String>()
        override fun supportsMultiProfile() = supported
        override fun openProfile(name: String): Boolean {
            events += "open:$name"
            return openResult
        }
        override fun deleteProfile(name: String): Boolean {
            events += "delete:$name"
            if (throwOnDelete) throw IllegalStateException("Profile is still loaded")
            return deleteResult
        }
    }
}
