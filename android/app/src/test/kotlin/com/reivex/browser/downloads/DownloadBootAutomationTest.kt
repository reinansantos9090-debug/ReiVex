package com.reivex.browser.downloads

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DownloadBootAutomationTest {
    @Test fun receiverOnlyBecomesEnabledOnExplicitOptIn() {
        val context = RuntimeEnvironment.getApplication()
        val receiver = ComponentName(context, DownloadBootReceiver::class.java)
        assertFalse(DownloadBootAutomation.isEnabled(context))
        assertFalse(context.packageManager.getReceiverInfo(receiver, PackageManager.MATCH_DISABLED_COMPONENTS).enabled)
        DownloadBootAutomation.setEnabled(context, true)
        assertTrue(DownloadBootAutomation.isEnabled(context))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, context.packageManager.getComponentEnabledSetting(receiver))
        DownloadBootAutomation.setEnabled(context, false)
        assertFalse(DownloadBootAutomation.isEnabled(context))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, context.packageManager.getComponentEnabledSetting(receiver))
    }
}
