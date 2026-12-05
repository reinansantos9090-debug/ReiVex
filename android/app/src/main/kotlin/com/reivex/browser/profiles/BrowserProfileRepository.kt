package com.reivex.browser.profiles

import android.content.Context
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import com.reivex.browser.offline.browserOfflineStore
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal const val DEFAULT_BROWSER_PROFILE_ID = "default"
private const val PROFILE_NAME_PREFIX = "reivex-profile-"
private const val MAX_NAMED_PROFILES = 8

/** Stable, non-secret app workspace key. The default profile keeps its legacy storage. */
internal data class BrowserProfile(val id: String, val label: String) {
    val isDefault: Boolean get() = id == DEFAULT_BROWSER_PROFILE_ID
    val workspaceKey: String get() = id
    val webViewName: String? get() = if (isDefault || !isProfileId(id)) null else PROFILE_NAME_PREFIX + id
}

/** A narrow seam keeps deletion recovery testable without a WebView provider. */
internal interface BrowserProfileRemovalApi {
    fun supportsMultiProfile(): Boolean
    fun deleteProfile(name: String): Boolean
}

internal interface BrowserProfileProviderApi : BrowserProfileRemovalApi {
    fun openProfile(name: String): Boolean
}

internal fun interface BrowserProfileLocalDataCleaner {
    fun clear(workspaceId: String)
}

internal object AndroidBrowserProfileApi : BrowserProfileProviderApi {
    override fun supportsMultiProfile(): Boolean =
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)

    override fun deleteProfile(name: String): Boolean = ProfileStore.getInstance().deleteProfile(name)

    override fun openProfile(name: String): Boolean = runCatching {
        ProfileStore.getInstance().getOrCreateProfile(name).name == name
    }.getOrDefault(false)
}

/** App-owned profile metadata. WebView profiles are only opened when a tab is created. */
internal class BrowserProfileRepository(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun profiles(): List<BrowserProfile> = listOf(BrowserProfile(DEFAULT_BROWSER_PROFILE_ID, "Padrão")) +
        readProfiles().filterNot { it.id in pendingDeletes() }

    @Synchronized
    fun profile(id: String): BrowserProfile? = profiles().firstOrNull { it.id == id }

    @Synchronized
    fun selectedId(): String = prefs.getString(SELECTED_ID, DEFAULT_BROWSER_PROFILE_ID)
        ?.takeIf { id -> id == DEFAULT_BROWSER_PROFILE_ID || profiles().any { it.id == id } }
        ?: DEFAULT_BROWSER_PROFILE_ID

    /** Resolves the saved selection without silently substituting the default on invalid metadata. */
    @Synchronized
    fun selectedProfileOrNull(): BrowserProfile? {
        val selected = prefs.getString(SELECTED_ID, DEFAULT_BROWSER_PROFILE_ID)
            ?: return BrowserProfile(DEFAULT_BROWSER_PROFILE_ID, "Padrão")
        return if (selected == DEFAULT_BROWSER_PROFILE_ID) {
            BrowserProfile(DEFAULT_BROWSER_PROFILE_ID, "Padrão")
        } else {
            profiles().firstOrNull { it.id == selected }
        }
    }

    @Synchronized
    fun create(labelInput: String): BrowserProfile? {
        val label = cleanProfileLabel(labelInput) ?: return null
        val current = readProfiles()
        if (current.size >= MAX_NAMED_PROFILES || current.any { it.label.equals(label, ignoreCase = true) }) return null
        val created = BrowserProfile(UUID.randomUUID().toString(), label)
        if (!prefs.edit().putString(PROFILES_KEY, encodeProfiles(current + created)).commit()) return null
        return created
    }

    @Synchronized
    fun select(id: String): Boolean {
        if (id != DEFAULT_BROWSER_PROFILE_ID && profiles().none { it.id == id }) return false
        return prefs.edit().putString(SELECTED_ID, id).commit()
    }

    /** Never substitutes the default profile when a named profile cannot be opened. */
    @Synchronized
    fun ensureProfileOpen(id: String, api: BrowserProfileProviderApi = AndroidBrowserProfileApi): Boolean {
        if (id == DEFAULT_BROWSER_PROFILE_ID) return true
        val name = profile(id)?.webViewName ?: return false
        if (!api.supportsMultiProfile()) return false
        return runCatching { api.openProfile(name) }.getOrDefault(false)
    }

    /** Records the intent first; a loaded WebView Profile cannot be deleted in this process. */
    @Synchronized
    fun requestDeletion(id: String): Boolean {
        if (id == DEFAULT_BROWSER_PROFILE_ID || readProfiles().none { it.id == id }) return false
        val pending = pendingDeletes() + id
        val edit = prefs.edit().putString(PENDING_KEY, JSONArray(pending).toString())
        if (selectedId() == id) edit.putString(SELECTED_ID, DEFAULT_BROWSER_PROFILE_ID)
        return edit.commit()
    }

    /** Run from Application.onCreate, before any named profile is opened in this process. */
    @Synchronized
    fun recoverPendingDeletions(
        api: BrowserProfileRemovalApi = AndroidBrowserProfileApi,
        cleaner: BrowserProfileLocalDataCleaner = BrowserProfileLocalDataCleaner { id -> deleteLocalProfileData(app, id) },
    ): Int {
        val queued = pendingDeletes()
        if (queued.isEmpty() || !api.supportsMultiProfile()) return 0
        var completed = 0
        queued.forEach { id ->
            val name = BrowserProfile(id, "").webViewName ?: return@forEach
            val completedCall = runCatching { api.deleteProfile(name) }.isSuccess
            if (!completedCall) return@forEach
            // true means deletion was scheduled; false means this WebView profile
            // is already absent. Some physical cleanup may remain asynchronous.
            if (runCatching { cleaner.clear(id) }.isFailure) return@forEach
            val remainingProfiles = readProfiles().filterNot { it.id == id }
            val remainingDeletes = pendingDeletes().filterNot { it == id }
            val metadataCommitted = prefs.edit()
                    .putString(PROFILES_KEY, encodeProfiles(remainingProfiles))
                    .putString(PENDING_KEY, JSONArray(remainingDeletes).toString())
                    .commit()
            if (metadataCommitted) {
                completed++
            }
        }
        return completed
    }

    private fun readProfiles(): List<BrowserProfile> = runCatching {
        val rows = JSONArray(prefs.getString(PROFILES_KEY, "[]"))
        buildList<BrowserProfile> {
            repeat(rows.length()) { index ->
                val row = rows.optJSONObject(index) ?: return@repeat
                val id = row.optString("id")
                val label = cleanProfileLabel(row.optString("label"))
                if (isProfileId(id) && label != null && none { it.id == id }) add(BrowserProfile(id, label))
            }
        }.take(MAX_NAMED_PROFILES)
    }.getOrDefault(emptyList())

    private fun pendingDeletes(): List<String> = runCatching {
        val rows = JSONArray(prefs.getString(PENDING_KEY, "[]"))
        buildList {
            repeat(rows.length()) { index ->
                val id = rows.optString(index)
                if (isProfileId(id) && id !in this) add(id)
            }
        }
    }.getOrDefault(emptyList())

    private fun encodeProfiles(profiles: List<BrowserProfile>): String = JSONArray().apply {
        profiles.forEach { put(JSONObject().put("id", it.id).put("label", it.label)) }
    }.toString()

    private companion object {
        const val PREFS = "reivex.browser_profiles"
        const val PROFILES_KEY = "profiles"
        const val SELECTED_ID = "selected"
        const val PENDING_KEY = "pending_delete"
    }
}

internal fun cleanProfileLabel(input: String): String? = input.trim()
    .takeIf { it.length in 1..48 && it.none(Char::isISOControl) }

internal fun isProfileId(value: String): Boolean = runCatching {
    UUID.fromString(value).toString() == value.lowercase()
}.getOrDefault(false)

private fun deleteLocalProfileData(context: Context, id: String) {
    if (!isProfileId(id)) return
    context.deleteSharedPreferences("reivex.browser_profile_session.$id")
    context.deleteSharedPreferences("reivex.start_page.$id")
    val iconHash = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    File(context.filesDir, "browser-favicons/$iconHash").deleteRecursively()
    check(browserOfflineStore(context, id).clear()) { "Offline workspace deletion deferred" }
}
