package com.reivex.browser.downloads

import android.app.Application
import android.net.Uri
import java.io.File
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadRecordUndoStoreTest {
    private class TestCodec : DownloadSecretCodec {
        private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        override fun encrypt(text: String): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()))
        }
        override fun decrypt(text: String): String {
            val bytes = Base64.getDecoder().decode(text)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            return cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8)
        }
    }

    private fun store(): DownloadStore {
        val app = RuntimeEnvironment.getApplication()
        app.deleteDatabase("reivex_downloads.db")
        return DownloadStore(app, TestCodec())
    }

    private fun seedComplete(store: DownloadStore, output: File, url: String = "https://example.test/file.mp4"): DownloadItem =
        runBlocking {
            val queued = store.enqueue(
                url = url, name = "file.mp4", destination = "", expectedHash = "", hashType = "SHA-256",
                headers = emptyMap(),
            )
            store.mutate(queued.id) {
                it.put("state", "COMPLETE").put("output", Uri.fromFile(output).toString())
                    .put("bytes", output.length()).put("total", output.length())
            }
        }.let { requireNotNull(store.get(it.id)) }

    @Test fun hidesAndRestoresOnlyTheSameCompletedRowAndLeavesOutputAndEncryptedSecretUntouched() {
        val store = store()
        val output = File(RuntimeEnvironment.getApplication().cacheDir, "undo-${UUID.randomUUID()}.bin")
        output.writeBytes(byteArrayOf(1, 7, 9, 3))
        val item = seedComplete(store, output)
        val originalSecret = item.json.getString("secret")
        val originalSignature = item.json.getString("signature")
        val now = System.currentTimeMillis()

        val ticket = store.hideCompletedRecord(item, "default", now)
        assertNull(store.get(item.id))
        assertFalse(store.all().any { it.id == item.id })
        val hiddenData = rawData(item.id)
        assertEquals("COMPLETE", hiddenData.optString("state"))
        assertEquals(item.output, hiddenData.optString("output"))
        assertEquals(originalSecret, hiddenData.optString("secret"))
        assertTrue(hiddenData.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY))
        assertEquals(byteArrayOf(1, 7, 9, 3).toList(), output.readBytes().toList())

        val restored = store.undoCompletedRecord(ticket, "default", now + 1)
        assertNotNull(store.get(item.id))
        assertEquals("COMPLETE", restored.state)
        assertEquals(item.generation, restored.generation)
        assertEquals(item.output, restored.output)
        assertEquals(originalSecret, restored.json.getString("secret"))
        assertEquals(originalSignature, restored.json.getString("signature"))
        assertTrue(store.all().any { it.id == item.id })
        assertEquals(byteArrayOf(1, 7, 9, 3).toList(), output.readBytes().toList())
    }

    @Test fun profileChangeExpiryAndNewDuplicatePreventUndo() {
        val store = store()
        val output = File(RuntimeEnvironment.getApplication().cacheDir, "undo-${UUID.randomUUID()}.bin")
        output.writeBytes(byteArrayOf(4, 2))
        val item = seedComplete(store, output)
        val now = System.currentTimeMillis()
        val ticket = store.hideCompletedRecord(item, "default", now)

        assertThrows(IllegalStateException::class.java) {
            store.undoCompletedRecord(ticket, "11111111-1111-1111-1111-111111111111", now + 1)
        }
        assertThrows(IllegalStateException::class.java) {
            store.undoCompletedRecord(ticket, "default", ticket.expiresAtMillis)
        }
        assertNull(store.get(item.id))

        runBlocking {
            store.enqueue(
                url = "https://example.test/file.mp4", name = "new-file.mp4", destination = "",
                expectedHash = "", hashType = "SHA-256", headers = emptyMap(),
            )
        }
        assertThrows(IllegalStateException::class.java) {
            store.undoCompletedRecord(ticket, "default", now + 2)
        }
        assertNull(store.get(item.id))
    }

    private fun rawData(id: String): JSONObject {
        val app = RuntimeEnvironment.getApplication()
        return ReiVexDownloadsDatabase(app).use { db ->
            db.read { connection ->
                connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(id)).use {
                    assertTrue(it.moveToFirst())
                    JSONObject(it.getString(0))
                }
            }
        }
    }
}
