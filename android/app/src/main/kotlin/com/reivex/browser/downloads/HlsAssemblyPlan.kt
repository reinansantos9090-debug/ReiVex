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
    fun chooseVariant(master: String, url: String): HlsVariant {
        val lines = master.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        return lines.zipWithNext().mapNotNull { (tag, next) ->
            if (!tag.startsWith("#EXT-X-STREAM-INF:") || next.startsWith('#')) return@mapNotNull null
            val attributes = DownloadHls.attributes(tag)
            HlsVariant(attributes["BANDWIDTH"]?.toLongOrNull() ?: 0, resolve(url, next),
                attributes["AUDIO"], attributes["SUBTITLES"], attributes["CLOSED-CAPTIONS"])
        }.maxByOrNull { it.bandwidth } ?: error("Nenhuma qualidade HLS disponível")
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
                    it["GROUP-ID"] == group && it["TYPE"] ==
                        (if (type == StreamTrackType.AUDIO) "AUDIO" else "SUBTITLES")
                }
                require(renditions.isNotEmpty()) { "Grupo HLS de faixas ausente" }
                require(renditions.count { it["URI"].isNullOrBlank() } <=
                    (if (type == StreamTrackType.AUDIO) 1 else 0)) {
                    "A playlist HLS não identifica de forma inequívoca as faixas embutidas"
                }
                for (rendition in renditions) {
                    val relative = rendition["URI"]?.takeIf(String::isNotBlank) ?: continue
                    add(HlsExternalTrack(type, resolve(url, relative), rendition["LANGUAGE"],
                        rendition["NAME"], rendition["DEFAULT"] == "YES"))
                }
            }
            require(size <= 16) { "Quantidade de faixas HLS acima do limite de montagem" }
        }
    }

    fun hasInBandAudio(master: String, variant: HlsVariant): Boolean =
        variant.audioGroup != null && master.lineSequence().map(String::trim)
            .filter { it.startsWith("#EXT-X-MEDIA:") }.map(DownloadHls::attributes).any {
                it["TYPE"] == "AUDIO" && it["GROUP-ID"] == variant.audioGroup && it["URI"].isNullOrBlank()
            }

    private fun resolve(base: String, relative: String): String =
        URL(URL(base), relative).toString().also { DownloadHttp.validateUrl(it) }
}
