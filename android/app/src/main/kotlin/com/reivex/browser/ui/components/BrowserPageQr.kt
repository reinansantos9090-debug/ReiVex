package com.reivex.browser.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.net.URI
import java.util.Locale
import kotlin.math.floor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object BrowserPageQrPolicy {
    const val MAX_URL_LENGTH = 2048
    // Request one pixel per module so the matrix also fits a 240 dp canvas at mdpi.
    private const val QR_SIZE = 1

    /** Validates the exact supplied URL; callers should display and encode this same value. */
    fun isValidHttpsUrl(value: String): Boolean {
        if (value.isEmpty() || value.length > MAX_URL_LENGTH) return false
        if (value.codePoints().anyMatch { codePoint ->
                codePoint < 0x20 || codePoint in 0x7f..0x9f ||
                    Character.getType(codePoint) == Character.FORMAT.toInt()
            }) return false
        return runCatching {
            val uri = URI(value)
            uri.scheme?.lowercase(Locale.ROOT) == "https" &&
                !uri.host.isNullOrBlank() && uri.rawAuthority != null && uri.userInfo == null &&
                (uri.port == -1 || uri.port in 1..65535)
        }.getOrDefault(false)
    }

    fun canReveal(value: String, privateMode: Boolean): Boolean =
        !privateMode && isValidHttpsUrl(value)

    /** Encodes on-device only. A null result means ZXing could not represent this value. */
    fun encode(value: String): BitMatrix? {
        if (!isValidHttpsUrl(value)) return null
        return runCatching {
            QRCodeWriter().encode(
                value,
                BarcodeFormat.QR_CODE,
                QR_SIZE,
                QR_SIZE,
                mapOf(
                    EncodeHintType.CHARACTER_SET to "UTF-8",
                    EncodeHintType.MARGIN to 4,
                    EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                ),
            )
        }.getOrNull()
    }
}

internal data class BrowserPageQrRequest(val tabId: String, val profileId: String, val epoch: Int, val url: String) {
    fun isCurrent(tabId: String, profileId: String, epoch: Int, loadedUrl: String?, eligible: Boolean): Boolean =
        eligible && this.tabId == tabId && this.profileId == profileId && this.epoch == epoch && url == loadedUrl
}

private sealed interface BrowserPageQrState {
    data object Hidden : BrowserPageQrState
    data object Loading : BrowserPageQrState
    data class Ready(val matrix: BitMatrix) : BrowserPageQrState
    data object Failed : BrowserPageQrState
}

/** Shows the exact HTTPS address first; QR generation starts only after an explicit tap. */
@Composable
internal fun BrowserPageQrDialog(
    url: String,
    privateMode: Boolean,
    onDismiss: () -> Unit,
) {
    var revealRequested by remember(url) { mutableStateOf(false) }
    val canReveal = BrowserPageQrPolicy.canReveal(url, privateMode)
    val qrState by produceState<BrowserPageQrState>(
        initialValue = BrowserPageQrState.Hidden,
        url,
        revealRequested,
        privateMode,
    ) {
        if (!revealRequested || !canReveal) {
            value = BrowserPageQrState.Hidden
        } else {
            value = BrowserPageQrState.Loading
            val matrix = withContext(Dispatchers.Default) { BrowserPageQrPolicy.encode(url) }
            value = matrix?.let(BrowserPageQrState::Ready) ?: BrowserPageQrState.Failed
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("QR code da página") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when {
                    privateMode -> Text("O QR code não está disponível na navegação privada.")
                    !BrowserPageQrPolicy.isValidHttpsUrl(url) -> Text(
                        "Só é possível criar um QR code para um endereço HTTPS válido.",
                    )
                    else -> {
                        Text("Endereço HTTPS", style = MaterialTheme.typography.labelMedium)
                        Text("Quem escanear verá o endereço completo. Não mostre um link que dê acesso privado.")
                        Text(
                            text = url,
                            modifier = Modifier.fillMaxWidth(),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        when (val state = qrState) {
                            BrowserPageQrState.Hidden -> Unit
                            BrowserPageQrState.Loading -> CircularProgressIndicator()
                            is BrowserPageQrState.Ready -> PageQrCanvas(state.matrix)
                            BrowserPageQrState.Failed -> Text("Não foi possível gerar o QR code para este endereço.")
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canReveal) {
                    if (revealRequested) {
                        OutlinedButton(onClick = { revealRequested = false }) { Text("Ocultar QR") }
                    } else {
                        Button(onClick = { revealRequested = true }) { Text("Mostrar QR") }
                    }
                }
                TextButton(onClick = onDismiss) { Text("Fechar") }
            }
        },
        shape = RoundedCornerShape(24.dp),
    )
}

@Composable
private fun PageQrCanvas(matrix: BitMatrix) {
    Surface(color = Color.White, shape = RoundedCornerShape(8.dp)) {
        Canvas(
            Modifier
                .padding(12.dp)
                .size(240.dp)
                .semantics { contentDescription = "QR code do endereço HTTPS atual" },
        ) {
            drawMatrix(matrix)
        }
    }
}

private fun DrawScope.drawMatrix(matrix: BitMatrix) {
    drawRect(Color.White)
    val step = floor(minOf(size.width / matrix.width, size.height / matrix.height))
    if (step < 1f) return
    val left = floor((size.width - matrix.width * step) / 2)
    val top = floor((size.height - matrix.height * step) / 2)
    val module = Size(step, step)
    for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
        if (matrix.get(x, y)) {
            drawRect(Color.Black, topLeft = Offset(left + x * step, top + y * step), size = module)
        }
    }
}
