package com.reivex.browser.downloads

import java.net.URL

internal data class HlsVariant(
    val bandwidth: Long,
    val url: String,
    val audioGroup: String?,
    val subtitleGroup: String?,
    val captions: String?,
)

internal data class HlsExternalTrack(
    val type: StreamTrackType,
    val url: String,
    val language: String?,
    val title: String?,
    val defaultTrack: Boolean,
)

internal object HlsAssemblyPlan {
    fun variants(master: String, url: String): List<HlsVariant> {
        val lines = master.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        return lines.zipWithNext().mapNotNull { (tag, next) ->
            if (!tag.startsWith("#EXT-X-STREAM-INF:") || next.startsWith('#')) return@mapNotNull null
            val attributes = DownloadHls.attributes(tag)
            HlsVariant(attributes["BANDWIDTH"]?.toLongOrNull() ?: 0, resolve(url, next),
                attributes["AUDIO"], attributes["SUBTITLES"], attributes["CLOSED-CAPTIONS"])
        }
    }

    fun chooseVariant(master: String, url: String): HlsVariant =
        variants(master, url).maxByOrNull { it.bandwidth }
            ?: error("Nenhuma qualidade HLS disponível")

    /**
     * Variant the user picked in the selector, forced inside its master so
     * the separate audio rendition is muxed in at that quality. Signed
     * variant URLs rotate between capture and download, so after an exact
     * (fragment-insensitive) match a unique scheme/host/path match ignoring
     * the query is accepted. No match is an honest failure: silently
     * downloading another quality, or the variant without its audio, would
     * publish the wrong file as success.
     */
    fun chooseVariant(master: String, url: String, preferredVariantUrl: String?): HlsVariant {
        if (preferredVariantUrl.isNullOrBlank()) return chooseVariant(master, url)
        val all = variants(master, url)
        val wanted = preferredVariantUrl.substringBefore('#')
        all.firstOrNull { it.url.substringBefore('#') == wanted }?.let { return it }
        val pathKey = { value: String ->
            runCatching {
                val parsed = java.net.URI(value)
                listOf(parsed.scheme?.lowercase(), parsed.host?.lowercase(),
                    parsed.port.toString(), parsed.rawPath.orEmpty()).joinToString("|")
            }.getOrNull()
        }
        val wantedPath = pathKey(wanted)
        val byPath = all.filter { wantedPath != null && pathKey(it.url) == wantedPath }
        return byPath.singleOrNull()
            ?: error("A qualidade HLS escolhida não está mais neste link. " +
                "Capture o vídeo novamente para baixar com o áudio.")
    }

    fun externalTracks(master: String, url: String, variant: HlsVariant): List<HlsExternalTrack> {
        val media = master.lineSequence().map(String::trim).filter { it.startsWith("#EXT-X-MEDIA:") }
            .map(DownloadHls::attributes).toList()
        // In-band captions are part of the copied video packets. They do not
        // describe an additional independently downloadable subtitle rendition.
        return buildList {
            for ((group, type) in listOf(variant.audioGroup to StreamTrackType.AUDIO,
                    variant.subtitleGroup to StreamTrackType.SUBTITLE)) {
                if (group == null) continue
                val renditions = media.filter {
                    it["GROUP-ID"] == group && it["TYPE"]?.equals(
                        if (type == StreamTrackType.AUDIO) "AUDIO" else "SUBTITLES", true) == true
                }
                require(renditions.isNotEmpty()) { "Grupo HLS de faixas ausente" }
                require(renditions.count { it["URI"].isNullOrBlank() } <=
                    (if (type == StreamTrackType.AUDIO) 1 else 0)) {
                    "A playlist HLS não identifica de forma inequívoca as faixas embutidas"
                }
                for (rendition in renditions) {
                    val relative = rendition["URI"]?.takeIf(String::isNotBlank) ?: continue
                    add(HlsExternalTrack(type, resolve(url, relative), rendition["LANGUAGE"],
                        rendition["NAME"], rendition["DEFAULT"]?.equals("YES", true) == true))
                }
            }
            require(size <= 16) { "Quantidade de faixas HLS acima do limite de montagem" }
        }
    }

    fun hasInBandAudio(master: String, variant: HlsVariant): Boolean =
        variant.audioGroup != null && master.lineSequence().map(String::trim)
            .filter { it.startsWith("#EXT-X-MEDIA:") }.map(DownloadHls::attributes).any {
                it["TYPE"]?.equals("AUDIO", true) == true && it["GROUP-ID"] == variant.audioGroup && it["URI"].isNullOrBlank()
            }

    private fun resolve(base: String, relative: String): String =
        URL(URL(base), relative).toString().also { DownloadHttp.validateUrl(it) }
}
