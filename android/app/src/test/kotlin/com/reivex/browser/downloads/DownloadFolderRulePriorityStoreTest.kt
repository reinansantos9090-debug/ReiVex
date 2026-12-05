package com.reivex.browser.downloads

import android.app.Application
import com.reivex.browser.downloads.DownloadDestinationRulePolicy.Priority
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadFolderRulePriorityStoreTest {
    private val tree = "content://com.android.externalstorage.documents/tree/primary%3AMovies"

    @Test fun loadAndSaveLegacyMalformedAndSelectedPriorities() {
        val input = JSONArray()
        listOf(null, 1, "normal", "high").forEachIndexed { index, priority ->
            input.put(JSONObject().put("id", "rule-$index").put("host", "example.test").put("tree", tree)
                .apply { if (priority != null) put("priority", priority) })
        }
        val entries = DownloadFolderRules.decode(input.toString())
        assertEquals(List(4) { tree }, entries.map { it.tree })
        assertEquals(listOf(null, null, Priority.NORMAL, Priority.HIGH), entries.map { it.rule.priority })
        val encoded = DownloadFolderRules.encode(entries)
        assertFalse(JSONArray(encoded).getJSONObject(0).has("priority"))
        assertEquals(entries, DownloadFolderRules.decode(encoded))
    }

    @Test fun providerGrantIsRequiredAtTheMomentOfEnqueue() {
        val context = RuntimeEnvironment.getApplication()
        assertThrows(IllegalArgumentException::class.java) {
            DownloadFolderRules.initialHighPriorityForEnqueue(context, tree, DownloadFolderRules.Suggestion(tree, Priority.HIGH))
        }
        assertFalse(DownloadFolderRules.initialHighPriorityForEnqueue(context, tree, null))
    }

    @Test fun newTaskKeepsPriorityAcrossReopenDeduplicationAndRenewal() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        val codec = object : DownloadSecretCodec {
            override fun encrypt(text: String) = "test:" + text
            override fun decrypt(text: String) = text.removePrefix("test:")
        }
        val store = DownloadStore(context, codec)
        suspend fun enqueue(file: String, high: Boolean) = store.enqueue(
            "https://example.test/$file", file, tree, "", "SHA-256", emptyMap(),
            initialHighPriority = high, recordQueueActivity = false,
        )
        val requestedHigh = DownloadFolderRules.Suggestion(tree, Priority.HIGH)
            .initialHighPriorityForEnqueue(tree) { true }
        val normal = enqueue("normal.zip", false)
        assertEquals(normal.id, enqueue("normal.zip", requestedHigh).id)
        assertEquals(0, store.get(normal.id)?.json?.optInt("priority"))
        val high = enqueue("high.zip", requestedHigh)
        assertEquals(high.id, enqueue("high.zip", false).id)
        val reopened = DownloadStore(context, codec)
        val saved = requireNotNull(reopened.get(high.id))
        assertEquals(1, saved.json.optInt("priority"))
        assertEquals(tree, saved.json.optString("destination"))
        assertEquals(high.id, chooseDownloadQueueAdmissions(listOf(normal, saved), emptyList(), emptyMap(), 1,
            System.currentTimeMillis()).single().id)
        val paused = store.mutate(high.id) { it.put("state", "PAUSED") }
        store.updateSource(high.id, "https://new.example.test/new.zip", emptyMap(), "", "SHA-256", tree, selectedTask = paused)
        assertEquals(1, store.get(high.id)?.json?.optInt("priority"))
    }
}
