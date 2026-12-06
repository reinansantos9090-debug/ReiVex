package com.reivex.browser.medialibrary.video

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Saves a frame of the selected local video, not the window, captions overlay or browser chrome. */
@Composable
internal fun VideoFrameSaveAction(surface: View?, enabled: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var screenshot by remember { mutableStateOf<Bitmap?>(null) }
    var capturing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { target ->
        val image = screenshot
        screenshot = null
        if (target != null && target.scheme == "content" && image != null) {
            scope.launch {
                capturing = true
                try {
                    val saved = withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(target, "wt")?.use {
                            image.compress(Bitmap.CompressFormat.PNG, 100, it)
                        } == true
                    }
                    notice = if (saved) "Cena salva." else "Não foi possível gravar a imagem no destino escolhido."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    notice = "Não foi possível gravar a imagem no destino escolhido."
                } finally {
                    capturing = false
                }
            }
        }
    }
    IconButton(enabled = enabled && !capturing && screenshot == null && (surface is SurfaceView || surface is TextureView),
        onClick = {
            val source = surface ?: return@IconButton
            scope.launch {
                capturing = true
                try {
                    val image = captureLocalVideoFrame(source)
                    if (image == null) notice = "O dispositivo não conseguiu capturar este quadro."
                    else {
                        screenshot = image
                        save.launch("Cena-ReiVex.png")
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    screenshot = null
                    notice = "Não foi possível salvar a cena."
                } finally {
                    capturing = false
                }
            }
        }) { Icon(Icons.Filled.PhotoCamera, contentDescription = "Salvar cena") }
    notice?.let { message ->
        AlertDialog(onDismissRequest = { notice = null }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { notice = null }) { Text("OK") } })
    }
}

private suspend fun captureLocalVideoFrame(view: View): Bitmap? {
    if (!view.isShown || view.width < 2 || view.height < 2) return null
    val scale = minOf(1.0, 1600.0 / maxOf(view.width, view.height),
        kotlin.math.sqrt(1_500_000.0 / (view.width.toLong() * view.height)))
    val width = (view.width * scale).toInt().coerceAtLeast(1)
    val height = (view.height * scale).toInt().coerceAtLeast(1)
    if (view is TextureView) return view.getBitmap(width, height)
    if (view !is SurfaceView || !view.holder.surface.isValid) return null
    return suspendCancellableCoroutine { continuation ->
        val destination = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(view, destination, { code ->
                if (code == PixelCopy.SUCCESS && continuation.isActive) continuation.resume(destination)
                else {
                    destination.recycle()
                    if (continuation.isActive) continuation.resume(null)
                }
            }, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            destination.recycle()
            if (continuation.isActive) continuation.resume(null)
        }
    }
}
