package com.reivex.browser.torrent

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException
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
class TorrentCreationDocumentsTest {
    @Test fun rejectsAnAliasOfAnyReviewedSourceBeforeOpeningTheDestination() {
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        val tree = DocumentsContract.buildTreeDocumentUri("example.test", "root")
        val source = DocumentsContract.buildDocumentUriUsingTree(tree, "root/selected.mp4")
        val alias = DocumentsContract.buildDocumentUri("example.test", "root/selected.mp4")
        val other = DocumentsContract.buildDocumentUriUsingTree(tree, "root/second.mp4")
        val error = assertThrows(IOException::class.java) {
            runBlocking { exportTorrentCreation(resolver, alias, listOf(other, source), byteArrayOf(42)) }
        }
        assertEquals("Invalid torrent destination", error.message)
    }

    @Test fun rejectsAnExportWithoutReviewedSourcesOrWithoutAnAndroidDocument() {
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        val source = DocumentsContract.buildDocumentUri("example.test", "selected.mp4")
        for ((destination, reviewed) in listOf(
            source to emptyList(),
            Uri.parse("file:///not-an-android-picker-result") to listOf(source),
        )) {
            val error = assertThrows(IOException::class.java) {
                runBlocking { exportTorrentCreation(resolver, destination, reviewed, byteArrayOf(42)) }
            }
            assertEquals("Invalid torrent destination", error.message)
        }
    }
}
