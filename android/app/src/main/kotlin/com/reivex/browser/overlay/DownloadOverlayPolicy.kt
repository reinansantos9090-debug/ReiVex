package com.reivex.browser.overlay

import com.reivex.browser.widgets.DownloadWidgetSnapshot

internal enum class DownloadOverlayPlacement(val label: String) {
    TOP_LEFT("Topo à esquerda"), TOP_CENTER("Topo central"), TOP_RIGHT("Topo à direita"),
    BOTTOM_LEFT("Base à esquerda"), BOTTOM_CENTER("Base central"), BOTTOM_RIGHT("Base à direita"),
}

internal data class DownloadOverlayColor(val id: String, val label: String, val rgb: Long)

internal data class DownloadOverlayConfig(
    val enabled: Boolean = false,
    val placement: DownloadOverlayPlacement = DownloadOverlayPlacement.TOP_CENTER,
    val widthPercent: Int = 70,
    val heightDp: Int = 36,
    val opacityPercent: Int = 65,
    val foreground: String = "blue",
    val background: String = "slate",
)

internal object DownloadOverlayPolicy {
    val widths = 30..90
    val heights = 32..56
    val opacities = 20..75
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
    )

    fun show(enabled: Boolean, permitted: Boolean, outsideApp: Boolean, snapshot: DownloadWidgetSnapshot) =
        enabled && permitted && outsideApp && snapshot.active > 0

    fun widthPixels(availablePx: Int, percent: Int, minimumPx: Int): Int {
        val available = availablePx.coerceAtLeast(1)
        val scaled = available.toLong() * percent.coerceIn(widths) / 100
        return scaled.toInt().coerceIn(minimumPx.coerceIn(1, available), available)
    }

    /** The app uses less than the documented default touch-pass-through maximum of 0.8. */
    fun opacity(percent: Int, platformMaximum: Float) =
        (percent.coerceIn(opacities) / 100f).coerceAtMost(
            platformMaximum.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f,
        )
}
