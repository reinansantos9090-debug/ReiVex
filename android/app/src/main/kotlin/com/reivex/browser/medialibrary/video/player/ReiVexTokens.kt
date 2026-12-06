package com.reivex.browser.medialibrary.video.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Player-only visual tokens copied from the historical native player. */
internal object ReiVexTokens {
    object Colors {
        val playerControl = Color(0xFFFFFFFF)
        val playerScrim = Color(0xFF000000)
        val primary = Color(0xFF2579FF)
    }

    object Spacing {
        val none = 0.dp
        val xs = 4.dp
    }

    object PlayerDimensions {
        val topHorizontalPadding = 8.dp
        val topBottomPadding = 20.dp
        val topOverlayPortraitHeight = 132.dp
        val topOverlayLandscapeHeight = 108.dp
        val centerOverlayPortraitHeight = 110.dp
        val centerOverlayLandscapeHeight = 100.dp
        val bottomOverlayPortraitHeight = 172.dp
        val bottomOverlayLandscapeHeight = 136.dp
        val topTitleWidthFraction = 0.84f
        val seekButtonSize = 60.dp
        val seekIconSize = 40.dp
        val centerButtonContainerSize = 76.dp
        val centerButtonSize = 68.dp
        val bufferingIndicatorSize = 32.dp
        val bufferingStroke = 3.dp
        val playIconSize = 48.dp
        val centerHorizontalPadding = 12.dp
        val centerControlsMaxWidth = 560.dp
        val lockAffordanceSize = 48.dp
        val lockAffordanceBottomPadding = 10.dp
        val timelineHeight = 48.dp
        val timelineTimeWidth = 44.dp
        val bottomHorizontalPadding = 8.dp
        val bottomTopPadding = 22.dp
        val bottomExtraPadding = 4.dp
        val actionButtonSize = 48.dp
        val actionIconSize = 22.dp
    }

    object TypographyTokens {
        val metadata = TextStyle(
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Normal,
        )
        val playerTopLabel = TextStyle(
            fontSize = 13.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
        val playerTechnical = TextStyle(
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        val playerTime = TextStyle(
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        val playerActionLabel = TextStyle(
            fontSize = 10.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Medium,
        )
        val chip = TextStyle(
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

internal data class VideoPlayerOverlayHeights(
    val top: Dp,
    val center: Dp,
    val bottom: Dp,
)

internal fun videoPlayerOverlayHeights(landscape: Boolean) =
    if (landscape) {
        VideoPlayerOverlayHeights(
            top = ReiVexTokens.PlayerDimensions.topOverlayLandscapeHeight,
            center = ReiVexTokens.PlayerDimensions.centerOverlayLandscapeHeight,
            bottom = ReiVexTokens.PlayerDimensions.bottomOverlayLandscapeHeight,
        )
    } else {
        VideoPlayerOverlayHeights(
            top = ReiVexTokens.PlayerDimensions.topOverlayPortraitHeight,
            center = ReiVexTokens.PlayerDimensions.centerOverlayPortraitHeight,
            bottom = ReiVexTokens.PlayerDimensions.bottomOverlayPortraitHeight,
        )
    }
