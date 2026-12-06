package com.reivex.browser.medialibrary.video.player

import android.app.AlertDialog
import android.content.Context
import android.widget.EditText
import android.text.InputType
import android.net.Uri
import com.reivex.browser.medialibrary.video.LocalVideo
import java.util.Locale

internal fun showPlayerSpeedSelection(
    context: Context,
    currentSpeed: Float,
    onSelect: (Float) -> Unit,
) {
    val speeds = floatArrayOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
    val labels = speeds.map { String.format(Locale.US, "%.2fx", it) }.toTypedArray()
    val currentIndex = speeds.indices.minByOrNull { kotlin.math.abs(speeds[it] - currentSpeed) } ?: 2
    AlertDialog.Builder(context)
        .setTitle("Velocidade")
        .setSingleChoiceItems(labels, currentIndex) { dialog, which ->
            onSelect(speeds[which])
            dialog.dismiss()
        }
        .setNegativeButton("Cancelar", null)
        .show()
}

internal fun showPlayerSleepTimerSelection(context: Context, onSelect: (Int?) -> Unit) {
    val choices = arrayOf("15 minutos", "30 minutos", "45 minutos", "60 minutos", "90 minutos", "Personalizado", "Desativar")
    AlertDialog.Builder(context)
        .setTitle("Temporizador")
        .setItems(choices) { _, which ->
            when (which) {
                in 0..4 -> onSelect(listOf(15, 30, 45, 60, 90)[which])
                5 -> showCustomPlayerSleepTimer(context, onSelect)
                else -> onSelect(null)
            }
        }
        .setNegativeButton("Cancelar", null)
        .show()
}

private fun showCustomPlayerSleepTimer(context: Context, onSelect: (Int?) -> Unit) {
    val input = EditText(context).apply {
        inputType = InputType.TYPE_CLASS_NUMBER
        hint = "Minutos (1 a 1440)"
        setSingleLine(true)
    }
    AlertDialog.Builder(context)
        .setTitle("Temporizador personalizado")
        .setView(input)
        .setNegativeButton("Cancelar", null)
        .setPositiveButton("Iniciar") { _, _ ->
            val minutes = input.text?.toString()?.trim()?.toIntOrNull()?.takeIf { it in 1..1440 }
            if (minutes != null) onSelect(minutes)
        }
        .show()
}

internal fun showPlayerHistory(
    context: Context,
    historyItems: List<LocalVideo>,
    onSelect: (Uri) -> Unit,
) {
    val names = historyItems.map { it.displayName }.toTypedArray()
    AlertDialog.Builder(context)
        .setTitle("Histórico")
        .setItems(names) { _, which -> historyItems.getOrNull(which)?.let { onSelect(it.uri) } }
        .setNegativeButton("Fechar", null)
        .show()
}
