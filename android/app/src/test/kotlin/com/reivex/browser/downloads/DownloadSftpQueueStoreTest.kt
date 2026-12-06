package com.reivex.browser.downloads

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.reivex.browser.filehub.sftp.SftpEndpoint
import com.reivex.browser.filehub.sftp.SftpEntry
import com.reivex.browser.filehub.sftp.SftpPath
import com.reivex.browser.filehub.sftp.SftpQueuedSecret
import com.reivex.browser.filehub.sftp.SftpQueuedSource
import java.io.File
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadSftpQueueStoreTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val tree = DocumentsContract.buildTreeDocumentUri("fixture.documents", "authorized:folder")
    private val otherTree = DocumentsContract.buildTreeDocumentUri("fixture.documents", "authorized:another")
    private val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    private val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    // AndroidKeyStore itself is device QA; use authenticated ciphertext to exercise the row binding here.
    private val codec = object : DownloadSecretCodec {
        private val key = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
        override fun encrypt(text: String): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
            return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(text.toByteArray(Charsets.UTF_8)))
        }
        override fun decrypt(text: String): String {
            val bytes = Base64.getDecoder().decode(text)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            }
            return cipher.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8)
        }
    }

    private fun grant(folder: Uri = tree, flags: Int = read or write) {
        context.contentResolver.takePersistableUriPermission(folder, flags)
    }

    private fun request(scope: UUID = UUID.randomUUID()): SftpQueuedSecret {
        val pin = Base64.getEncoder().withoutPadding().encodeToString(ByteArray(32) { 17 })
        val endpoint = requireNotNull(SftpEndpoint.parse("fixture-host.example", "22", pin))
        val root = requireNotNull(SftpPath.parse("/reviewed"))
        val entry = SftpEntry(requireNotNull(root.child("result.pdf")), false, 30L, 123)
        val source = requireNotNull(SftpQueuedSource.review(endpoint, root, entry, scope))
        return requireNotNull(SftpQueuedSecret.create(source, "fixture-account", "fixture-passphrase"))
    }

    @Test fun storesSecretsOnlyInAuthenticatedEnvelopeAndDeduplicatesWithinExactDestination() = runBlocking<Unit> {
        grant()
        grant(otherTree)
        val store = DownloadStore(context, codec)
        val reviewed = request()
        val first = store.enqueueReviewedSftp(reviewed, tree.toString())
        val same = store.enqueueReviewedSftp(reviewed, tree.toString())
        val distinctDestination = store.enqueueReviewedSftp(reviewed, otherTree.toString())
        val distinctSession = store.enqueueReviewedSftp(request(), tree.toString())
        assertEquals(first.id, same.id)
        assertNotEquals(first.id, distinctDestination.id)
        assertNotEquals(first.id, distinctSession.id)
        val reopened = DownloadStore(context, codec)
        val persisted = requireNotNull(reopened.get(first.id))
        val row = persisted.json
        assertTrue(row.optBoolean(DOWNLOAD_SFTP_SOURCE))
        assertFalse(row.has(DOWNLOAD_FTPS_SOURCE))
        assertFalse(row.canEditOrdinaryHttpTimeouts())
        assertFalse(runCatching { reopened.secret(persisted) }.isSuccess)
        assertFalse(reopened.browserProfileBound(persisted))
        val raw = row.toString()
        for (privateValue in listOf("fixture-account", "fixture-passphrase", "fixture-host.example", "/reviewed", "headers")) {
            assertFalse(raw.contains(privateValue))
        }
        val authorized = requireNotNull(reopened.reviewedSftpRequest(persisted))
        assertArrayEquals("fixture-passphrase".toByteArray(), authorized.passwordBytes())
        assertEquals("/reviewed/result.pdf", authorized.source.reviewed.path.absolute)
        assertTrue(reopened.sftpQueueDestinationPermitted(persisted))
        assertNotEquals(reopened.partial(first.id), reopened.sftpPrivateStage(persisted))
        assertTrue(reopened.sftpPrivateStage(persisted).name.endsWith(".0.sftp.part"))
    }

    @Test fun rejectsSwappedEnvelopeAndChangedDestinationOrSourceWithoutOpeningAGenericSecret() = runBlocking<Unit> {
        grant()
        grant(otherTree)
        val store = DownloadStore(context, codec)
        val first = store.enqueueReviewedSftp(request(), tree.toString())
        val second = store.enqueueReviewedSftp(request(), tree.toString())
        fun altered(change: (JSONObject) -> Unit): DownloadItem =
            DownloadItem(JSONObject(first.json.toString()).apply(change))
        assertNull(store.reviewedSftpRequest(altered { it.put("secret", second.json.getString("secret")) }))
        assertNull(store.reviewedSftpRequest(altered { it.put("destination", otherTree.toString()) }))
        assertNull(store.reviewedSftpRequest(altered { it.put("signature", "f".repeat(64)) }))
        assertNull(store.reviewedSftpRequest(altered { it.put("name", "unreviewed.pdf") }))
        assertNull(store.reviewedSftpRequest(altered { it.put("transferUri", otherTree.toString()) }))
        assertNull(store.reviewedSftpRequest(altered { it.remove("id") }))
        assertNull(store.reviewedSftpRequest(altered { it.put(DOWNLOAD_FTPS_SOURCE, true) }))
        assertNull(store.reviewedFtpsRequest(altered { it.put(DOWNLOAD_FTPS_SOURCE, true) }))
        assertNull(store.reviewedSftpRequest(altered { it.put(DOWNLOAD_SFTP_SOURCE, "true") }))
        val removedKey = object : DownloadSecretCodec {
            override fun encrypt(text: String): String = error("Unavailable")
            override fun decrypt(text: String): String = error("Unavailable")
        }
        assertNull(DownloadStore(context, removedKey).reviewedSftpRequest(first))
        assertTrue(runCatching { store.duplicatePaused(first) }.isFailure)
        assertTrue(runCatching {
            store.updateSource(first.id, "https://fixture.example/replacement", emptyMap(), "", "SHA-256", otherTree.toString())
        }.isFailure)
        assertEquals(tree.toString(), store.get(first.id)?.json?.optString("destination"))
    }

    @Test fun checksExactFolderAndBothPersistedPermissionsAgainOnRetry() = runBlocking<Unit> {
        val store = DownloadStore(context, codec)
        grant(flags = write)
        assertTrue(runCatching { store.enqueueReviewedSftp(request(), tree.toString()) }.isFailure)
        grant(flags = read)
        val nested = DocumentsContract.buildDocumentUriUsingTree(tree, "authorized:folder/file")
        assertTrue(runCatching { store.enqueueReviewedSftp(request(), nested.toString()) }.isFailure)
        assertTrue(runCatching { store.enqueueReviewedSftp(request(), "file:///not-authorized") }.isFailure)
        val queued = store.enqueueReviewedSftp(request(), tree.toString())
        val failed = store.mutate(queued.id) { it.put("state", "ERROR").put("bytes", 12).put("total", 30) }
        context.contentResolver.releasePersistableUriPermission(tree, write)
        assertFalse(store.sftpQueueDestinationPermitted(failed))
        assertTrue(runCatching { store.control(queued.id, "resume") }.isFailure)
        assertEquals("ERROR", store.get(queued.id)?.state)
        grant(flags = write)
        store.control(queued.id, "resume")
        val resumed = requireNotNull(store.get(queued.id))
        assertEquals("QUEUED", resumed.state)
        assertEquals(0L, resumed.bytes)
        assertEquals(-1L, resumed.total)
    }

    @Test fun restartOwnsOnlyItsGenerationAndCancelErasesAuthorizationAndStage() = runBlocking<Unit> {
        grant()
        val store = DownloadStore(context, codec)
        val queued = store.enqueueReviewedSftp(request(), tree.toString())
        val failed = store.mutate(queued.id) { it.put("state", "ERROR").put("bytes", 22) }
        val original = store.sftpPrivateStage(failed).apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val plainPartial = store.partial(failed.id).apply { writeBytes(byteArrayOf(99)) }
        store.control(queued.id, "restart")
        val restarted = requireNotNull(store.get(queued.id))
        assertEquals(1L, restarted.generation)
        assertEquals(0L, restarted.bytes)
        assertFalse(original.exists())
        assertArrayEquals(byteArrayOf(99), plainPartial.readBytes())
        val owned = store.sftpPrivateStage(restarted).apply { writeBytes(byteArrayOf(4, 5)) }
        val unowned = File(owned.parentFile, "${queued.id}.2.sftp.part").apply { writeBytes(byteArrayOf(6)) }
        store.control(queued.id, "cancel")
        val cancelled = requireNotNull(store.get(queued.id))
        assertEquals("CANCELLED", cancelled.state)
        assertFalse(cancelled.json.has("secret"))
        assertFalse(owned.exists())
        assertTrue(unowned.exists())
        assertNull(store.reviewedSftpRequest(cancelled))
        assertTrue(runCatching { store.control(queued.id, "restart") }.isFailure)
        store.forget(queued.id)
        assertNull(store.get(queued.id))
        assertArrayEquals(byteArrayOf(99), plainPartial.readBytes())
        assertTrue(unowned.exists())
    }

    @Test fun neverDeletesOrReusesExistingOutputAndClearsSecretOnlyAfterConfirmedPublication() = runBlocking<Unit> {
        grant()
        val store = DownloadStore(context, codec)
        val first = store.enqueueReviewedSftp(request(), tree.toString())
        val unrelated = File(context.filesDir, "already-exported").apply { writeBytes(byteArrayOf(5)) }
        store.mutate(first.id) { it.put("state", "ERROR").put("output", Uri.fromFile(unrelated).toString()) }
        assertTrue(runCatching { store.control(first.id, "resume") }.isFailure)
        assertTrue(runCatching { store.control(first.id, "restart") }.isFailure)
        store.control(first.id, "cancel")
        store.forget(first.id)
        assertArrayEquals(byteArrayOf(5), unrelated.readBytes())

        val second = store.enqueueReviewedSftp(request(), tree.toString())
        val output = DocumentsContract.buildDocumentUriUsingTree(tree, "authorized:folder/result.pdf")
        store.mutate(second.id) { it.put("state", "SAVING").put("output", output.toString()).put("bytes", 30L) }
        assertFalse(store.completeReviewedSftp(second.id, second.generation, output, 30L))
        store.mutate(second.id) { it.put("outputKeysAt", 1L) }
        assertFalse(store.completeReviewedSftp(second.id, second.generation, tree, 30L))
        assertFalse(store.completeReviewedSftp(second.id, second.generation + 1, output, 30L))
        assertFalse(store.completeReviewedSftp(second.id, second.generation, output, 29L))
        assertTrue(runCatching { store.complete(second.id, output) }.isFailure)
        context.contentResolver.releasePersistableUriPermission(tree, read)
        assertFalse(store.completeReviewedSftp(second.id, second.generation, output, 30L))
        assertTrue(requireNotNull(store.get(second.id)).json.has("secret"))
        grant(flags = read)
        assertTrue(store.completeReviewedSftp(second.id, second.generation, output, 30L))
        val complete = requireNotNull(store.get(second.id))
        assertEquals("COMPLETE", complete.state)
        assertEquals(output.toString(), complete.output)
        assertFalse(complete.json.has("secret"))
        assertNull(store.reviewedSftpRequest(complete))
    }
}
