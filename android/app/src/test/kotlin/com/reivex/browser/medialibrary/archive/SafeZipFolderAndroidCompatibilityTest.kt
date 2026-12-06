package com.reivex.browser.medialibrary.archive

import android.app.Application
import android.content.ContentResolver
import android.content.ContextWrapper
import android.provider.DocumentsContract
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28], manifest = Config.NONE)
class SafeZipFolderAndroidCompatibilityTest {
    @Test fun refusesFolderCompressionBeforeOpeningProvidersOrStagingOnAndroid9() {
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getContentResolver(): ContentResolver = error("No document provider access expected")
            override fun getCacheDir(): File = error("No cache access expected")
        }
        val source = DocumentsContract.buildTreeDocumentUri("origin.test", "source")
        val destination = DocumentsContract.buildTreeDocumentUri("destination.test", "destination")
        val failure = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { SafeZipFolderOperations.compress(context, source, destination) }
        }
        assertEquals(SafeZipFolderOperations.UNSUPPORTED_ANDROID_MESSAGE, failure.message)
    }
}
