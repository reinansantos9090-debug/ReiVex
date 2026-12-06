package com.reivex.browser.settings

import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class BrowserDataControlsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var repository: BrowserProfileRepository

    @Before
    fun reset() {
        app.deleteSharedPreferences("reivex.browser_profiles")
        repository = BrowserProfileRepository(app)
    }

    @Test
    fun defaultProfileUsesTheLegacyDefaultStores() {
        assertEquals(DEFAULT_BROWSER_PROFILE_ID, repository.selectedId())
        assertNull(browserDataProfileName(repository, repository.selectedId()))
    }

    @Test
    fun explicitCapturedIdKeepsTheChosenNamedProfileAfterSelectionChanges() {
        val profile = requireNotNull(repository.create("Trabalho"))
        assertTrue(repository.select(profile.id))
        val capturedId = repository.selectedId()
        val other = requireNotNull(repository.create("Pessoal"))
        assertTrue(repository.select(other.id))

        assertEquals(profile.webViewName, browserDataProfileName(repository, capturedId))
        assertEquals(other.id, repository.selectedId())
    }

    @Test
    fun deletedCapturedProfileFailsInsteadOfUsingNewDefaultSelection() {
        val profile = requireNotNull(repository.create("Pessoal"))
        assertTrue(repository.select(profile.id))
        val capturedId = repository.selectedId()
        assertTrue(repository.requestDeletion(capturedId))

        assertEquals(DEFAULT_BROWSER_PROFILE_ID, repository.selectedId())
        assertThrows(IllegalStateException::class.java) {
            browserDataProfileName(repository, capturedId)
        }
    }

    @Test
    fun missingNamedWebViewProfileFailsInsteadOfFallingBack() {
        val profile = requireNotNull(repository.create("Pendente"))
        assertTrue(repository.select(profile.id))
        val profileName = requireNotNull(browserDataProfileName(repository, profile.id))
        val lookedUp = mutableListOf<String>()

        assertThrows(IllegalStateException::class.java) {
            requireSupportedExistingBrowserProfile(profileName, supported = true) { name ->
                lookedUp += name
                null
            }
        }

        assertEquals(listOf(profileName), lookedUp)
    }

    @Test
    fun unsupportedNamedProfilesFailBeforeLookup() {
        val profile = requireNotNull(repository.create("Separado"))
        assertTrue(repository.select(profile.id))
        val profileName = requireNotNull(browserDataProfileName(repository, profile.id))
        var lookupCalled = false

        assertThrows(IllegalStateException::class.java) {
            requireSupportedExistingBrowserProfile(profileName, supported = false) {
                lookupCalled = true
                Unit
            }
        }

        assertEquals(false, lookupCalled)
    }

    @Test
    fun clearCacheIsClearlyMarkedForEveryProfile() {
        assertTrue(BrowserDataControl.CACHE.label.contains("todos os perfis"))
        assertTrue(BrowserDataControl.CACHE.effect.contains("todos os perfis"))
    }
}
