package com.reivex.browser.profiles

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class BrowserProfileSelectionTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var repository: BrowserProfileRepository

    @Before fun reset() {
        app.deleteSharedPreferences("reivex.browser_profiles")
        repository = BrowserProfileRepository(app)
    }

    @Test fun missingSelectionResolvesToDefaultButInvalidSelectionDoesNot() {
        assertEquals(DEFAULT_BROWSER_PROFILE_ID, repository.selectedProfileOrNull()?.id)
        app.getSharedPreferences("reivex.browser_profiles", Context.MODE_PRIVATE)
            .edit().putString("selected", "corrupt-selection").commit()
        assertNull(repository.selectedProfileOrNull())
    }

    @Test fun selectedNamedProfileResolvesByItsStableId() {
        val profile = requireNotNull(repository.create("Trabalho"))
        assertTrue(repository.select(profile.id))
        assertEquals(profile, repository.selectedProfileOrNull())
    }
}
