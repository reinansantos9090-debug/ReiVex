package com.reivex.browser.downloads

import android.content.Context
import android.content.ContextWrapper
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class DownloadDatabaseLifetimeTest {
    @Test fun transientProviderContextsUseTheSameQueueDatabase() {
        val app = RuntimeEnvironment.getApplication()
        val original = ReiVexDownloadsDatabase.shared(app)
        repeat(40) {
            val wrapper: Context = ContextWrapper(app)
            assertSame(original, ReiVexDownloadsDatabase.shared(wrapper))
        }
    }
}
