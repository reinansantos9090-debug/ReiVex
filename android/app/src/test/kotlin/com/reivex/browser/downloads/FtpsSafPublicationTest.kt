package com.reivex.browser.downloads

import android.app.Application
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.documentfile.provider.DocumentFile
import com.reivex.browser.filehub.ftps.FtpsEndpoint
import com.reivex.browser.filehub.ftps.FtpsFile
import com.reivex.browser.filehub.ftps.FtpsQueuedSecret
import com.reivex.browser.filehub.ftps.FtpsQueuedSource
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], shadows = [FtpsSafPublicationTest.SafResolverShadow::class])
class FtpsSafPublicationTest {
    private lateinit var context: Context
    private val tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT)
    private val expected = ByteArray(131_079) { (it * 37).toByte() }
    private val previous = byteArrayOf(5, 8, 13)
    private lateinit var provider: FixtureProvider
    private lateinit var store: DownloadStore

    @Before fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        // Model the selected tree grant only; all document operations use the real resolver/provider.
        context = object : ContextWrapper(app) {
            override fun checkCallingOrSelfUriPermission(uri: Uri, modeFlags: Int): Int =
                if (uri.authority == AUTHORITY && DocumentsContract.isTreeUri(uri) &&
                    DocumentsContract.getTreeDocumentId(uri) == ROOT
                ) PackageManager.PERMISSION_GRANTED else super.checkCallingOrSelfUriPermission(uri, modeFlags)
        }
        val info = ProviderInfo().apply {
            authority = AUTHORITY
            name = FixtureProvider::class.java.name
            packageName = context.packageName
            applicationInfo = context.applicationInfo
            exported = true
            grantUriPermissions = true
            readPermission = MANAGE_DOCUMENTS
            writePermission = MANAGE_DOCUMENTS
        }
        val packageManager = shadowOf(context.packageManager)
        packageManager.addOrUpdateProvider(info)
        packageManager.addIntentFilterForProvider(
            ComponentName(info.packageName, info.name),
            IntentFilter(DocumentsContract.PROVIDER_INTERFACE),
        )
        shadowOf(app).grantPermissions(MANAGE_DOCUMENTS)
        provider = Robolectric.buildContentProvider(FixtureProvider::class.java).create(info).get()
        assertTrue(DocumentsContract.isDocumentUri(context, uri(ROOT)))
        assertTrue(DocumentFile.fromTreeUri(context, tree)?.canWrite() == true)
        store = DownloadStore(context, object : DownloadSecretCodec {
            override fun encrypt(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())
            override fun decrypt(text: String) = String(Base64.getDecoder().decode(text))
        })
    }

    @Test fun persistedFinalUriIsNeverOpenedOrReplaced() = runBlocking<Unit> {
        val original = provider.add(FILENAME, previous)
        val item = saving(output = uri(original))
        val error = runCatching { publishVerifiedFtps(context, store, item, store.ftpsPrivateStage(item)) }.exceptionOrNull()

        assertTrue(error is IOException)
        assertEquals(emptyList<String>(), provider.created)
        assertEquals(emptyList<Pair<String, String>>(), provider.opened)
        assertEquals(emptyList<Rename>(), provider.renames)
        assertEquals(emptyList<String>(), provider.deleted)
        assertArrayEquals(previous, provider.read(original))
        assertEquals(uri(original).toString(), store.get(item.id)?.output)
    }

    @Test fun copiesExactBytesBeforeRenamingAndDoesNotOverwriteCollision() = runBlocking<Unit> {
        val original = provider.add(FILENAME, previous)
        val item = saving()
        val final = publishVerifiedFtps(context, store, item, store.ftpsPrivateStage(item))

        val temp = provider.created.single()
        val rename = provider.renames.single()
        assertEquals(temp, rename.id)
        assertEquals(ftpsPendingDocumentName(item.id, item.generation), rename.from)
        assertEquals("report (1).bin", rename.to)
        assertArrayEquals(expected, rename.contents)
        assertEquals(emptyList<String>(), provider.deleted)
        val finalId = DocumentsContract.getDocumentId(final)
        // Publication can reopen the newly renamed file for a read-only filesystem identity check.
        assertEquals(listOf(temp to "w"), provider.opened.filter { (_, mode) -> mode != "r" })
        assertTrue(provider.opened.filter { (_, mode) -> mode == "r" }.all { (id, _) -> id == finalId })
        assertEquals(rename.to, provider.name(finalId))
        assertArrayEquals(expected, provider.read(finalId))
        assertArrayEquals(previous, provider.read(original))
        assertEquals(final.toString(), store.get(item.id)?.output)
    }

    @Test fun failedRenameDeletesOnlyIdenticalConfirmedTemporaryDocument() = runBlocking<Unit> {
        val original = provider.add(FILENAME, previous)
        provider.renameFailure = RenameFailure.UNCHANGED
        val item = saving()
        val error = runCatching { publishVerifiedFtps(context, store, item, store.ftpsPrivateStage(item)) }.exceptionOrNull()

        assertTrue(error is IOException)
        val temp = provider.created.single()
        assertEquals(temp, provider.renames.single().id)
        assertEquals(listOf(temp to "w"), provider.opened)
        assertEquals(listOf(temp), provider.deleted)
        assertArrayEquals(previous, provider.read(original))
        assertEquals("", store.get(item.id)?.output)
    }

    @Test fun ambiguousRenameFailureDoesNotDeleteTheSameUriUnderAnotherName() = runBlocking<Unit> {
        val original = provider.add(FILENAME, previous)
        provider.renameFailure = RenameFailure.CHANGED_NAME
        val item = saving()
        val error = runCatching { publishVerifiedFtps(context, store, item, store.ftpsPrivateStage(item)) }.exceptionOrNull()

        assertTrue(error is IOException)
        val temp = provider.created.single()
        val rename = provider.renames.single()
        assertEquals(listOf(temp to "w"), provider.opened)
        assertEquals(emptyList<String>(), provider.deleted)
        assertEquals(rename.to, provider.name(temp))
        assertArrayEquals(expected, provider.read(temp))
        assertArrayEquals(previous, provider.read(original))
        assertEquals(uri(temp).toString(), store.get(item.id)?.output)
    }

    @Test fun reviewedSftpPublishesOnlyItsOwnPendingDocument() = runBlocking<Unit> {
        val regular = saving()
        val stage = store.ftpsPrivateStage(regular)
        val unrelated = provider.add(ftpsPendingDocumentName(regular.id, regular.generation), previous)
        val sftp = store.mutate(regular.id) { row ->
            row.remove(DOWNLOAD_FTPS_SOURCE)
            row.put(DOWNLOAD_SFTP_SOURCE, true)
        }
        val otherPending = uri(unrelated)
        assertEquals(null, confirmedReviewedRemotePendingOutput(context, sftp, otherPending, ReviewedRemoteSource.SFTP))
        assertEquals(null, confirmedFtpsPendingOutput(context, sftp, otherPending))
        val documented = publishVerifiedReviewedRemote(context, store, sftp, stage, ReviewedRemoteSource.SFTP)
        val renamed = provider.renames.single()
        assertEquals(".reivex-sftp-${sftp.id}.${sftp.generation}.part", renamed.from)
        assertArrayEquals(expected, renamed.contents)
        assertArrayEquals(previous, provider.read(unrelated))
        assertEquals(documented.toString(), store.get(sftp.id)?.output)
    }

    @Test fun ambiguousProtocolCannotOpenOrModifyDocuments() = runBlocking<Unit> {
        val regular = saving()
        val stage = store.ftpsPrivateStage(regular)
        val ambiguous = store.mutate(regular.id) { it.put(DOWNLOAD_SFTP_SOURCE, true) }
        ReviewedRemoteSource.entries.forEach { source ->
            val result = runCatching { publishVerifiedReviewedRemote(context, store, ambiguous, stage, source) }
            assertTrue(result.exceptionOrNull() is IOException)
        }
        assertTrue(provider.created.isEmpty())
        assertTrue(provider.opened.isEmpty())
        assertTrue(provider.deleted.isEmpty())
    }

    private suspend fun saving(output: Uri? = null): DownloadItem {
        val endpoint = requireNotNull(FtpsEndpoint.parse("files.example.org", "21", "/base"))
        val source = requireNotNull(FtpsQueuedSource.review(
            endpoint, emptyList(), FtpsFile(FILENAME, expected.size.toLong(), null), UUID.randomUUID(),
        ))
        val request = requireNotNull(FtpsQueuedSecret.create(source, "fixture", "pass"))
        val queued = store.enqueueReviewedFtps(request, tree.toString())
        val item = store.mutate(queued.id) { row ->
            row.put("state", "SAVING").put("bytes", expected.size.toLong())
            output?.let { row.put("output", it.toString()) }
        }
        store.ftpsPrivateStage(item).writeBytes(expected)
        return item
    }

    private fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    enum class RenameFailure { UNCHANGED, CHANGED_NAME }

    data class Rename(val id: String, val from: String, val to: String, val contents: ByteArray)

    @Implements(ContentResolver::class)
    class SafResolverShadow : ShadowContentResolver() {
        // For this provider, model the framework adapter that passes queries in the Bundle overload.
        // Robolectric otherwise sends them to DocumentsProvider's unsupported pre-O overload.
        @Implementation
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = if (uri.authority == AUTHORITY) super.query(uri, projection, Bundle(), null)
            else super.query(uri, projection, selection, selectionArgs, sortOrder)

        // Use the fixture's file-backed stream; Android's descriptor wrapper uses hidden
        // java.io fields unavailable in the JDK test worker.
        @Implementation
        override fun openOutputStream(uri: Uri, mode: String): OutputStream? = if (uri.authority == AUTHORITY) {
            (getProvider(uri) as FixtureProvider).openOutput(uri, mode)
        } else super.openOutputStream(uri, mode)
    }

    class FixtureProvider : DocumentsProvider() {
        private data class Entry(var name: String, val mime: String, val file: File)
        private val entries = linkedMapOf<String, Entry>()
        val created = mutableListOf<String>()
        val opened = mutableListOf<Pair<String, String>>()
        val renames = mutableListOf<Rename>()
        val deleted = mutableListOf<String>()
        var renameFailure: RenameFailure? = null
        private var nextId = 0

        fun add(name: String, bytes: ByteArray): String = createEntry(name, "application/octet-stream").also {
            entries.getValue(it).file.writeBytes(bytes)
        }
        fun read(id: String): ByteArray = entries.getValue(id).file.readBytes()
        fun name(id: String): String = entries.getValue(id).name

        fun openOutput(uri: Uri, mode: String): OutputStream {
            val id = DocumentsContract.getDocumentId(uri)
            check(isChildDocument(DocumentsContract.getTreeDocumentId(uri), id))
            val entry = entries[id] ?: throw FileNotFoundException(id)
            opened += id to mode
            check(mode == "w")
            return entry.file.outputStream()
        }

        private fun createEntry(name: String, mime: String): String {
            val id = "item-${++nextId}"
            val file = File.createTempFile("ftps-saf-", ".fixture", requireNotNull(context).cacheDir)
            entries[id] = Entry(name, mime, file)
            return id
        }

        override fun onCreate() = true

        override fun queryRoots(projection: Array<out String>?): Cursor =
            MatrixCursor(projection ?: arrayOf(DocumentsContract.Root.COLUMN_ROOT_ID))

        override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
            result(projection).apply { addDocument(this, documentId) }

        override fun queryChildDocuments(
            parentDocumentId: String,
            projection: Array<out String>?,
            sortOrder: String?,
        ): Cursor = result(projection).apply {
            if (parentDocumentId == ROOT) entries.keys.forEach { addDocument(this, it) }
        }

        override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
            parentDocumentId == ROOT && (documentId == ROOT || documentId in entries)

        override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
            check(parentDocumentId == ROOT)
            return createEntry(displayName, mimeType).also(created::add)
        }

        override fun renameDocument(documentId: String, displayName: String): String? {
            val entry = entries[documentId] ?: throw FileNotFoundException(documentId)
            renames += Rename(documentId, entry.name, displayName, entry.file.readBytes())
            val failure = renameFailure
            if (failure == RenameFailure.CHANGED_NAME) entry.name = displayName
            if (failure != null) throw FileNotFoundException("Fixture rejected rename")
            val renamed = "item-${++nextId}"
            entry.name = displayName
            entries.remove(documentId)
            entries[renamed] = entry
            return renamed
        }

        override fun deleteDocument(documentId: String) {
            val entry = entries.remove(documentId) ?: throw FileNotFoundException(documentId)
            deleted += documentId
            check(entry.file.delete())
        }

        override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
            val entry = entries[documentId] ?: throw FileNotFoundException(documentId)
            opened += documentId to mode
            return ParcelFileDescriptor.open(entry.file, ParcelFileDescriptor.parseMode(mode))
        }

        private fun result(projection: Array<out String>?) = MatrixCursor(projection ?: arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS, Document.COLUMN_SIZE,
        ))

        private fun addDocument(cursor: MatrixCursor, id: String) {
            val root = id == ROOT
            val entry = entries[id]
            if (!root && entry == null) throw FileNotFoundException(id)
            cursor.addRow(cursor.columnNames.map { column ->
                when (column) {
                    Document.COLUMN_DOCUMENT_ID -> id
                    Document.COLUMN_DISPLAY_NAME -> entry?.name ?: "Fixture"
                    Document.COLUMN_MIME_TYPE -> entry?.mime ?: Document.MIME_TYPE_DIR
                    Document.COLUMN_SIZE -> entry?.file?.length() ?: 0L
                    Document.COLUMN_FLAGS -> if (root) Document.FLAG_DIR_SUPPORTS_CREATE
                        else Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_RENAME or Document.FLAG_SUPPORTS_DELETE
                    else -> null
                }
            })
        }
    }

    companion object {
        private const val AUTHORITY = "com.reivex.ftps.test.documents"
        private const val ROOT = "root"
        private const val FILENAME = "report.bin"
        private const val MANAGE_DOCUMENTS = "android.permission.MANAGE_DOCUMENTS"
    }
}
