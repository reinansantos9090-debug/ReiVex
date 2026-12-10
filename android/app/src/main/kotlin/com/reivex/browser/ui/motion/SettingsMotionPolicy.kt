package com.reivex.browser.ui.motion

/** Timing and directions for the settings navigation motion, independent of Compose and Android. */
internal data class SettingsPaneMotion(
    val back: Boolean,
    val modern: Boolean,
) {
    val slideMillis = 300
    val fadeOutMillis = 105
    val fadeInDelayMillis = fadeOutMillis
    val fadeInMillis = slideMillis - fadeInDelayMillis
    val scaleOnBack = modern && back
    val scaleMillis = 350
    val backScale = 0.90f

    fun incomingOffset(width: Int): Int = when {
        back -> -(width * 0.10f).toInt()
        modern -> (width * 0.15f).toInt()
        else -> (width * 0.10f).toInt()
    }

    fun outgoingOffset(width: Int): Int = (width * 0.10f).toInt() * if (back) 1 else -1
}

internal fun settingsPaneMotion(back: Boolean, platformApi: Int): SettingsPaneMotion =
    SettingsPaneMotion(back = back, modern = platformApi >= 34)
