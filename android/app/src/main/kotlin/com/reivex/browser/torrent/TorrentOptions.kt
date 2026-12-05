package com.reivex.browser.torrent

import org.json.JSONObject

internal enum class TorrentEncryption(val label: String) {
    OFF("Desativada"), ALLOW("Permitir criptografia"), PREFER("Preferir criptografia"), REQUIRE("Exigir criptografia")
}

internal data class TorrentOptions(
    val maxDownloadKiB: Int = 0,
    val maxUploadKiB: Int = 64,
    val dht: Boolean = true,
    val enabled: Boolean = true,
    val downloading: Boolean = true,
    val sequentialDownload: Boolean = false,
    val defaultTrackers: List<String> = emptyList(),
    val seeding: Boolean = false,
    val simultaneousSeeds: Int = 2,
    val seedUploadKiB: Int = 64,
    val seedRatioPercent: Int = 0,
    val seedMinutes: Int = 0,
    val separateStorage: Boolean = false,
    val catalog: Boolean = true,
    val outputTree: String? = null,
    val autoAdd: Boolean = false,
    val removeImported: Boolean = false,
    val watchTree: String? = null,
    val globalConnections: Int = 80,
    val perTorrentConnections: Int = 80,
    val uploadSlots: Int = 4,
    val lsd: Boolean = false,
    val utp: Boolean = true,
    val upnp: Boolean = false,
    val natPmp: Boolean = false,
    val incoming: Boolean = true,
    val anonymous: Boolean = false,
    val encryption: TorrentEncryption = TorrentEncryption.PREFER,
    val encryptIncoming: Boolean = true,
    val encryptOutgoing: Boolean = true,
    val randomPort: Boolean = true,
    val portStart: Int = 37000,
    val portEnd: Int = 37010,
) {
    val mayDownload get() = enabled && downloading
    val mayWatch get() = mayDownload && autoAdd && watchTree != null
    val listenPort get() = if (randomPort) 0 else portStart
    val portRetries get() = if (randomPort) 0 else portEnd - portStart
    val effectivePerTorrentConnections get() = minOf(perTorrentConnections, globalConnections)
    fun usesSequentialTransfer(isSeed: Boolean): Boolean = !isSeed && sequentialDownload

    fun allowsSeeding(uploaded: Long, seconds: Long, verifiedBytes: Long): Boolean =
        enabled && seeding && verifiedBytes > 0 &&
            (seedMinutes == 0 || seconds < seedMinutes.toLong() * 60) &&
            (seedRatioPercent == 0 || uploaded.toDouble() / verifiedBytes < seedRatioPercent / 100.0)

    fun encode(): String = JSONObject()
        .put("download", maxDownloadKiB).put("upload", maxUploadKiB).put("dht", dht)
        .put("enabled", enabled).put("downloading", downloading).put("sequentialDownload", sequentialDownload)
        .put("trackers", defaultTrackers.joinToString("\n"))
        .put("seeding", seeding).put("seeds", simultaneousSeeds).put("seedUpload", seedUploadKiB)
        .put("ratio", seedRatioPercent).put("minutes", seedMinutes)
        .put("separateStorage", separateStorage).put("catalog", catalog).put("outputTree", outputTree)
        .put("autoAdd", autoAdd).put("removeImported", removeImported).put("watchTree", watchTree)
        .put("globalConnections", globalConnections).put("torrentConnections", perTorrentConnections)
        .put("slots", uploadSlots).put("lsd", lsd).put("utp", utp).put("upnp", upnp).put("natPmp", natPmp)
        .put("incoming", incoming).put("anonymous", anonymous).put("encryption", encryption.name)
        .put("encryptIn", encryptIncoming).put("encryptOut", encryptOutgoing)
        .put("randomPort", randomPort).put("portStart", portStart).put("portEnd", portEnd).toString()

    companion object {
        fun decode(json: String?, legacy: TorrentOptions = TorrentOptions()): TorrentOptions {
            val j = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return legacy
            val start = j.optInt("portStart", 37000).coerceIn(1024, 65535)
            val end = j.optInt("portEnd", 37010).coerceIn(start, minOf(65535, start + 100))
            fun tree(name: String) = j.optString(name).takeIf { it.startsWith("content://") && it.length <= 4096 }
            return TorrentOptions(
                maxDownloadKiB = j.optInt("download", legacy.maxDownloadKiB).coerceIn(0, 65536),
                maxUploadKiB = j.optInt("upload", legacy.maxUploadKiB).coerceIn(16, 4096),
                dht = j.optBoolean("dht", legacy.dht),
                enabled = j.optBoolean("enabled", true), downloading = j.optBoolean("downloading", true),
                sequentialDownload = j.optBoolean("sequentialDownload", false),
                defaultTrackers = defaultTorrentTrackers(j.optString("trackers")) ?: emptyList(),
                seeding = j.optBoolean("seeding"), simultaneousSeeds = j.optInt("seeds", 2).coerceIn(1, 16),
                seedUploadKiB = j.optInt("seedUpload", 64).coerceIn(0, 65536),
                seedRatioPercent = j.optInt("ratio", 0).coerceIn(0, 10000),
                seedMinutes = j.optInt("minutes", 0).coerceIn(0, 10080),
                separateStorage = j.optBoolean("separateStorage"), catalog = j.optBoolean("catalog", true),
                outputTree = tree("outputTree"), autoAdd = j.optBoolean("autoAdd"),
                removeImported = j.optBoolean("removeImported"), watchTree = tree("watchTree"),
                globalConnections = j.optInt("globalConnections", 80).coerceIn(10, 1000),
                perTorrentConnections = j.optInt("torrentConnections", 80).coerceIn(2, 500),
                uploadSlots = j.optInt("slots", 4).coerceIn(1, 50),
                lsd = j.optBoolean("lsd"), utp = j.optBoolean("utp", true), upnp = j.optBoolean("upnp"),
                natPmp = j.optBoolean("natPmp"), incoming = j.optBoolean("incoming", true),
                anonymous = j.optBoolean("anonymous"),
                encryption = TorrentEncryption.entries.firstOrNull { it.name == j.optString("encryption") }
                    ?: TorrentEncryption.PREFER,
                encryptIncoming = j.optBoolean("encryptIn", true), encryptOutgoing = j.optBoolean("encryptOut", true),
                randomPort = j.optBoolean("randomPort", true), portStart = start, portEnd = end,
            )
        }
    }
}

internal fun defaultTorrentTrackers(text: String): List<String>? {
    if (text.length > 8192) return null
    val trackers = text.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
    return trackers.takeIf { it.size <= 20 && it.all(::torrentTrackerAllowed) }
}
