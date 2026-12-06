package com.reivex.browser.nearby

import java.io.InputStream
import java.util.UUID

internal sealed class NearbyOffer {
    abstract val id: String
    abstract val name: String

    data class File(
        override val id: String,
        override val name: String,
        val bytes: Long,
        val mimeType: String,
        val open: () -> InputStream?,
    ) : NearbyOffer()

    data class Text(
        override val id: String,
        override val name: String,
        val value: String,
    ) : NearbyOffer()
}

internal class NearbyShareCatalog {
    private val lock = Any()
    private val offers = linkedMapOf<String, NearbyOffer>()

    fun addFile(name: String, bytes: Long, mimeType: String, open: () -> InputStream?): NearbyOffer.File? {
        val safeName = NearbySecurityPolicy.sanitizeFileName(name) ?: return null
        if (bytes < 0 || bytes > NearbySecurityPolicy.MAX_FILE_BYTES) return null
        synchronized(lock) {
            if (offers.size >= NearbySecurityPolicy.MAX_ITEMS) return null
            val offer = NearbyOffer.File(
                id = UUID.randomUUID().toString().replace("-", ""), name = safeName,
                bytes = bytes, mimeType = mimeType.take(96).ifBlank { "application/octet-stream" }, open = open,
            )
            offers[offer.id] = offer
            return offer
        }
    }

    fun addText(name: String, value: String): NearbyOffer.Text? {
        val safeName = NearbySecurityPolicy.sanitizeFileName(name) ?: "Texto"
        if (value.isBlank() || value.toByteArray(Charsets.UTF_8).size > NearbySecurityPolicy.MAX_TEXT_BYTES) return null
        synchronized(lock) {
            if (offers.size >= NearbySecurityPolicy.MAX_ITEMS) return null
            val offer = NearbyOffer.Text(
                id = UUID.randomUUID().toString().replace("-", ""), name = safeName, value = value,
            )
            offers[offer.id] = offer
            return offer
        }
    }

    fun all(): List<NearbyOffer> = synchronized(lock) { offers.values.toList() }

    fun find(id: String): NearbyOffer? = synchronized(lock) { offers[id] }

    fun remove(id: String) = synchronized(lock) { offers.remove(id) }
}
