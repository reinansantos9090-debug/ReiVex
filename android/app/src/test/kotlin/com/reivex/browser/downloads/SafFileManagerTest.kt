package com.reivex.browser.downloads

import android.net.Uri
import android.provider.DocumentsContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SafFileManagerTest {
    private val tree = DocumentsContract.buildTreeDocumentUri("example.provider", "root")
    private val folder = DocumentsContract.buildDocumentUriUsingTree(tree, "root/nested")
    private val file = DocumentsContract.buildDocumentUriUsingTree(tree, "root/video.mp4")
    private val nestedFile = DocumentsContract.buildDocumentUriUsingTree(tree, "root/nested/inside.mp4")
    private val renamed = DocumentsContract.buildDocumentUriUsingTree(tree, "root/video-renamed.mp4")


    @Test fun normalizesSelectedRootAndTreeBackedChildDocumentUris() {
        val childDocument = DocumentsContract.buildDocumentUriUsingTree(tree, "root/nested")
        assertTrue(DocumentsContract.isTreeUri(childDocument))
        assertEquals(
            DocumentsContract.buildDocumentUriUsingTree(tree, "root"),
            normalizeSafDocumentWithinTree(tree, tree) { _, _ -> error("root requires no descendant query") },
        )
        assertEquals(
            childDocument,
            normalizeSafDocumentWithinTree(tree, childDocument) { parent, child ->
                parent == DocumentsContract.buildDocumentUriUsingTree(tree, "root") && child == childDocument
            },
        )
    }

    @Test fun normalizationRejectsDocumentsOutsideTheSelectedTree() {
        val outsideSameProvider = DocumentsContract.buildDocumentUriUsingTree(tree, "root2/private.mp4")
        val outsideProvider = DocumentsContract.buildDocumentUri("other.provider", "root/private.mp4")
        val descendant = { parent: Uri, child: Uri ->
            parent == DocumentsContract.buildDocumentUriUsingTree(tree, "root") &&
                child == file
        }
        assertEquals(null, normalizeSafDocumentWithinTree(tree, outsideSameProvider, descendant))
        assertEquals(null, normalizeSafDocumentWithinTree(tree, outsideProvider, descendant))
    }


    @Test fun openingRequiresValidatedMembershipAndReturnsCurrentDocumentMetadata() {
        val gateway = FakeGateway().apply {
            openEntry = SafFileEntry(file, "video.mp4", "video/mp4", 12, false)
        }
        val repo = repository(gateway)
        val opened = repo.resolveFileForOpen(file, tree)
        assertEquals(file, opened.uri)
        assertEquals("video.mp4", opened.name)
        assertEquals("video/mp4", opened.mimeType)
        assertEquals(listOf(file), gateway.readFileCalls)
    }

    @Test fun openingRejectsWrongParentAndNeverQueriesAnOutsideDocument() {
        val gateway = FakeGateway()
        val repo = repository(gateway)
        assertThrows(IllegalStateException::class.java) { repo.resolveFileForOpen(file, folder) }
        assertTrue(gateway.readFileCalls.isEmpty())
    }

    @Test fun openingRejectsAUriFromOutsideTheGrantedProvider() {
        val gateway = FakeGateway()
        val repo = repository(gateway)
        val outside = Uri.parse("content://other.provider/document/private")
        assertThrows(IllegalArgumentException::class.java) { repo.resolveFileForOpen(outside, tree) }
        assertTrue(gateway.readFileCalls.isEmpty())
    }

    @Test fun openingRechecksThePersistedGrant() {
        val gateway = FakeGateway()
        val repo = repository(gateway)
        gateway.hasGrant = false
        assertThrows(IllegalStateException::class.java) { repo.resolveFileForOpen(file, tree) }
        assertTrue(gateway.readFileCalls.isEmpty())
    }

    @Test fun missingPersistedWriteGrantIsDenied() {
        val gateway = FakeGateway().apply { hasGrant = false }
        val error = assertThrows(IllegalStateException::class.java) { repository(gateway) }
        assertTrue(error.message.orEmpty().contains("permissão"))
    }

    @Test fun revokedGrantIsCheckedAgainBeforeMutation() {
        val gateway = FakeGateway()
        val repo = repository(gateway)
        gateway.hasGrant = false
        assertThrows(IllegalStateException::class.java) { repo.delete(file, tree) }
        assertFalse(gateway.deleteCalled)
    }

    @Test fun renameRejectsCaseInsensitiveCollisionBeforeProviderMutation() {
        val gateway = FakeGateway().apply {
            entries = listOf(SafFileEntry(file, "video.mp4", "video/mp4", 12, false),
                SafFileEntry(Uri.parse("content://example.provider/tree/root/document/root/VIDEO.MP4"), "VIDEO.MP4", "video/mp4", 12, false))
        }
        assertThrows(IllegalStateException::class.java) { repository(gateway).rename(file, tree, "VIDEO.MP4") }
        assertFalse(gateway.renameCalled)
    }

    @Test fun renameStoresProviderReturnedUri() {
        val gateway = FakeGateway()
        val catalog = FakeCatalog()
        val result = repository(gateway, catalog).rename(file, tree, "new.mp4")
        assertEquals(renamed, result)
        assertEquals(Triple(file, renamed, "new.mp4"), catalog.changed)
    }

    @Test fun providerRenameFailureDoesNotUpdateCatalog() {
        val gateway = FakeGateway().apply { renameResult = null }
        val catalog = FakeCatalog()
        assertThrows(IllegalStateException::class.java) { repository(gateway, catalog).rename(file, tree, "new.mp4") }
        assertEquals(null, catalog.changed)
    }

    @Test fun providerUriOutsideGrantedTreeIsRejectedAndNotSaved() {
        val gateway = FakeGateway().apply { renameResult = Uri.parse("content://other.provider/document/outside") }
        val catalog = FakeCatalog()
        val failure = assertThrows(FileManagerProviderUriException::class.java) {
            repository(gateway, catalog).rename(file, tree, "new.mp4")
        }
        assertEquals(Uri.parse("content://other.provider/document/outside"), failure.providerUri)
        assertEquals(null, catalog.changed)
    }

    @Test fun catalogFailureReportsNewProviderUriInsteadOfClaimingRollback() {
        val gateway = FakeGateway()
        val catalog = FakeCatalog().apply { failUpdate = true }
        val failure = assertThrows(FileManagerCatalogUpdateException::class.java) {
            repository(gateway, catalog).rename(file, tree, "new.mp4")
        }
        assertEquals(renamed, failure.renamedUri)
    }

    @Test fun protectedActiveDownloadCannotBeRenamedOrDeleted() {
        val gateway = FakeGateway()
        val catalog = FakeCatalog().apply { blocked = "Download em andamento" }
        val repo = repository(gateway, catalog)
        assertThrows(IllegalStateException::class.java) { repo.rename(file, tree, "new.mp4") }
        assertThrows(IllegalStateException::class.java) { repo.delete(file, tree) }
        assertFalse(gateway.renameCalled)
        assertFalse(gateway.deleteCalled)
    }

    @Test fun directoriesCannotBeRenamedOrDeletedEvenWhenTheyAreChildren() {
        val gateway = FakeGateway()
        val repo = repository(gateway)
        assertThrows(IllegalStateException::class.java) { repo.rename(folder, tree, "renamed-folder") }
        assertThrows(IllegalStateException::class.java) { repo.delete(folder, tree) }
        assertFalse(gateway.renameCalled)
        assertFalse(gateway.deleteCalled)
    }

    @Test fun staleFileOrWrongParentIsRejectedBeforeDelete() {
        val gateway = FakeGateway()
        val repo = repository(gateway)
        assertThrows(IllegalStateException::class.java) { repo.delete(nestedFile, tree) }
        assertFalse(gateway.deleteCalled)
    }

    @Test fun sameUriRenameStillMigratesCatalogName() {
        val gateway = FakeGateway().apply { renameResult = file }
        val catalog = FakeCatalog()
        assertEquals(file, repository(gateway, catalog).rename(file, tree, "renamed.mp4"))
        assertEquals(Triple(file, file, "renamed.mp4"), catalog.changed)
    }

    @Test fun duplicateProviderRowsAreDeduplicatedByUri() {
        val gateway = FakeGateway().apply {
            val row = SafFileEntry(file, "video.mp4", "video/mp4", 12, false)
            entries = listOf(row, row)
        }
        assertEquals(1, repository(gateway).list(tree).size)
    }

    @Test fun nestedDirectoryIsPassedThroughForChildListing() {
        val gateway = FakeGateway()
        repository(gateway).list(folder)
        assertEquals(folder, gateway.lastListedDirectory)
    }

    private fun repository(gateway: FakeGateway, catalog: FakeCatalog = FakeCatalog()) =
        AndroidSafFileManagerRepository(tree, catalog, gateway)

    private class FakeCatalog : FileManagerDownloadCatalog {
        var blocked: String? = null
        var changed: Triple<Uri, Uri, String>? = null
        var failUpdate = false
        override fun operationBlockReason(uri: Uri): String? = blocked
        override fun onFileRenamed(oldUri: Uri, newUri: Uri, newName: String) {
            if (failUpdate) error("catalog write denied")
            changed = Triple(oldUri, newUri, newName)
        }
    }

    private inner class FakeGateway : SafFileManagerGateway {
        var hasGrant = true
        var entries = listOf(SafFileEntry(file, "video.mp4", "video/mp4", 12, false))
        var renameResult: Uri? = renamed
        var renameCalled = false
        var deleteCalled = false
        var lastListedDirectory: Uri? = null
        var openEntry: SafFileEntry? = null
        val readFileCalls = mutableListOf<Uri>()
        override fun hasPersistedReadWriteGrant(treeUri: Uri) = hasGrant
        override fun normalizeWithinTree(treeUri: Uri, documentUri: Uri): Uri? = documentUri.takeIf {
            it == tree || it == folder || it == file || it == nestedFile || it == renamed || it.toString().contains("VIDEO.MP4")
        }
        override fun isMember(treeUri: Uri, parentDirectory: Uri, documentUri: Uri) =
            (parentDirectory == tree && documentUri in setOf(folder, file, renamed)) ||
                (parentDirectory == folder && documentUri == nestedFile)
        override fun isDirectory(documentUri: Uri) = documentUri == tree || documentUri == folder
        override fun isFileDocument(documentUri: Uri) = documentUri == file || documentUri == nestedFile || documentUri == renamed || documentUri.toString().contains("VIDEO.MP4")
        override fun readFile(documentUri: Uri): SafFileEntry? {
            readFileCalls += documentUri
            return openEntry?.takeIf { it.uri == documentUri }
        }
        override fun list(treeUri: Uri, directoryUri: Uri): List<SafFileEntry> {
            lastListedDirectory = directoryUri
            return entries
        }
        override fun rename(uri: Uri, newName: String): Uri? { renameCalled = true; return renameResult }
        override fun delete(uri: Uri): Boolean { deleteCalled = true; return true }
    }
}
