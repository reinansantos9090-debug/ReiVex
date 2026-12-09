package com.reivex.browser.overlay

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Room
import androidx.compose.material.icons.rounded.RoundedCorner
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.settings.SettingsActionRow
import com.reivex.browser.settings.SettingsFlatRow
import com.reivex.browser.settings.SettingsHeader
import com.reivex.browser.settings.SettingsRadioRow
import com.reivex.browser.settings.SettingsSectionLabel
import com.reivex.browser.settings.SettingsToggleRow
import com.reivex.browser.ui.components.VexAlertDialog

@Composable
internal fun DownloadProgressOverlaySettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var current by remember { mutableStateOf(DownloadProgressOverlay.read(context)) }
    var allowed by remember { mutableStateOf(DownloadProgressOverlay.permissionGranted(context)) }
    var permissionError by rememberSaveable { mutableStateOf(false) }
    val windowFailure by DownloadProgressOverlay.windowFailure.collectAsStateWithLifecycle()
    fun save(next: DownloadOverlayConfig) {
        val safe = DownloadOverlayPolicy.sanitize(next)
        DownloadProgressOverlay.save(context, safe)
        current = safe
    }

    DisposableEffect(context, owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                allowed = DownloadProgressOverlay.permissionGranted(context)
                DownloadProgressOverlay.refreshPermission(context)
                if (allowed) permissionError = false
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { SettingsHeader("Janela flutuante de progresso", onBack = onBack) },
    ) { padding ->
        Column(
            Modifier.fillMaxWidth().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        ) {
            if (!DownloadProgressOverlay.available) {
                SettingsSectionLabel("Não disponível neste Android", "A janela flutuante exige Android 8.0 ou mais recente.")
                return@Column
            }
            SettingsSectionLabel(
                "Sobre outros aplicativos",
                "Mostra somente o progresso agregado dos downloads, sem nomes nem links. Só aparece fora do ReiVex enquanto houver download ativo. Não recebe toques.",
            )
            SettingsToggleRow(
                "Mostrar janela de progresso",
                if (!allowed) "Permita a sobreposição no Android para ativar." else "Desligue para remover a janela.",
                current.enabled,
                enabled = allowed || current.enabled,
                icon = Icons.Rounded.Layers,
            ) { save(current.copy(enabled = it)) }
            SettingsFlatRow(
                Icons.Rounded.OpenInNew,
                "Permissão de sobreposição",
                if (allowed) "Permitida no Android" else "Não permitida no Android",
            ) {
                val opened = runCatching {
                    try {
                        context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                    } catch (_: ActivityNotFoundException) {
                        context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                    }
                }
                permissionError = opened.isFailure
            }
            if (permissionError) SettingsSectionLabel(
                "Não foi possível abrir a permissão",
                "Procure «Aparecer sobre outros apps» nas configurações do Android e selecione ReiVex.",
            )
            if (windowFailure) SettingsSectionLabel(
                "O Android não abriu a janela",
                "O progresso continua nas notificações. Confira a permissão de sobreposição e desligue e ligue a opção para tentar novamente.",
            )
            SettingsSectionLabel("Aparência", "Prévia local; esta amostra não representa uma transferência.")
            Box(
                Modifier.fillMaxWidth().padding(12.dp),
                contentAlignment = Alignment.Center,
            ) {
                val bg = DownloadOverlayPolicy.backgroundColors.first { it.id == current.background }.rgb
                val fill = DownloadOverlayPolicy.progressColors.first { it.id == current.foreground }.rgb
                Column(
                    Modifier.fillMaxWidth(current.widthPercent / 100f)
                        .graphicsLayer { alpha = current.opacityPercent / 100f }
                        .background(Color(bg.toInt()), MaterialTheme.shapes.medium)
                        .padding(horizontal = 10.dp, vertical = ((current.heightDp - 26) / 2).coerceAtLeast(3).dp),
                ) {
                    Text("Prévia do progresso", color = Color.White, style = MaterialTheme.typography.labelMedium)
                    Box(Modifier.fillMaxWidth().height(4.dp).background(Color.DarkGray, MaterialTheme.shapes.small)) {
                        Box(Modifier.fillMaxWidth(.5f).height(4.dp).background(Color(fill.toInt()), MaterialTheme.shapes.small))
                    }
                }
            }
            OverlayChoice(
                Icons.Rounded.Room, "Posição", current.placement,
                DownloadOverlayPlacement.entries, DownloadOverlayPlacement::label,
            ) { save(current.copy(placement = it)) }
            OverlayChoice(
                Icons.Rounded.AspectRatio, "Largura", current.widthPercent, listOf(30, 45, 55, 70, 80, 90), { "$it%" },
            ) { save(current.copy(widthPercent = it)) }
            OverlayChoice(
                Icons.Rounded.RoundedCorner, "Altura", current.heightDp, listOf(32, 36, 44, 50, 56), { "$it dp" },
            ) { save(current.copy(heightDp = it)) }
            OverlayChoice(
                Icons.Rounded.Layers, "Opacidade", current.opacityPercent, listOf(20, 35, 50, 65, 75), { "$it%" },
            ) { save(current.copy(opacityPercent = it)) }
            OverlayPalette("Cor do progresso", current.foreground, DownloadOverlayPolicy.progressColors) {
                save(current.copy(foreground = it))
            }
            OverlayPalette("Cor do fundo", current.background, DownloadOverlayPolicy.backgroundColors) {
                save(current.copy(background = it))
            }
            SettingsActionRow(
                "Restaurar aparência padrão",
                "Mantém o estado ligado ou desligado.",
                icon = Icons.Rounded.Restore,
            ) { save(DownloadOverlayConfig(enabled = current.enabled)) }
        }
    }
}

@Composable
private fun OverlayPalette(
    title: String, current: String, choices: List<DownloadOverlayColor>, onChoice: (String) -> Unit,
) {
    OverlayChoice(
        Icons.Rounded.Palette, title, current, choices.map { it.id },
        { value -> choices.first { it.id == value }.label },
        onChoice,
    )
}

@Composable
private fun <T> OverlayChoice(
    icon: ImageVector,
    title: String,
    current: T,
    choices: List<T>,
    label: (T) -> String,
    onChoice: (T) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    SettingsFlatRow(icon, title, label(current)) { open = true }
    if (open) {
        VexAlertDialog(
            onDismissRequest = { open = false },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Fechar") } },
            title = { Text(title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    choices.forEach { candidate ->
                        SettingsRadioRow(label(candidate), selected = candidate == current) {
                            onChoice(candidate)
                            open = false
                        }
                    }
                }
            },
        )
    }
}
