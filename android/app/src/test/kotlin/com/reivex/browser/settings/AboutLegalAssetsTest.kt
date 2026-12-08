package com.reivex.browser.settings

import android.app.Application
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AboutLegalAssetsTest {
    @Test fun appPackagesItsCreditsAndCompleteApacheLicenseForOfflineReading() {
        val assets = RuntimeEnvironment.getApplication().assets
        fun read(name: String) = assets.open("licenses/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val notice = read("REIVEX-NOTICE.txt")
        assertTrue(notice.contains("ReiVex Local"))
        assertTrue(notice.contains("Third-party dependencies"))
        val license = read("REIVEX-Apache-2.0.txt")
        assertTrue(license.contains("Apache License"))
        assertTrue(license.contains("END OF TERMS AND CONDITIONS"))
        assertTrue(license.contains("http://www.apache.org/licenses/LICENSE-2.0"))
    }
}
