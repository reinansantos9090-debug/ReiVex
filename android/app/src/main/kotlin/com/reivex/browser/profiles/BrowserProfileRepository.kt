package com.reivex.browser.profiles

import android.content.Context
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import com.reivex.browser.offline.browserOfflineStore
import com.reivex.browser.credentials.AndroidCredentialVault
import com.reivex.browser.proxy.DownloadProxySettingsStore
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

private val browserProfileMetadataLock = Any()

/** App-owned profile metadata. WebView profiles are only opened when a tab is created. */
internal class BrowserProfileRepository(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun profiles(): List<BrowserProfile> = synchronized(browserProfileMetadataLock) {
        listOf(BrowserProfile(DEFAULT_BROWSER_PROFILE_ID, "Padrão")) +
            readProfiles().filterNot { it.id in pendingDeletes() }
    }

    fun profile(id: String): BrowserProfile? = synchronized(browserProfileMetadataLock) {
        profiles().firstOrNull { it.id == id }
    }

    fun selectedId(): String = synchronized(browserProfileMetadataLock) {
        prefs.getString(SELECTED_ID, DEFAULT_BROWSER_PROFILE_ID)
            ?.takeIf { id -> id == DEFAULT_BROWSER_PROFILE_ID || profiles().any { it.id == id } }
            ?: DEFAULT_BROWSER_PROFILE_ID
    }

    /** Resolves the stored selection without defaulting when a named profile is invalid. */
    fun selectedProfileOrNull(): BrowserProfile? = synchronized(browserProfileMetadataLock) {
        val selected = prefs.getString(SELECTED_ID, DEFAULT_BROWSER_PROFILE_ID)
            ?: return@synchronized null
        profiles().firstOrNull { it.id == selected }
    }

    fun create(labelInput: String): BrowserProfile? = synchronized(browserProfileMetadataLock) {
        val label = cleanProfileLabel(labelInput) ?: return@synchronized null
        val current = readProfiles()
        if (current.size >= MAX_NAMED_PROFILES || current.any { it.label.equals(label, ignoreCase = true) }) {
            return@synchronized null
        }
        val created = BrowserProfile(UUID.randomUUID().toString(), label)
        if (!prefs.edit().putString(PROFILES_KEY, encodeProfiles(current + created)).commit()) {
            return@synchronized null
        }
        created
    }

    fun select(id: String): Boolean = synchronized(browserProfileMetadataLock) {
        if (id != DEFAULT_BROWSER_PROFILE_ID && profiles().none { it.id == id }) return@synchronized false
        prefs.edit().putString(SELECTED_ID, id).commit()
    }

    /** Never substitutes the default profile when a named profile cannot be opened. */
    fun ensureProfileOpen(id: String, api: BrowserProfileProviderApi = AndroidBrowserProfileApi): Boolean =
        synchronized(browserProfileMetadataLock) {
            if (id == DEFAULT_BROWSER_PROFILE_ID) return@synchronized true
            val name = profile(id)?.webViewName ?: return@synchronized false
            if (!api.supportsMultiProfile()) return@synchronized false
            runCatching { api.openProfile(name) }.getOrDefault(false)
        }



    /** Records the intent first; a loaded WebView Profile cannot be deleted in this process. */
    fun requestDeletion(id: String): Boolean = synchronized(browserProfileMetadataLock) {
        if (id == DEFAULT_BROWSER_PROFILE_ID || readProfiles().none { it.id == id }) return@synchronized false
        val pending = pendingDeletes() + id
        val edit = prefs.edit().putString(PENDING_KEY, JSONArray(pending).toString())
        if (selectedId() == id) edit.putString(SELECTED_ID, DEFAULT_BROWSER_PROFILE_ID)
        edit.commit()
    }

    /**
     * Must run on the UI thread before any Activity opens a named WebView Profile.
     * This phase only asks WebView to delete provider data; local disk cleanup is separate.
     */
    fun schedulePendingDeletions(api: BrowserProfileRemovalApi = AndroidBrowserProfileApi): List<String> {
        val queued = synchronized(browserProfileMetadataLock) { pendingDeletes() }
        if (queued.isEmpty() || !api.supportsMultiProfile()) return emptyList()
        return buildList {
            queued.forEach { id ->
                val name = BrowserProfile(id, "").webViewName ?: return@forEach
                val deleted = synchronized(browserProfileMetadataLock) {
                    if (id !in pendingDeletes()) false
                    else runCatching { api.deleteProfile(name) }.isSuccess
                }
                if (deleted) add(id)
            }
        }
    }

    /**
     * Run on Dispatchers.IO. The tombstone remains until the disk cleanup and metadata commit finish.
     * The metadata lock is held only for the final read/modify/commit, never while deleting files.
     */
    fun finishPendingDeletions(
        workspaceIds: Collection<String>,
        cleaner: BrowserProfileLocalDataCleaner = BrowserProfileLocalDataCleaner { id ->
            deleteLocalProfileData(app, id)
        },
    ): Int {
        var completed = 0
        workspaceIds.distinct().forEach { id ->
            if (!isProfileId(id)) return@forEach
            val stillPending = synchronized(browserProfileMetadataLock) { id in pendingDeletes() }
            if (!stillPending) return@forEach
            if (runCatching { cleaner.clear(id) }.isFailure) return@forEach

            val metadataCommitted = synchronized(browserProfileMetadataLock) {
                val pending = pendingDeletes()
                if (id !in pending) {
                    false
                } else {
                    val remainingProfiles = readProfiles().filterNot { it.id == id }
                    val remainingDeletes = pending.filterNot { it == id }
                    prefs.edit()
                        .putString(PROFILES_KEY, encodeProfiles(remainingProfiles))
                        .putString(PENDING_KEY, JSONArray(remainingDeletes).toString())
                        .commit()
                }
            }
            if (metadataCommitted) completed++
        }
        return completed
    }

    /** Synchronous compatibility path; production startup uses the two phases above. */
    fun recoverPendingDeletions(
        api: BrowserProfileRemovalApi = AndroidBrowserProfileApi,
        cleaner: BrowserProfileLocalDataCleaner = BrowserProfileLocalDataCleaner { id ->
            deleteLocalProfileData(app, id)
        },
    ): Int = finishPendingDeletions(schedulePendingDeletions(api), cleaner)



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
    check(File(context.filesDir, "browser-favicons/$iconHash").deleteRecursively()) {
        "Local favicon cleanup deferred"
    }
    check(browserOfflineStore(context, id).clear()) { "Offline workspace deletion deferred" }
    AndroidCredentialVault.deleteProfileData(context, id)
    DownloadProxySettingsStore(context).clear(id)
}
