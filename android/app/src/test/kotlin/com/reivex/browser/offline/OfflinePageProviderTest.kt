package com.reivex.browser.offline

import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.io.FileNotFoundException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class OfflinePageProviderTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun requiresMatchingPrivateUriAndReadOnlyMode() {
        val context = RuntimeEnvironment.getApplication()
        val provider = OfflinePageProvider().apply {
            attachInfo(context, ProviderInfo().apply {
                authority = context.packageName + ".offline-pages"
                exported = false
                grantUriPermissions = false
            })
        }
        val file = temp.newFile("archive.mhtml").apply { writeText("snapshot") }
        val token = OfflinePageProvider.issue(context.packageName, file)
        try {
            assertEquals("multipart/related", provider.getType(token))
            assertThrows(FileNotFoundException::class.java) { provider.openFile(token, "rw") }
            assertNull(provider.getType(token.buildUpon().scheme("https").build()))
            assertNull(provider.getType(token.buildUpon().appendQueryParameter("file", "other").build()))
            OfflinePageProvider.revoke(context.packageName, token.buildUpon().authority("other.app").build())
            ParcelFileDescriptor.AutoCloseInputStream(provider.openFile(token, "r")).use {
                assertEquals("snapshot", it.readBytes().decodeToString())
            }
        } finally {
            OfflinePageProvider.revoke(context.packageName, token)
        }
        assertThrows(FileNotFoundException::class.java) { provider.openFile(token, "r") }
        val expired = OfflinePageProvider.issue(context.packageName, file, SystemClock.elapsedRealtime() - 16 * 60_000L)
        assertThrows(FileNotFoundException::class.java) { provider.openFile(expired, "r") }
        assertNull(provider.getType(Uri.parse("content://${context.packageName}.offline-pages/pagina.mhtml")))
    }
}
