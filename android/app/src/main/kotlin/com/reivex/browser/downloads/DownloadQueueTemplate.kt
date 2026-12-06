package com.reivex.browser.downloads

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject
import java.io.InputStream

/** An anonymous preset: deliberately not a serialization of a queue or any of its members. */
internal data class DownloadQueueTemplate(
    val parallelLimit: Int,
    val highPriority: Boolean,
    val rateKiB: Int,
    val window: DownloadQueueWindow?,
) {
    init {
        require(parallelLimit in 0..MAX_QUEUE_SIMULTANEOUS && rateKiB in downloadableItemRates) {
            "Limites incompatíveis com o ReiVex."
        }
    }
}

internal object DownloadQueueTemplateCodec {
    private const val FORMAT = "reivex-queue-template"
    private const val MAX_BYTES = 4096

    fun encode(template: DownloadQueueTemplate): ByteArray = JSONObject()
        .put("format", FORMAT).put("version", 1)
        .put("parallelLimit", template.parallelLimit).put("highPriority", template.highPriority)
        .put("rateKiB", template.rateKiB)
        .apply {
            template.window?.let { put("window", JSONObject().put("days", it.weekdays)
                .put("start", it.start).put("end", it.end)) }
        }.toString().toByteArray(Charsets.UTF_8)

    fun decode(input: InputStream): DownloadQueueTemplate =
        JsonReader(readDownloadBatchText(input, MAX_BYTES).reader()).use { json ->
            json.isLenient = false
            var format: String? = null
            var version: Int? = null
            var parallel: Int? = null
            var high: Boolean? = null
            var rate: Int? = null
            var window: DownloadQueueWindow? = null
            json.readFields { field ->
                when (field) {
                    "format" -> { require(json.peek() == JsonToken.STRING); format = json.nextString() }
                    "version" -> version = json.unsignedInt()
                    "parallelLimit" -> parallel = json.unsignedInt()
                    "highPriority" -> { require(json.peek() == JsonToken.BOOLEAN); high = json.nextBoolean() }
                    "rateKiB" -> rate = json.unsignedInt()
                    "window" -> window = json.readWindow()
                    else -> error("Campo inesperado no modelo de fila.")
                }
            }
            require(json.peek() == JsonToken.END_DOCUMENT && format == FORMAT && version == 1)
            DownloadQueueTemplate(requireNotNull(parallel), requireNotNull(high), requireNotNull(rate), window)
        }

    private fun JsonReader.readFields(readField: (String) -> Unit) {
        beginObject()
        val seen = hashSetOf<String>()
        while (hasNext()) {
            val field = nextName()
            require(seen.add(field)) { "Campo duplicado no modelo de fila." }
            readField(field)
        }
        endObject()
    }

    private fun JsonReader.readWindow(): DownloadQueueWindow {
        var days: Int? = null
        var start: Int? = null
        var end: Int? = null
        readFields { field ->
            when (field) {
                "days" -> days = unsignedInt()
                "start" -> start = unsignedInt()
                "end" -> end = unsignedInt()
                else -> error("Campo inesperado na janela da fila.")
            }
        }
        return DownloadQueueWindow(requireNotNull(days), requireNotNull(start), requireNotNull(end))
    }

    private fun JsonReader.unsignedInt(): Int {
        require(peek() == JsonToken.NUMBER)
        val digits = nextString()
        require(digits.isNotEmpty() && digits.all { it in '0'..'9' })
        return requireNotNull(digits.toIntOrNull())
    }
}
