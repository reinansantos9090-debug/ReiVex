package com.reivex.browser.downloads

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.runBlocking
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28], manifest = Config.NONE)
class SafBatchRenameTest {
    private val tree = DocumentsContract.buildTreeDocumentUri("example.test", "root")
    private fun doc(path: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, "root/$path")
    private fun entry(name: String, uri: Uri = doc(name)) =
        SafFileEntry(uri, name, "application/octet-stream", 42L, isDirectory = false, canBatchRename = true)

    @Test fun previewRejectsNfcAndCaseCollisionsAndIndirectChildren() {
        val first = entry("one.tar.gz")
        val second = entry("two.tar.gz")
        val indirect = entry("inside.tar.gz", doc("nested/inside.tar.gz"))
        val gateway = Gateway(first, second, entry("CAFÉ-one.tar.gz"))
        val repo = AndroidSafFileManagerRepository(tree, Catalog(first, second, indirect), gateway)
        val prefix = repo.previewBatchRename(tree, listOf(first, indirect),
            DownloadRenameRule.Operation.Prefix("cafe\u0301-"))
        assertEquals(0, prefix.targets.size)
        assertTrue(prefix.previews[0].reason.orEmpty().contains("conflito"))
        assertTrue(prefix.previews[1].reason.orEmpty().contains("alterado"))
        val same = repo.previewBatchRename(tree, listOf(first, second),
            DownloadRenameRule.Operation.ReplaceLiteral("one", "two"))
        assertEquals(0, same.targets.size)
        assertTrue(gateway.calls.isEmpty())
    }

    @Test fun changedIdAndProviderAdjustedNameRebindThatItemThenStopTheRest() {
        val first = entry("one.tar.gz")
        val second = entry("two.tar.gz")
        val third = entry("three.tar.gz")
        val gateway = Gateway(first, second, third)
        val catalog = Catalog(first, second, third)
        val repo = AndroidSafFileManagerRepository(tree, catalog, gateway)
        val plan = repo.previewBatchRename(tree, listOf(first, second, third),
            DownloadRenameRule.Operation.Prefix("Novo-"))
        assertEquals(listOf("Novo-one.tar.gz", "Novo-two.tar.gz", "Novo-three.tar.gz"), plan.previews.map { it.after })
        gateway.providerRename = { old, requested ->
            val actual = if (old == second.uri) requested.replace("Novo-", "novo-") else requested
            entry(actual, doc(actual))
        }
        val result = repo.applyBatchRename(plan) { true }
        assertEquals(2, result.completed)
        assertEquals(1, result.remaining)
        assertTrue(result.problem.orEmpty().contains("ajustou"))
        assertEquals(listOf(first.uri, second.uri), gateway.calls)
        assertEquals(listOf(Triple(first.uri, doc("Novo-one.tar.gz"), "Novo-one.tar.gz"),
            Triple(second.uri, doc("novo-two.tar.gz"), "novo-two.tar.gz")), catalog.updated)
        assertTrue(gateway.direct.containsKey(third.uri))
    }

    @Test fun resultInAnotherFolderDoesNotRebindAndLeavesFollowingFileUntouched() {
        val first = entry("one.txt")
        val second = entry("two.txt")
        val catalog = Catalog(first, second)
        val gateway = Gateway(first, second)
        val repo = AndroidSafFileManagerRepository(tree, catalog, gateway)
        val plan = repo.previewBatchRename(tree, listOf(first, second), DownloadRenameRule.Operation.Prefix("New-"))
        gateway.providerRename = { _, requested -> entry(requested, doc("other/$requested")) }
        gateway.putInOtherFolder = true
        val unexpected = repo.applyBatchRename(plan) { true }
        assertEquals(0, unexpected.completed)
        assertEquals(1, unexpected.remaining)
        assertTrue(catalog.updated.isEmpty())
        assertEquals(listOf(first.uri), gateway.calls)
    }

    @Test fun completedCatalogRetainsStableIdentityAndRejectsAliasesAndStaleGeneration() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val codec = object : DownloadSecretCodec {
            override fun encrypt(text: String) = text
            override fun decrypt(text: String) = text
        }
        val store = DownloadStore(context, codec)
        val original = doc("guarded.mp4")
        val renamed = doc("fixed.mp4")
        val item = store.enqueue("https://example.test/guarded.mp4", "guarded.mp4", "", "", "SHA-256", emptyMap(),
            recordQueueActivity = false)
        store.mutate(item.id) {
            it.put("output", original.toString()).put("state", "COMPLETE").put("generation", 3)
                .put("bytes", 42L).put("total", 42L).put("name", "guarded.mp4").put("mime", "video/mp4")
        }
        val ownerKeys = setOf("uri:$original", "media:external:77")
        val alias = store.enqueue("https://example.test/alias.mp4", "alias.mp4", "", "", "SHA-256", emptyMap(),
            recordQueueActivity = false)
        store.mutate(alias.id) { it.put("output", "content://media/external_primary/downloads/77").put("state", "PAUSED") }
        assertTrue(store.reviewSafBatchOwners(mapOf(original to ownerKeys)).isEmpty())
        store.mutate(alias.id) { it.put("output", "").put("state", "CANCELLED") }
        val owner = checkNotNull(store.reviewSafBatchOwners(mapOf(original to ownerKeys))[original])
        store.mutate(item.id) { it.put("generation", 4) }
        assertFalse(store.rebindSafBatchOutput(owner, renamed, "fixed.mp4", setOf("uri:$renamed")))
        assertFalse(store.withSafBatchOwner(owner) { error("stale generation reached provider") })

        val fresh = checkNotNull(store.reviewSafBatchOwners(mapOf(original to ownerKeys))[original])
        val before = checkNotNull(store.get(item.id))
        assertTrue(store.withSafBatchOwner(fresh) {
            assertTrue(store.rebindSafBatchOutput(fresh, renamed, "fixed.mp4", setOf("uri:$renamed")))
        })
        val updated = checkNotNull(DownloadStore(context, codec).get(item.id))
        assertEquals("COMPLETE", updated.state)
        assertEquals(renamed.toString(), updated.output)
        assertEquals("fixed.mp4", updated.name)
        assertEquals(42L, updated.bytes)
        assertEquals(before.mime, updated.mime)
        assertEquals(before.generation, updated.generation)
        assertEquals(before.virtualUri, updated.virtualUri)
        assertEquals(before.json.optString("signature"), updated.json.optString("signature"))
    }

    private class Catalog(vararg rows: SafFileEntry) : FileManagerDownloadCatalog, SafBatchRenameCatalog {
        private val owners = rows.associate { it.uri to SafRenameOwnership(it.name, 1, it.uri.toString(), emptySet()) }
        val updated = mutableListOf<Triple<Uri, Uri, String>>()
        override fun operationBlockReason(uri: Uri): String? = error("Use reviewed owner")
        override fun onFileRenamed(oldUri: Uri, newUri: Uri, newName: String) = error("Use reviewed rebind")
        override fun reviewBatchOwners(uris: Set<Uri>) = owners.filterKeys { it in uris }
        override fun withBatchFileOwnership(owner: SafRenameOwnership, action: () -> Unit): Boolean =
            (owners[Uri.parse(owner.output)] == owner).also { if (it) action() }
        override fun rebindBatchFile(owner: SafRenameOwnership, newUri: Uri, actualName: String) {
            updated += Triple(Uri.parse(owner.output), newUri, actualName)
        }
    }

    private inner class Gateway(vararg rows: SafFileEntry) : SafFileManagerGateway {
        val direct = rows.associateByTo(linkedMapOf()) { it.uri }
        private val elsewhere = mutableMapOf<Uri, SafFileEntry>()
        var putInOtherFolder = false
        val calls = mutableListOf<Uri>()
        var providerRename: (Uri, String) -> SafFileEntry = { _, name -> entry(name) }
        override fun hasPersistedReadWriteGrant(treeUri: Uri) = true
        override fun normalizeWithinTree(treeUri: Uri, documentUri: Uri) =
            documentUri.takeIf { it == tree || it in direct || it in elsewhere }
        override fun isDirectory(documentUri: Uri) = documentUri == tree
        override fun isMember(treeUri: Uri, parentDirectory: Uri, documentUri: Uri) =
            documentUri in direct || documentUri in elsewhere
        override fun isFileDocument(documentUri: Uri) = documentUri in direct || documentUri in elsewhere
        override fun readFile(documentUri: Uri) = direct[documentUri] ?: elsewhere[documentUri]
        override fun list(treeUri: Uri, directoryUri: Uri) = direct.values.toList()
        override fun rename(uri: Uri, newName: String): Uri {
            calls += uri
            check(direct.remove(uri) != null)
            val actual = providerRename(uri, newName)
            (if (putInOtherFolder) elsewhere else direct)[actual.uri] = actual
            return actual.uri
        }
        override fun delete(uri: Uri) = false
    }
}
