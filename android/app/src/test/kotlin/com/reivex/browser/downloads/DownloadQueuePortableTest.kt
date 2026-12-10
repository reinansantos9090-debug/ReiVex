package com.reivex.browser.downloads

import android.app.Application
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadQueuePortableTest {
    private val password = "a long unique password".toCharArray()
    private val task = PortableDownloadTask("https://example.test/owned-video.mp4", "owned-video.mp4", "", "SHA-256", 4, 256, true)
    private fun store(): DownloadStore {
        val context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("reivex_downloads.db")
        return DownloadStore(context, object : DownloadSecretCodec {
            override fun encrypt(text: String) = "test:" + text
            override fun decrypt(text: String) = text.removePrefix("test:")
        })
    }

    @Test fun encryptedArchiveRoundTripsWithoutExposingNameOrUrlAndUsesFreshSalt() {
        val snapshot = PortableDownloadSnapshot(listOf(task), 4)
        val bytes = DownloadQueuePortable.encode(snapshot, password)
        val text = bytes.toString(Charsets.ISO_8859_1)
        assertFalse(text.contains(task.name))
        assertFalse(text.contains("example.test"))
        assertEquals(listOf(task), DownloadQueuePortable.decode(ByteArrayInputStream(bytes), password))
        assertFalse(bytes.contentEquals(DownloadQueuePortable.encode(snapshot, password)))
    }

    @Test fun wrongPasswordTamperingAndInvalidInputAreRejected() {
        val bytes = DownloadQueuePortable.encode(PortableDownloadSnapshot(listOf(task), 0), password)
        assertThrows(IllegalArgumentException::class.java) {
            DownloadQueuePortable.decode(bytes.inputStream(), "a different passphrase".toCharArray())
        }
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) { DownloadQueuePortable.decode(bytes.inputStream(), password) }
        assertThrows(IllegalArgumentException::class.java) {
            DownloadQueuePortable.encode(PortableDownloadSnapshot(listOf(task), 0), "short".toCharArray())
        }
        assertThrows(IllegalArgumentException::class.java) { DownloadQueuePortable.validate(task.copy(url = "https://example.test/file?token=secret")) }
        assertThrows(IllegalArgumentException::class.java) { DownloadQueuePortable.validate(task.copy(name = "../private.mp4")) }
        assertThrows(IllegalArgumentException::class.java) { DownloadQueuePortable.validate(task.copy(connections = 900)) }
    }

    @Test fun restoringIsAtomicPausedAndIdempotentWithoutChangingExistingRows() = runBlocking {
        val store = store()
        val existing = store.enqueue(task.url, task.name, "", "", "SHA-256", emptyMap())
        store.mutate(existing.id) { it.put("bytes", 123).put("state", "WAITING") }
        val before = store.get(existing.id)!!.json.toString()
        val second = task.copy(url = "https://example.test/other.mp4", name = "other.mp4")
        val result = store.importPortableQueue(listOf(task, second, second))
        assertEquals(1, result.added)
        assertEquals(2, result.duplicates)
        assertEquals(before, store.get(existing.id)!!.json.toString())
        val added = store.all().single { it.id != existing.id }
        assertEquals("PAUSED", added.state)
        assertEquals(0L, added.bytes)
        assertEquals("", added.output)
        assertEquals("", added.json.optString("destination"))
        assertEquals(4, added.json.optInt(DOWNLOAD_ITEM_CONNECTIONS))
        assertEquals(256, added.json.optInt(DOWNLOAD_ITEM_RATE))
        assertFalse(store.browserProfileBound(added))
        assertEquals(0, store.importPortableQueue(listOf(second)).added)
        val rows = store.all().map { it.json.toString() }
        assertThrows(IllegalArgumentException::class.java) { runBlocking {
            store.importPortableQueue(listOf(task.copy(url = "https://example.test/new.mp4"), second.copy(name = "bad/../name")))
        } }
        assertEquals(rows, store.all().map { it.json.toString() })
    }

    @Test fun snapshotExcludesBoundSessionsHeadersAndSignedLinks() = runBlocking {
        val store = store()
        store.enqueue(task.url, task.name, "", "", "SHA-256", emptyMap())
        store.enqueue("https://example.test/cookie.mp4", "cookie.mp4", "", "", "SHA-256", mapOf("Cookie" to "session=private"))
        store.enqueue("https://example.test/signed.mp4?signature=private", "signed.mp4", "", "", "SHA-256", emptyMap())
        val snapshot = store.portableQueueSnapshot()
        assertEquals(1, snapshot.tasks.size)
        assertEquals(2, snapshot.excluded)
        assertEquals(task.url, snapshot.tasks.single().url)
        val row = DownloadItem(JSONObject(store.all().first().json.toString()))
        assertNull(DownloadQueuePortable.task(row, JSONObject().put("url", task.url).put("headers", JSONObject())
            .put("workspaceId", "default").put("browserProfileBound", true)))
    }
    @Test fun snapshotExportsReadableTasksAndDisclosesUnreadableRowsWithoutDeletingThem() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val store = store()
        store.enqueue(task.url, task.name, "", "", "SHA-256", emptyMap(), recordQueueActivity = false)
        store.enqueue("https://example.test/private.mp4", "private.mp4", "", "", "SHA-256",
            mapOf("Cookie" to "session=private"), recordQueueActivity = false)
        val db = ReiVexDownloadsDatabase.shared(context)
        val brokenId = "37f28ca0-b29c-44bc-b850-79afb9014102"
        val original = "unreadable legacy row"
        db.transaction { sql ->
            sql.insertOrThrow("native_downloads", null, android.content.ContentValues().apply {
                put("id", brokenId)
                put("data", original)
            })
        }
        val snapshot = store.portableQueueSnapshot()
        assertEquals(listOf(task.url), snapshot.tasks.map { it.url })
        assertEquals(1, snapshot.excluded)
        assertEquals(1, snapshot.unreadable)
        assertEquals(snapshot.tasks, DownloadQueuePortable.decode(
            DownloadQueuePortable.encode(snapshot, password).inputStream(), password,
        ))
        val remaining = db.read { sql ->
            sql.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(brokenId)).use {
                assertTrue(it.moveToFirst())
                it.getString(0)
            }
        }
        assertEquals(original, remaining)
    }

    @Test fun unreadableCandidatesStillCountTowardTheBackupLimit() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val store = store()
        val db = ReiVexDownloadsDatabase.shared(context)
        fun addRow(sql: android.database.sqlite.SQLiteDatabase, id: String, raw: String) {
            sql.insertOrThrow("native_downloads", null, android.content.ContentValues().apply {
                put("id", id)
                put("data", raw)
            })
        }
        db.transaction { sql ->
            repeat(DownloadQueuePortable.MAX_TASKS) { index ->
                addRow(sql, "legacy-$index", "malformed record")
            }
            addRow(sql, "hidden", JSONObject().put(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY, true).toString())
        }
        assertEquals(DownloadQueuePortable.MAX_TASKS, store.portableQueueSnapshot().unreadable)
        db.transaction { sql -> addRow(sql, "one-more", "malformed record") }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { store.portableQueueSnapshot() }
        }
        Unit
    }
}
