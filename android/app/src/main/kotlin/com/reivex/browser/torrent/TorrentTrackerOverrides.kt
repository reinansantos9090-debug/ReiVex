package com.reivex.browser.torrent

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale

internal enum class TorrentPrivacy { UNKNOWN, PRIVATE, PUBLIC }
internal enum class TorrentTrackerOrigin { EMBEDDED, GLOBAL_DEFAULT, USER_OVERRIDE }

internal data class TorrentTrackerRow(
    /** Kept in memory for exact removal; UI must render only [displayLabel]. */
    val url: String,
    val displayLabel: String,
    val origin: TorrentTrackerOrigin,
    val removable: Boolean,
)

internal data class TorrentTrackerReview(
    val stableTorrentId: String?,
    val privacy: TorrentPrivacy,
    val rows: List<TorrentTrackerRow>,
) {
    val canAdd: Boolean get() = privacy == TorrentPrivacy.PUBLIC && stableTorrentId != null
}

/** Pure policy and compact storage codec for explicit, per-torrent tracker overrides. */
internal object TorrentTrackerOverrides {
    const val MAX_PER_TORRENT = 20
    const val MAX_STORED_TORRENTS = 200
    private const val MAX_URL_LENGTH = 512
    private const val MAX_STORE_LENGTH = 512 * 1024

    /** Prefer v1 because it stays stable when a v1 torrent is also described as a hybrid. */
    fun stableId(identities: Set<TorrentIdentity>): String? =
        identities.firstOrNull { it.algorithm == "btih" }?.storedValue()
            ?: identities.firstOrNull { it.algorithm == "btmh" }?.storedValue()

    fun validateUrl(input: String): String? {
        val value = input.trim()
        if (value.length !in 1..MAX_URL_LENGTH || !torrentTrackerAllowed(value)) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        // New public overrides accept only conventional endpoints without path tokens or query.
        if (uri.rawQuery != null || uri.rawPath.orEmpty() !in setOf("", "/", "/announce", "/announce.php"))
            return null
        return value
    }

    fun review(
        identities: Set<TorrentIdentity>,
        privacy: TorrentPrivacy,
        embedded: List<String>,
        globalDefaults: List<String>,
        overrides: List<String>,
    ): TorrentTrackerReview {
        val id = stableId(identities)
        val rows = buildList {
            embedded.distinct().forEach { url ->
                val valid = url.takeIf(::torrentTrackerAllowed) ?: return@forEach
                add(TorrentTrackerRow(valid, displayLabel(valid, size + 1), TorrentTrackerOrigin.EMBEDDED, false))
            }
            if (privacy == TorrentPrivacy.PUBLIC) {
                globalDefaults.distinct().forEach { url ->
                    val valid = url.takeIf(::torrentTrackerAllowed) ?: return@forEach
                    add(TorrentTrackerRow(valid, displayLabel(valid, size + 1), TorrentTrackerOrigin.GLOBAL_DEFAULT, false))
                }
            }
            overrides.distinct().forEach { url ->
                val valid = validateUrl(url) ?: return@forEach
                add(TorrentTrackerRow(valid, displayLabel(valid, size + 1), TorrentTrackerOrigin.USER_OVERRIDE, true))
            }
        }
        return TorrentTrackerReview(id, privacy, rows)
    }

    /** Return additions only; callers must obtain privacy from verified local torrent metadata first. */
    fun additionalTrackers(
        privacy: TorrentPrivacy,
        currentTrackers: List<String>,
        globalDefaults: List<String>,
        overrides: List<String>,
    ): List<String> {
        if (privacy != TorrentPrivacy.PUBLIC) return emptyList()
        val seen = currentTrackers.toMutableSet()
        return (globalDefaults.filter(::torrentTrackerAllowed) + overrides.mapNotNull(::validateUrl)).filter(seen::add)
    }

    fun verifiedOverrides(
        identities: Set<TorrentIdentity>,
        storedTorrentId: String?,
        overrides: List<String>,
    ): List<String> = if (storedTorrentId != null && storedTorrentId == stableId(identities)) {
        overrides.mapNotNull(::validateUrl).distinct()
    } else emptyList()

    fun add(overrides: List<String>, input: String, alreadyPresent: Set<String> = emptySet()): List<String>? {
        val value = validateUrl(input) ?: return null
        if (value in alreadyPresent || overrides.any { validateUrl(it) == value }) return null
        if (overrides.size >= MAX_PER_TORRENT) return null
        return (overrides + value).distinct()
    }

    fun remove(overrides: List<String>, exactUrl: String): List<String> = overrides.filterNot { it == exactUrl }

    fun decodeStore(raw: String?): Map<String, List<String>> = if (raw.isNullOrBlank() || raw.length > MAX_STORE_LENGTH) emptyMap() else runCatching {
        val root = JSONObject(raw)
        val keys = root.keys()
        buildMap {
            while (keys.hasNext() && size < MAX_STORED_TORRENTS) {
                val id = keys.next()
                if (TorrentIdentity.parse(id) == null) continue
                val array = root.optJSONArray(id) ?: continue
                val trackers = buildList {
                    for (index in 0 until minOf(array.length(), MAX_PER_TORRENT)) {
                        val valid = validateUrl(array.optString(index)) ?: continue
                        if (valid !in this) add(valid)
                    }
                }
                if (trackers.isNotEmpty()) put(id, trackers)
            }
        }
    }.getOrDefault(emptyMap())

    fun encodeStore(store: Map<String, List<String>>): String {
        val result = JSONObject()
        store.entries.asSequence().filter { TorrentIdentity.parse(it.key) != null }
            .take(MAX_STORED_TORRENTS).forEach { (id, urls) ->
                val valid = urls.mapNotNull(::validateUrl).distinct().take(MAX_PER_TORRENT)
                if (valid.isNotEmpty()) result.put(id, JSONArray(valid))
            }
        return result.toString().also { require(it.length <= MAX_STORE_LENGTH) { "O limite de armazenamento de rastreadores foi atingido." } }
    }

    private fun displayLabel(url: String, ordinal: Int): String {
        val uri = URI(url)
        // Paths and queries can contain passkeys. The normalized host identifies the tracker.
        val scheme = uri.scheme.orEmpty().uppercase(Locale.ROOT)
        val host = uri.host.orEmpty().lowercase(Locale.ROOT)
        val port = if (uri.port >= 0) ":${uri.port}" else ""
        return "Rastreador $ordinal • $scheme • $host$port"
    }
}
