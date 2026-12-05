package com.reivex.browser.offline

import android.app.Activity
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class OfflinePageRefreshContractTest {
    private val contract = OfflinePageRefreshContract()
    private val id = "ab".repeat(16)

    @Test fun launchUsesInternalLibraryAndResultCarriesOnlyIdentity() {
        val launch = contract.createIntent(RuntimeEnvironment.getApplication(),
            OfflinePageRefreshContract.Open("work", id))
        assertEquals(OfflinePagesActivity::class.java.name, launch.component?.className)
        assertTrue(OfflinePageRefreshContract.isRefreshResultEnabled(launch))
        val output = OfflinePageRefreshContract.selectionResult("work", id)
        assertNull(output.data)
        assertEquals(2, output.extras?.size())
        assertEquals(OfflinePageRefreshContract.Selection("work", id), contract.parseResult(Activity.RESULT_OK, output))
    }

    @Test fun canceledAndInvalidResultsCannotStartARefresh() {
        assertNull(contract.parseResult(Activity.RESULT_CANCELED, OfflinePageRefreshContract.selectionResult("work", id)))
        assertNull(contract.parseResult(Activity.RESULT_OK, Intent()))
        assertNull(contract.parseResult(Activity.RESULT_OK, OfflinePageRefreshContract.selectionResult("", id)))
        assertNull(contract.parseResult(Activity.RESULT_OK, OfflinePageRefreshContract.selectionResult("work", "https://example.com")))
    }
}
