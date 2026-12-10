package com.reivex.browser.overlay

import java.math.BigInteger

internal enum class DownloadOverlayPlacement(val label: String) {
    TOP_LEFT("Topo à esquerda"), TOP_CENTER("Topo central"), TOP_RIGHT("Topo à direita"),
    BOTTOM_LEFT("Base à esquerda"), BOTTOM_CENTER("Base central"), BOTTOM_RIGHT("Base à direita"),
}

internal data class DownloadOverlayColor(val id: String, val label: String, val rgb: Long)

internal enum class DownloadOverlayMode(val label: String) {
    TOTAL("Progresso agregado"), ONE("Um download por vez"),
}

internal enum class DownloadOverlayField(val label: String) {
    ACTIVE("Quantidade de downloads ativos"), PERCENT("Percentual"), STATUS("Estado"),
    BYTES("Tamanho recebido e total"), SPEED("Velocidade medida"), WAITING("Quantidade em espera"),
}

internal data class DownloadOverlayTransfer(
    val id: String, val state: String, val bytes: Long?, val total: Long?, val speed: Long?,
    val adaptive: Boolean = false,
)

internal data class DownloadOverlayReading(
    val active: Int, val waiting: Int, val selectedId: String?, val percent: Int?,
    val bytes: Long?, val total: Long?, val speed: Long?, val finishing: Boolean,
)

internal data class DownloadOverlayGeometry(val width: Int, val height: Int, val x: Int, val y: Int)

internal data class DownloadOverlayConfig(
    val enabled: Boolean = false,
    val placement: DownloadOverlayPlacement = DownloadOverlayPlacement.TOP_CENTER,
    val widthPercent: Int = 70,
    val heightDp: Int = 36,
    val opacityPercent: Int = 65,
    val foreground: String = "blue",
    val background: String = "slate",
    val textColor: String = "white",
    val textSizeSp: Int = 12,
    val rowHeightDp: Int = 20,
    val horizontalOffsetDp: Int = 0,
    val verticalOffsetDp: Int = 8,
    val mode: DownloadOverlayMode = DownloadOverlayMode.TOTAL,
    val fields: Set<DownloadOverlayField> = setOf(DownloadOverlayField.ACTIVE, DownloadOverlayField.PERCENT, DownloadOverlayField.STATUS),
    val showBar: Boolean = true,
)

internal object DownloadOverlayPolicy {
    val widths = 30..90
    val heights = 32..56
    val opacities = 20..75
    val textSizes = 10..20
    val rowHeights = 16..40
    val horizontalOffsets = -240..240
    val verticalOffsets = 0..240
    val progressColors = listOf(
        DownloadOverlayColor("blue", "Azul", 0xFFAFC6FF),
        DownloadOverlayColor("mint", "Verde", 0xFF9DD8BD),
        DownloadOverlayColor("gold", "Dourado", 0xFFF9D59B),
        DownloadOverlayColor("rose", "Rosa", 0xFFFFB2CA),
        DownloadOverlayColor("white", "Branco", 0xFFF1F1F6),
    )
    val backgroundColors = listOf(
        DownloadOverlayColor("slate", "Cinza azulado", 0xFF242833),
        DownloadOverlayColor("graphite", "Grafite", 0xFF252428),
        DownloadOverlayColor("violet", "Violeta escuro", 0xFF362746),
        DownloadOverlayColor("teal", "Verde escuro", 0xFF19362F),
    )

    fun sanitize(value: DownloadOverlayConfig) = value.copy(
        widthPercent = value.widthPercent.coerceIn(widths),
        heightDp = value.heightDp.coerceIn(heights),
        opacityPercent = value.opacityPercent.coerceIn(opacities),
        foreground = progressColors.firstOrNull { it.id == value.foreground }?.id ?: progressColors.first().id,
        background = backgroundColors.firstOrNull { it.id == value.background }?.id ?: backgroundColors.first().id,
        textColor = progressColors.firstOrNull { it.id == value.textColor }?.id ?: "white",
        textSizeSp = value.textSizeSp.coerceIn(textSizes),
        rowHeightDp = value.rowHeightDp.coerceIn(rowHeights),
        horizontalOffsetDp = value.horizontalOffsetDp.coerceIn(horizontalOffsets),
        verticalOffsetDp = value.verticalOffsetDp.coerceIn(verticalOffsets),
    )

    fun show(enabled: Boolean, permitted: Boolean, outsideApp: Boolean, snapshot: DownloadOverlayReading) =
        enabled && permitted && outsideApp && snapshot.active > 0

    fun widthPixels(availablePx: Int, percent: Int, minimumPx: Int): Int {
        val available = availablePx.coerceAtLeast(1)
        val scaled = available.toLong() * percent.coerceIn(widths) / 100
        return scaled.toInt().coerceIn(minimumPx.coerceIn(1, available), available)
    }

    fun centered(placement: DownloadOverlayPlacement) =
        placement == DownloadOverlayPlacement.TOP_CENTER || placement == DownloadOverlayPlacement.BOTTOM_CENTER

    /** Offsets are measured from the chosen anchor, not screen-left for a right anchor. */
    fun geometry(
        availableWidth: Int, availableHeight: Int, preferredWidth: Int, preferredHeight: Int,
        placement: DownloadOverlayPlacement, horizontalOffsetPx: Int, verticalOffsetPx: Int,
    ): DownloadOverlayGeometry {
        val maxWidth = availableWidth.coerceAtLeast(1)
        val maxHeight = availableHeight.coerceAtLeast(1)
        val width = preferredWidth.coerceIn(1, maxWidth)
        val height = preferredHeight.coerceIn(1, maxHeight)
        val availableX = maxWidth - width
        val x = if (centered(placement)) {
            horizontalOffsetPx.coerceIn(-availableX / 2, availableX / 2)
        } else horizontalOffsetPx.coerceIn(0, availableX)
        return DownloadOverlayGeometry(width, height, x, verticalOffsetPx.coerceIn(0, maxHeight - height))
    }

    /** No source strings enter this projection; a selected ID only stabilizes the current row. */
    fun reading(
        rows: Sequence<DownloadOverlayTransfer>, mode: DownloadOverlayMode, selectedId: String?,
    ): DownloadOverlayReading {
        var waiting = 0
        val active = rows.filter {
            if (it.state == "QUEUED" || it.state == "WAITING") waiting++
            it.state == "DOWNLOADING" || it.state == "VERIFYING" || it.state == "SAVING"
        }.toList()
        val selected = if (mode == DownloadOverlayMode.ONE)
            active.firstOrNull { it.id == selectedId } ?: active.firstOrNull() else null
        val measured = selected?.let(::listOf) ?: active
        val finishing = measured.any { it.state != "DOWNLOADING" }
        val knownBytes = measured.isNotEmpty() && measured.all { !it.adaptive && it.bytes != null && it.bytes >= 0 }
        val knownTotals = knownBytes && measured.all { it.total != null && it.total > 0 && it.bytes!! <= it.total }
        val bytes = if (knownBytes) measured.fold(BigInteger.ZERO) { sum, row -> sum + BigInteger.valueOf(row.bytes!!) } else null
        val total = if (knownTotals) measured.fold(BigInteger.ZERO) { sum, row -> sum + BigInteger.valueOf(row.total!!) } else null
        val percent = if (!finishing && total != null) ((bytes!! * BigInteger.valueOf(100)) / total).toInt() else null
        val speed = if (!finishing && measured.isNotEmpty() && measured.all { it.speed != null && it.speed > 0 })
            measured.fold(BigInteger.ZERO) { sum, row -> sum + BigInteger.valueOf(row.speed!!) }.withinLong() else null
        return DownloadOverlayReading(active.size, waiting, selected?.id, percent, bytes?.withinLong(), total?.withinLong(), speed, finishing)
    }

    /** Status, eligibility and current item changes are immediate; numeric samples stay bounded. */
    fun shouldPublish(previous: DownloadOverlayReading?, next: DownloadOverlayReading, elapsed: Long): Boolean =
        previous != next && (previous == null || previous.active != next.active || previous.waiting != next.waiting ||
            previous.selectedId != next.selectedId || previous.finishing != next.finishing ||
            (previous.percent == null) != (next.percent == null) || elapsed >= 4_000L)

    private fun BigInteger.withinLong(): Long? = takeIf { bitLength() <= 63 }?.toLong()

    /** The app uses less than the documented default touch-pass-through maximum of 0.8. */
    fun opacity(percent: Int, platformMaximum: Float) =
        (percent.coerceIn(opacities) / 100f).coerceAtMost(
            platformMaximum.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f,
        )
}
