package com.reivex.browser.downloads

/** Produces an aggregate snapshot. The caller never passes transfer rows or network identifiers. */
internal fun renderTransferLocalStatsReport(
    catalog: TransferCatalogTotals?,
    catalogDays: Int,
    http: DownloadBodyByteTotals?,
    httpDays: Int,
): String {
    require(catalogDays in setOf(0, 7, 30))
    require(httpDays in setOf(1, 7, 30))
    val bodyPeriod = if (httpDays == 1) "hoje (UTC)" else "últimos $httpDays dias (UTC)"
    val catalogPeriod = if (catalogDays == 0) "todos os registros" else "últimos $catalogDays dias"
    return buildString {
        appendLine("ReiVex — resumo local de downloads (v1)")
        appendLine()
        appendLine("HTTP — $bodyPeriod")
        val bodyBytes = http?.let { when (httpDays) {
            1 -> it.today
            7 -> it.sevenDays
            else -> it.thirtyDays
        } }
        appendLine(if (bodyBytes == null) "Dados indisponíveis."
            else "Bytes de corpo registrados: ${bodyBytes.coerceAtLeast(0)}")
        appendLine("Inclui leituras repetidas. Não é o tráfego total do aparelho.")
        appendLine()
        appendLine("Catálogo ($catalogPeriod, por data de inclusão)")
        if (catalog == null) appendLine("Dados indisponíveis.")
        else {
            appendLine("Registros: ${catalog.items}")
            appendLine("Concluídos: ${catalog.complete}")
            appendLine("Bytes registrados como baixados: ${catalog.bytes}")
            for (category in DownloadCategory.entries) {
                catalog.byCategory[category]?.let { appendLine("${category.label}: $it bytes") }
            }
        }
        appendLine("O catálogo não mede consumo de rede e não inclui torrents ou registros removidos.")
    }
}
