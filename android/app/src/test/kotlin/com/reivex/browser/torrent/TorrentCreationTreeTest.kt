package com.reivex.browser.torrent

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], manifest = Config.NONE)
class TorrentCreationTreeTest {
    @Test fun scansOnlyExplicitTreeAndPreservesRelativePaths() {
        val provider = TreeProvider()
        val snapshot = read(provider)
        assertEquals("Origem", snapshot.rootName)
        assertEquals(listOf(listOf("A", "item.txt"), listOf("outro.txt")), snapshot.files.map { it.path })
        assertEquals(listOf(4L, 7L), snapshot.files.map { it.size })
        assertEquals(listOf("a/file", "z"), snapshot.files.map { DocumentsContract.getDocumentId(it.uri) })
        assertEquals(listOf("root", "root", "a"), provider.queries)
    }

    @Test fun refusesIncompleteOrUnverifiedListingsBeforeAcceptingSources() {
        for (provider in listOf(
            TreeProvider(loading = true), TreeProvider(unconfirmed = true),
            TreeProvider(repeated = true), TreeProvider(unknownSize = true),
        )) {
            assertThrows(TorrentTreeReadFailure::class.java) { read(provider) }
        }
    }

    @Test @Config(sdk = [28])
    fun olderAndroidLeavesTheFlatWorkflowAvailableWithoutCallingTheMissingTreeApi() {
        val provider = TreeProvider()
        val failure = assertThrows(TorrentTreeReadFailure::class.java) { read(provider) }
        assertEquals("Escolher uma pasta exige Android 10 ou posterior. Você ainda pode escolher arquivos.", failure.message)
        assertEquals(emptyList<String>(), provider.queries)
    }

    private fun read(provider: TreeProvider): TorrentCreationTree {
        val application = RuntimeEnvironment.getApplication()
        provider.attachInfo(application, ProviderInfo().apply { authority = AUTHORITY })
        ShadowContentResolver.registerProviderInternal(AUTHORITY, provider)
        val tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root")
        return runBlocking { readTorrentCreationTree(application.contentResolver, tree) }
    }

    class TreeProvider(
        private val loading: Boolean = false,
        private val unconfirmed: Boolean = false,
        private val repeated: Boolean = false,
        private val unknownSize: Boolean = false,
    ) : ContentProvider() {
        val queries = mutableListOf<String>()
        override fun onCreate() = true

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?,
        ): Cursor {
            val id = DocumentsContract.getDocumentId(uri)
            queries += id
            val children = uri.lastPathSegment == "children"
            return MatrixCursor(requireNotNull(projection).map { it }.toTypedArray()).apply {
                fun add(id: String, name: String, mime: String, size: Long?) {
                    newRow().also { row ->
                        row.add(Document.COLUMN_DOCUMENT_ID, id)
                        row.add(Document.COLUMN_DISPLAY_NAME, name)
                        row.add(Document.COLUMN_MIME_TYPE, mime)
                        row.add(Document.COLUMN_FLAGS, 0)
                        row.add(Document.COLUMN_SIZE, size)
                    }
                }
                if (!children) add("root", "Origem", Document.MIME_TYPE_DIR, null)
                else if (id == "root") {
                    extras = Bundle().apply { putBoolean(DocumentsContract.EXTRA_LOADING, loading) }
                    add("z", "outro.txt", "text/plain", 7L)
                    add("a", "A", Document.MIME_TYPE_DIR, null)
                } else {
                    add(if (repeated) "z" else "a/file", "item.txt", "text/plain", if (unknownSize) null else 4L)
                }
            }
        }

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
            check(method == "android:isChildDocument")
            return Bundle().apply { putBoolean("result", !unconfirmed) }
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("No writes expected")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("No writes expected")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
            error("No writes expected")
    }

    private companion object { const val AUTHORITY = "reivex.test.torrent.tree" }
}
