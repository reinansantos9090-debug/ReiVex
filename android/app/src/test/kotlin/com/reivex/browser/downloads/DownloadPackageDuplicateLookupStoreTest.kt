package com.reivex.browser.downloads

import android.app.Application
import android.content.ContentValues
import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadPackageDuplicateLookupStoreTest {
    private object TestCodec : DownloadSecretCodec {
        override fun encrypt(text: String): String = "unused-test-fixture-ciphertext"
        override fun decrypt(text: String): String = error("The local advisory never decrypts request metadata")
    }

    private val app get() = RuntimeEnvironment.getApplication()
    private val profile = DEFAULT_BROWSER_PROFILE_ID

    @Test
    fun exactVisibleRowsMatchButOtherWorkspacesUnboundAndHiddenRowsDoNot() {
        app.deleteDatabase("reivex_downloads.db")
        val direct = "https://example.test/exact.mp4?q=1#start"
        val links = listOf(direct, "https://example.test/elsewhere.mp4", "https://example.test/unbound.mp4",
            "https://example.test/hidden.mp4", "https://example.test/failed.mp4", "https://example.test/retried.mp4")
        val store = DownloadStore(app, TestCodec)
        seed(direct, profile, true)
        seed(links[1], "11111111-1111-1111-1111-111111111111", true)
        seed(links[2], profile, false)
        seed(links[3], profile, true, hidden = true)
        seed(links[4], profile, true, state = "ERROR")
        seed(links[5], profile, true, state = "ERROR")
        seed(links[5], profile, true, state = "WAITING")
        assertEquals(setOf(direct, links[5]), runBlocking {
            store.existingPackageLinks(links + direct.replace("#start", "#end"), profile)
        })
    }

    @Test
    fun laterInsertStillHitsAtomicDuplicateGuardAcrossGroups() {
        app.deleteDatabase("reivex_downloads.db")
        val source = "https://example.test/race.mp4"
        val store = DownloadStore(app, TestCodec)
        assertEquals(emptySet<String>(), runBlocking { store.existingPackageLinks(listOf(source), profile) })

        val earlier = runBlocking {
            store.enqueue(
                url = source, name = "race.mp4", destination = "", expectedHash = "", hashType = "SHA-256",
                headers = emptyMap(), sessionWorkspaceId = profile,
            )
        }
        val group = store.createRegisteringPackageQueue("Pacote de teste")
        assertThrows(DownloadPackageDuplicateException::class.java) {
            runBlocking {
                store.enqueue(
                    url = source, name = "race.mp4", destination = "", expectedHash = "", hashType = "SHA-256",
                    headers = emptyMap(), sessionWorkspaceId = profile, initialQueueGroupId = group.id,
                )
            }
        }
        assertNotNull(store.get(earlier.id))
        assertEquals(setOf(source), runBlocking { store.existingPackageLinks(listOf(source), profile) })
    }

    private fun seed(url: String, workspaceId: String, bound: Boolean, state: String = "COMPLETE", hidden: Boolean = false) {
        val id = UUID.randomUUID().toString()
        val signature = downloadSourceSignature(url, workspaceId, bound)
        val data = JSONObject().put("id", id).put("state", state).put("signature", signature)
            .put("secret", "not annotated").put(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY, hidden)
        ReiVexDownloadsDatabase(app).use { db ->
            db.transaction { connection ->
                connection.insertOrThrow("native_downloads", null, ContentValues(3).apply {
                    put("id", id)
                    put("signature", signature)
                    put("data", data.toString())
                })
            }
        }
    }
}
