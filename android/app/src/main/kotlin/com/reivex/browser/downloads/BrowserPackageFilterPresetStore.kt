package com.reivex.browser.downloads

import android.content.Context
import android.content.SharedPreferences
import com.reivex.browser.downloads.BrowserPackageFilterPresetPolicy.Preset
import com.reivex.browser.downloads.BrowserPackageFilterPresetPolicy.Settings
import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import com.reivex.browser.profiles.isProfileId
import org.json.JSONArray
import org.json.JSONObject

/** Only the active, existing normal profile has a storage handle; no default fallback for a named profile. */
internal class BrowserPackageFilterPresetStore private constructor(
    private val profileId: String,
    private val activeProfile: () -> String?,
    private val preferences: (String) -> SharedPreferences,
) {
    constructor(context: Context, profileId: String) : this(profileId,
        activeProfile = { BrowserProfileRepository(context.applicationContext).selectedProfileOrNull()?.id },
        preferences = { name -> context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE) })

    enum class Change { SAVED, REMOVED, DUPLICATE, LIMIT, INVALID, UNAVAILABLE }

    fun read(): List<Preset>? = synchronized(lock) {
        validPrefs()?.let(::readPreferences)
    }

    fun save(rawName: String, filters: Settings): Change = synchronized(lock) {
        val name = BrowserPackageFilterPresetPolicy.name(rawName) ?: return Change.INVALID
        val snapshot = filters.validated() ?: return Change.INVALID
        val prefs = validPrefs() ?: return Change.UNAVAILABLE
        val saved = readPreferences(prefs)
        val key = BrowserPackageFilterPresetPolicy.nameKey(name)
        if (saved.any { BrowserPackageFilterPresetPolicy.nameKey(it.name) == key }) return Change.DUPLICATE
        if (saved.size >= BrowserPackageFilterPresetPolicy.MAX_PRESETS) return Change.LIMIT
        if (write(prefs, saved + Preset(name, snapshot))) Change.SAVED else Change.UNAVAILABLE
    }

    fun remove(name: String): Change = synchronized(lock) {
        val prefs = validPrefs() ?: return Change.UNAVAILABLE
        val saved = readPreferences(prefs)
        val remaining = saved.filterNot { it.name == name }
        if (saved.size == remaining.size) return Change.INVALID
        if (write(prefs, remaining)) Change.REMOVED else Change.UNAVAILABLE
    }

    private fun validPrefs(): SharedPreferences? {
        if (profileId != DEFAULT_BROWSER_PROFILE_ID && !isProfileId(profileId)) return null
        if (activeProfile() != profileId) return null
        // Named profile deletion already removes this app-owned profile session preferences file.
        return preferences("reivex.browser_profile_session.$profileId")
    }

    private fun readPreferences(prefs: SharedPreferences): List<Preset> =
        BrowserPackageFilterPresetCodec.decode(runCatching { prefs.getString(KEY, null) }.getOrNull())

    private fun write(prefs: SharedPreferences, presets: List<Preset>): Boolean {
        if (activeProfile() != profileId) return false
        val updated = prefs.edit()
        if (presets.isEmpty()) updated.remove(KEY) else updated.putString(KEY, BrowserPackageFilterPresetCodec.encode(presets))
        return updated.commit()
    }

    private companion object {
        const val KEY = "smart_download_filter_presets_v1"
        val lock = Any()
    }
}

internal object BrowserPackageFilterPresetCodec {
    private const val MAX_LENGTH = 16_384
    private val supportedKeys = setOf("name", "type", "size", "source", "extensions", "mime", "minBytes",
        "maxBytes", "minDuration", "maxDuration", "minPeak", "maxPeak", "minFps", "maxFps", "codec")

    fun encode(list: List<Preset>): String = JSONArray().apply {
        list.forEach { preset ->
            val filters = preset.filters
            put(JSONObject().put("name", preset.name).put("type", filters.type.name).put("size", filters.size.name)
                .put("source", filters.source?.name).put("extensions", JSONArray(filters.extensions.sorted()))
                .put("mime", filters.mime).put("minBytes", filters.minimumBytes).put("maxBytes", filters.maximumBytes)
                .put("minDuration", filters.minimumDuration).put("maxDuration", filters.maximumDuration)
                .put("minPeak", filters.minimumPeak).put("maxPeak", filters.maximumPeak)
                .put("minFps", filters.minimumFps).put("maxFps", filters.maximumFps).put("codec", filters.codec))
        }
    }.toString()

    fun decode(encoded: String?): List<Preset> {
        if (encoded == null || encoded.length > MAX_LENGTH) return emptyList()
        val rows = runCatching { JSONArray(encoded) }.getOrNull() ?: return emptyList()
        if (rows.length() > BrowserPackageFilterPresetPolicy.MAX_PRESETS) return emptyList()
        val seen = mutableSetOf<String>()
        return (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let(::decodeRow) }
            .filter { seen.add(BrowserPackageFilterPresetPolicy.nameKey(it.name)) }
    }

    private fun decodeRow(row: JSONObject): Preset? = runCatching {
        require(row.keys().asSequence().all { it in supportedKeys })
        val name = requireNotNull(row.string("name"))
        require(BrowserPackageFilterPresetPolicy.name(name) == name)
        val extensions = row.getJSONArray("extensions")
        require(extensions.length() <= 32)
        val ext = (0 until extensions.length()).map { extensions.get(it) as String }.toSet()
        require(ext.size == extensions.length())
        val settings = Settings(
            enumValueOf(requireNotNull(row.string("type"))), enumValueOf(requireNotNull(row.string("size"))),
            row.string("source")?.let { enumValueOf<BrowserCaptureSourceEvidence.Source>(it) }, ext,
            row.string("mime"), row.integer("minBytes"), row.integer("maxBytes"), row.decimal("minDuration"),
            row.decimal("maxDuration"), row.integer("minPeak"), row.integer("maxPeak"),
            row.integer("minFps")?.let(Math::toIntExact), row.integer("maxFps")?.let(Math::toIntExact), row.string("codec"),
        )
        Preset(name, requireNotNull(settings.validated()))
    }.getOrNull()

    private fun JSONObject.string(key: String): String? = if (!has(key)) null else get(key) as String

    private fun JSONObject.integer(key: String): Long? = if (!has(key)) null else when (val n = get(key)) {
        is Int -> n.toLong()
        is Long -> n
        else -> error("Invalid integer")
    }

    private fun JSONObject.decimal(key: String): Double? = if (!has(key)) null else (get(key) as Number).toDouble()
}
