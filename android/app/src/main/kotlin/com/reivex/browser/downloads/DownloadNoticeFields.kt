package com.reivex.browser.downloads

import android.content.Context

internal enum class DownloadNoticeField(val label: String, val default: Boolean = true) {
    PERCENT("Porcentagem"),
    RECEIVED("Quantidade baixada"),
    TOTAL("Tamanho total"),
    CURRENT_RATE("Velocidade atual"),
    AVERAGE_RATE("Velocidade média desta tentativa", false),
    ELAPSED("Tempo decorrido desta tentativa", false),
    REMAINING("Tempo restante"),
    PAUSE_RESUME("Botão Pausar / Retomar"),
    CANCEL("Botão Cancelar");

    companion object {
        val defaults = entries.filterTo(mutableSetOf()) { it.default }.toSet()
        fun fromStored(values: Set<String>?): Set<DownloadNoticeField> = when {
            values == null -> defaults
            values.isEmpty() -> emptySet()
            else -> entries.filterTo(mutableSetOf()) { it.name in values }.ifEmpty { defaults }
        }
    }
}

internal class DownloadNoticeDisplay(context: Context) {
    private val store = context.applicationContext.getSharedPreferences("download_outcome_notifications", Context.MODE_PRIVATE)

    var fields: Set<DownloadNoticeField>
        get() = DownloadNoticeField.fromStored(store.readDownloadStringSet(KEY))
        set(value) { store.edit().putStringSet(KEY, value.mapTo(mutableSetOf()) { it.name }).apply() }

    fun set(field: DownloadNoticeField, visible: Boolean) {
        val current = fields
        fields = if (visible) current + field else current - field
    }

    private companion object { const val KEY = "item_display_fields_v1" }
}

/** Only compose facts actually available; hidden fields never become fake zeroes. */
internal fun downloadNoticeDetail(
    visible: Set<DownloadNoticeField>,
    state: String,
    percent: Int?,
    received: String?,
    total: String?,
    currentRate: String?,
    averageRate: String?,
    elapsed: String?,
    remaining: String?,
): String = buildList {
    add(state)
    if (DownloadNoticeField.PERCENT in visible && percent != null) add("$percent%")
    val showReceived = DownloadNoticeField.RECEIVED in visible && received != null
    val showTotal = DownloadNoticeField.TOTAL in visible && total != null
    when {
        showReceived && showTotal -> add("$received / $total")
        showReceived -> add("$received recebidos")
        showTotal -> add("Total: $total")
    }
    if (DownloadNoticeField.CURRENT_RATE in visible && currentRate != null) add(currentRate)
    if (DownloadNoticeField.AVERAGE_RATE in visible && averageRate != null) add("Média: $averageRate")
    if (DownloadNoticeField.ELAPSED in visible && elapsed != null) add("Decorrido: $elapsed")
    if (DownloadNoticeField.REMAINING in visible && remaining != null) add("Restante: $remaining")
}.joinToString(" • ")
