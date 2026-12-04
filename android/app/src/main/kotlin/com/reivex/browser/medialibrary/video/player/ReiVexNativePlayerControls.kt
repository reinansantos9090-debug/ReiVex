package com.reivex.browser.medialibrary.video.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import com.reivex.browser.medialibrary.video.player.PlayerTimeFormatter
import com.reivex.browser.medialibrary.video.player.ReiVexTokens
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription

data class ReiVexNativePlayerUiState(
    val title: String = "Episódio",
    val episodeLabel: String = "Episódio",
    val technicalLine: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val hasRenderedFirstFrame: Boolean = false,
    val ended: Boolean = false,
    val errorVisible: Boolean = false,
    val controlsVisible: Boolean = true,
    val locked: Boolean = false,
    val canNext: Boolean = false,
    val canPrevious: Boolean = false,
    val episodeTransitionInProgress: Boolean = false,
    val aspectLabel: String = "Ajustar",
    val sleepTimerLabel: String = "Desativado",
    val playbackSpeed: Float = 1f,
    val audioTrackLabel: String = "Automático",
    val subtitleTrackLabel: String = "Off",
    val audioTrackSelectionEnabled: Boolean = false,
    val subtitleTrackSelectionEnabled: Boolean = false,
    val autoplayNext: Boolean = true,
    val horizontalSeekEnabled: Boolean = true,
    val volumeGesturesEnabled: Boolean = true,
    val brightnessGesturesEnabled: Boolean = true,
    val doubleTapEnabled: Boolean = true,
    val longPressEnabled: Boolean = true,
    val safeTopPx: Int = 0,
    val safeBottomPx: Int = 0,
)

/**
 * Full-size convenience composable. PR #36 / build #212 mounts the
 * top/center/bottom variants separately so GestureLayer keeps the video touch
 * surface whenever the controls are hidden.
 */
@Composable
fun ReiVexNativePlayerControls(
    state: ReiVexNativePlayerUiState,
    seekSeconds: Long = 10L,
    onBack: () -> Unit,
    onPlayPause: () -> Unit,
    onSeekRelative: (Long) -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleLock: () -> Unit,
    onResize: () -> Unit,
    onSource: () -> Unit,
    onNext: () -> Unit,
) {
    if (!state.controlsVisible || state.errorVisible) return

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val heights = videoPlayerOverlayHeights(landscape)
    Box(modifier = Modifier.fillMaxSize()) {
        if (!state.locked) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(heights.top),
            ) {
                ReiVexNativePlayerTopControls(
                    state = state,
                    onBack = onBack,
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .height(heights.center),
            ) {
                ReiVexNativePlayerCenterControls(
                    state = state,
                    seekSeconds = seekSeconds.coerceAtLeast(1L),
                    onPlayPause = onPlayPause,
                    onSeekRelative = onSeekRelative,
                )
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(heights.bottom),
        ) {
            ReiVexNativePlayerBottomControls(
                state = state,
                onSeekTo = onSeekTo,
                onToggleLock = onToggleLock,
                onResize = onResize,
                onSource = onSource,
                onNext = onNext,
            )
        }
    }
}

@Composable
fun ReiVexNativePlayerTopControls(
    state: ReiVexNativePlayerUiState,
    onBack: () -> Unit,
) {
    val safeTop = with(LocalDensity.current) { state.safeTopPx.toDp() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = ReiVexTokens.PlayerDimensions.topHorizontalPadding,
                end = ReiVexTokens.PlayerDimensions.topHorizontalPadding,
                top = safeTop + ReiVexTokens.Spacing.xs,
                bottom = ReiVexTokens.PlayerDimensions.topBottomPadding,
            ),
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .size(48.dp)
                .align(Alignment.TopStart)
                .semantics {
                    contentDescription = "Voltar"
                    role = Role.Button
                },
        ) {
            Icon(
                imageVector = Icons.Filled.ArrowBack,
                contentDescription = null,
                tint = ReiVexTokens.Colors.playerControl,
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(ReiVexTokens.PlayerDimensions.topTitleWidthFraction)
                .padding(top = ReiVexTokens.Spacing.xs / 2),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = state.episodeLabel.ifBlank { "Episódio" },
                style = ReiVexTokens.TypographyTokens.playerTopLabel,
                color = ReiVexTokens.Colors.playerControl,
                maxLines = 1,
            )
            if (state.technicalLine.isNotBlank()) {
                Text(
                    text = state.technicalLine,
                    style = ReiVexTokens.TypographyTokens.playerTechnical,
                    color = ReiVexTokens.Colors.playerControl.copy(alpha = 0.78f),
                    maxLines = 1,
                )
            }
            Text(
                text = state.title.ifBlank { "Episódio" },
                style = ReiVexTokens.TypographyTokens.metadata,
                color = ReiVexTokens.Colors.playerControl.copy(alpha = 0.98f),
                maxLines = 2,
            )
        }
    }
}

@Composable
fun ReiVexNativePlayerCenterControls(
    state: ReiVexNativePlayerUiState,
    seekSeconds: Long = 10L,
    onPlayPause: () -> Unit,
    onSeekRelative: (Long) -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = ReiVexTokens.PlayerDimensions.centerControlsMaxWidth)
                .fillMaxWidth()
                .padding(horizontal = ReiVexTokens.PlayerDimensions.centerHorizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                PlayerSeekIconButton(
                    icon = Icons.Filled.Replay,
                    seconds = seekSeconds,
                    description = "Voltar $seekSeconds segundos",
                    forward = false,
                    enabled = !state.episodeTransitionInProgress,
                    onClick = { onSeekRelative(-seekSeconds * 1_000L) },
                )
            }

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier.size(ReiVexTokens.PlayerDimensions.centerButtonContainerSize),
                    contentAlignment = Alignment.Center,
                ) {
                    IconButton(
                        onClick = onPlayPause,
                        enabled = !state.episodeTransitionInProgress,
                        modifier = Modifier
                            .size(ReiVexTokens.PlayerDimensions.centerButtonSize)
                            .semantics {
                                contentDescription = when {
                                    state.episodeTransitionInProgress -> "Aguarde a troca de episódio"
                                    state.ended -> "Reproduzir novamente"
                                    state.isPlaying -> "Pausar"
                                    else -> "Reproduzir"
                                }
                                role = Role.Button
                            },
                    ) {
                        when {
                            state.isBuffering && state.hasRenderedFirstFrame -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(ReiVexTokens.PlayerDimensions.bufferingIndicatorSize),
                                    color = ReiVexTokens.Colors.primary,
                                    strokeWidth = ReiVexTokens.PlayerDimensions.bufferingStroke,
                                )
                            }
                            state.ended -> {
                                Icon(
                                    imageVector = Icons.Filled.Replay,
                                    contentDescription = null,
                                    tint = if (state.episodeTransitionInProgress) {
                                        ReiVexTokens.Colors.playerControl.copy(alpha = 0.36f)
                                    } else {
                                        ReiVexTokens.Colors.playerControl
                                    },
                                    modifier = Modifier.size(ReiVexTokens.PlayerDimensions.playIconSize),
                                )
                            }
                            state.isPlaying -> {
                                Icon(
                                    imageVector = Icons.Filled.Pause,
                                    contentDescription = null,
                                    tint = if (state.episodeTransitionInProgress) {
                                        ReiVexTokens.Colors.playerControl.copy(alpha = 0.36f)
                                    } else {
                                        ReiVexTokens.Colors.playerControl
                                    },
                                    modifier = Modifier.size(ReiVexTokens.PlayerDimensions.playIconSize),
                                )
                            }
                            else -> {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    tint = if (state.episodeTransitionInProgress) {
                                        ReiVexTokens.Colors.playerControl.copy(alpha = 0.36f)
                                    } else {
                                        ReiVexTokens.Colors.playerControl
                                    },
                                    modifier = Modifier.size(ReiVexTokens.PlayerDimensions.playIconSize),
                                )
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterEnd,
            ) {
                PlayerSeekIconButton(
                    icon = Icons.Filled.Replay,
                    seconds = seekSeconds,
                    description = "Avançar $seekSeconds segundos",
                    forward = true,
                    enabled = !state.episodeTransitionInProgress,
                    onClick = { onSeekRelative(seekSeconds * 1_000L) },
                )
            }
        }
    }
}

@Composable
private fun PlayerSeekIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    seconds: Long,
    description: String,
    forward: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(ReiVexTokens.PlayerDimensions.seekButtonSize)
            .semantics {
                contentDescription = description
                stateDescription = if (enabled) "Habilitado" else "Desabilitado"
                role = Role.Button
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) ReiVexTokens.Colors.playerControl else ReiVexTokens.Colors.playerControl.copy(alpha = 0.36f),
                modifier = Modifier
                    .size(ReiVexTokens.PlayerDimensions.seekIconSize)
                    .graphicsLayer {
                        scaleX = if (forward) -1f else 1f
                    },
            )
            Text(
                text = seconds.toString(),
                style = ReiVexTokens.TypographyTokens.chip.copy(fontSize = 12.sp, lineHeight = 14.sp),
                color = if (enabled) ReiVexTokens.Colors.playerControl else ReiVexTokens.Colors.playerControl.copy(alpha = 0.36f),
                modifier = Modifier.align(Alignment.Center),
            )
        }
    }
}

@Composable
fun ReiVexNativePlayerBottomControls(
    state: ReiVexNativePlayerUiState,
    onSeekTo: (Long) -> Unit,
    onToggleLock: () -> Unit,
    onResize: () -> Unit,
    onSource: () -> Unit,
    onNext: () -> Unit,
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val safeBottom = with(LocalDensity.current) { state.safeBottomPx.toDp() }
    val timelineHeight = if (landscape) 36.dp else ReiVexTokens.PlayerDimensions.timelineHeight
    val topPadding = if (landscape) 8.dp else ReiVexTokens.PlayerDimensions.bottomTopPadding
    val timelineSpacerHeight = if (landscape) 0.dp else ReiVexTokens.Spacing.xs / 2
    if (state.locked) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            IconButton(
                onClick = onToggleLock,
                modifier = Modifier
                    .padding(
                        bottom = safeBottom + ReiVexTokens.PlayerDimensions.lockAffordanceBottomPadding,
                    )
                    .size(ReiVexTokens.PlayerDimensions.lockAffordanceSize)
                    .background(
                        ReiVexTokens.Colors.playerScrim.copy(alpha = 0.48f),
                        shape = androidx.compose.foundation.shape.CircleShape,
                    )
                    .semantics {
                        contentDescription = "Desbloquear controles"
                        role = Role.Button
                    },
            ) {
                Icon(
                    imageVector = Icons.Filled.LockOpen,
                    contentDescription = null,
                    tint = ReiVexTokens.Colors.playerControl,
                )
            }
        }
        return
    }

    val duration = state.durationMs.takeIf { it > 0L } ?: 0L
    var sliderFraction by remember(duration) {
        mutableFloatStateOf(
            if (duration > 0L) {
                (state.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            },
        )
    }
    var userDragging by remember { mutableStateOf(false) }

    LaunchedEffect(state.positionMs, state.durationMs, userDragging) {
        if (!userDragging) {
            sliderFraction = if (duration > 0L) {
                (state.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
        }
    }

    val displayPosition = if (duration > 0L) {
        (sliderFraction * duration.toFloat()).toLong().coerceIn(0L, duration)
    } else {
        state.positionMs.coerceAtLeast(0L)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .padding(
                start = ReiVexTokens.PlayerDimensions.bottomHorizontalPadding,
                end = ReiVexTokens.PlayerDimensions.bottomHorizontalPadding,
                top = topPadding,
                bottom = safeBottom + ReiVexTokens.PlayerDimensions.bottomExtraPadding,
            ),
        verticalArrangement = Arrangement.Bottom,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = PlayerTimeFormatter.format(displayPosition),
                style = ReiVexTokens.TypographyTokens.playerTime,
                color = ReiVexTokens.Colors.playerControl,
                modifier = Modifier.widthIn(min = ReiVexTokens.PlayerDimensions.timelineTimeWidth),
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = timelineHeight),
                contentAlignment = Alignment.CenterStart,
            ) {
                val bufferedFraction = if (duration > 0L) {
                    (state.bufferedPositionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .height(2.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(ReiVexTokens.Colors.playerControl.copy(alpha = 0.66f)),
                    )
                    if (bufferedFraction > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(bufferedFraction)
                                .fillMaxHeight()
                                .background(ReiVexTokens.Colors.playerControl.copy(alpha = 0.22f)),
                        )
                    }
                    if (sliderFraction > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(sliderFraction)
                                .fillMaxHeight()
                                .background(ReiVexTokens.Colors.primary),
                        )
                    }
                }
                Slider(
                    value = sliderFraction,
                    onValueChange = {
                        userDragging = true
                        sliderFraction = it.coerceIn(0f, 1f)
                    },
                    onValueChangeFinished = {
                        if (duration > 0L && !state.episodeTransitionInProgress) {
                            onSeekTo(
                                (sliderFraction * duration.toFloat())
                                    .toLong()
                                    .coerceIn(0L, duration),
                            )
                        }
                        userDragging = false
                    },
                    enabled = duration > 0L && !state.episodeTransitionInProgress,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            contentDescription = "Barra de progresso do vídeo"
                            stateDescription = if (duration > 0L) {
                                PlayerTimeFormatter.format(displayPosition) +
                                    " de " + PlayerTimeFormatter.format(duration)
                            } else {
                                "Duração indisponível"
                            }
                        },
                    colors = SliderDefaults.colors(
                        thumbColor = ReiVexTokens.Colors.primary,
                        activeTrackColor = Color.Transparent,
                        inactiveTrackColor = Color.Transparent,
                    ),
                    steps = 0,
                )
            }
            Text(
                text = if (duration > 0L) PlayerTimeFormatter.format(duration) else "--:--",
                style = ReiVexTokens.TypographyTokens.playerTime,
                color = ReiVexTokens.Colors.playerControl,
                modifier = Modifier.widthIn(min = ReiVexTokens.PlayerDimensions.timelineTimeWidth),
            )
        }

        Spacer(modifier = Modifier.height(timelineSpacerHeight))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ReiVexTokens.Spacing.none),
            horizontalArrangement = Arrangement.spacedBy(ReiVexTokens.Spacing.none),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerBottomAction(
                icon = Icons.Filled.Lock,
                label = "Bloquear toques",
                showLabel = !landscape,
                contentDescription = "Bloquear toques",
                onClick = onToggleLock,
                enabled = !state.episodeTransitionInProgress,
            )
            PlayerBottomAction(
                icon = Icons.Filled.PlaylistPlay,
                label = "Episódios",
                showLabel = !landscape,
                contentDescription = "Abrir lista de episódios",
                onClick = onResize,
                enabled = !state.episodeTransitionInProgress,
                active = false,
            )
            PlayerBottomAction(
                icon = Icons.Filled.SkipNext,
                label = "Próximo episódio",
                showLabel = !landscape,
                contentDescription = "Próximo episódio",
                onClick = onNext,
                enabled = state.canNext && !state.episodeTransitionInProgress,
            )
            PlayerBottomAction(
                icon = Icons.Filled.MoreVert,
                label = "Opções",
                showLabel = !landscape,
                contentDescription = buildString {
                    append("Mais opções do player")
                    val speed = state.playbackSpeed.takeIf { it.isFinite() && it > 0f }
                    speed?.let {
                        append(". Velocidade ")
                        append(String.format(java.util.Locale.ROOT, "%.2gx", it))
                    }
                    if (state.aspectLabel.isNotBlank()) {
                        append(". Proporção ")
                        append(state.aspectLabel)
                    }
                },
                onClick = onSource,
                enabled = !state.episodeTransitionInProgress,
            )
        }
    }
}

@Composable
private fun RowScope.PlayerBottomAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    showLabel: Boolean = true,
    active: Boolean = false,
) {
    Column(
        modifier = Modifier.weight(1f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier
                .size(ReiVexTokens.PlayerDimensions.actionButtonSize)
                .semantics {
                    this.contentDescription = contentDescription
                    stateDescription = if (enabled) "Habilitado" else "Desabilitado"
                    role = Role.Button
                },
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = when {
                    !enabled -> ReiVexTokens.Colors.playerControl.copy(alpha = 0.36f)
                    active -> ReiVexTokens.Colors.primary
                    else -> ReiVexTokens.Colors.playerControl
                },
                modifier = Modifier.size(ReiVexTokens.PlayerDimensions.actionIconSize),
            )
        }
        if (showLabel) {
            Text(
                text = label,
                style = ReiVexTokens.TypographyTokens.playerActionLabel,
                color = ReiVexTokens.Colors.playerControl.copy(alpha = if (enabled) 0.92f else 0.42f),
                maxLines = 1,
            )
        }
    }
}
