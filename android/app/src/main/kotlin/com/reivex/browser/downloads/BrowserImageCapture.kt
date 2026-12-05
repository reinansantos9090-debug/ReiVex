package com.reivex.browser.downloads

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.webkit.WebView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI

/**
 * A user-started snapshot of image URLs already represented by visible, loaded IMG elements.
 * It never requests candidate URLs, reads page cookies, or starts a download.
 */
internal object BrowserImageCapture {
    const val MAX_IMAGES = 120
    const val MAX_VARIANTS = 240
    const val MAX_URL_LENGTH = 16_384
    private const val MAX_LABEL_LENGTH = 180

    data class Candidate(
        val url: String,
        val label: String,
        val responsiveVariant: Boolean,
        val mimeType: String?,
        val width: Int?,
        val height: Int?,
        val thumbnail: String? = null,
    )

    data class Result(val page: String, val candidates: List<Candidate>)

    fun capture(web: WebView, expectedPage: String, onResult: (Result?) -> Unit) {
        if (web.url != expectedPage || !isHttpPage(expectedPage)) {
            onResult(null)
            return
        }
        try {
            web.evaluateJavascript(SCRIPT) { encoded ->
                onResult(parseResult(encoded, expectedPage))
            }
        } catch (_: RuntimeException) {
            onResult(null)
        }
    }

    internal fun parseResult(encoded: String?, expectedPage: String): Result? = runCatching {
        val expected = canonicalHttpUrl(expectedPage.substringBefore('#')) ?: return null
        if (encoded == null || encoded.length > 1_024_000) return null
        val returned = JSONTokener(encoded).nextValue() as? String ?: return null
        if (returned.length > 512_000) return null
        val root = JSONObject(returned)
        val page = canonicalHttpUrl(root.optString("page").substringBefore('#')) ?: return null
        if (page != expected || root.optString("page") != expectedPage) return null
        val rows = root.optJSONArray("images") ?: return Result(expectedPage, emptyList())
        if (rows.length() > MAX_VARIANTS) return null
        val out = LinkedHashMap<String, Candidate>()
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val url = canonicalHttpUrl(row.optString("url")) ?: continue
            val variant = row.optBoolean("responsive", false)
            val width = row.optInt("width", 0).takeIf { it in 1..100_000 && !variant }
            val height = row.optInt("height", 0).takeIf { it in 1..100_000 && !variant }
            val mime = cleanImageMime(row.optString("mime").takeIf { it.isNotBlank() })
            val label = row.optString("label").filterNot(Char::isISOControl).take(MAX_LABEL_LENGTH)
            val key = url
            val thumbnail = row.optString("preview").takeIf { !variant && it.length in 12..5000 }
            val candidate = Candidate(url, label, variant, mime, width, height, thumbnail)
            val previous = out[key]
            // Prefer the currently rendered source when the same URL also occurs in srcset.
            if (previous == null || (previous.responsiveVariant && !variant)) out[key] = candidate
            if (out.size >= MAX_IMAGES + MAX_VARIANTS) break
        }
        Result(expectedPage, out.values.toList())
    }.getOrNull()

    internal fun canonicalHttpUrl(raw: String): String? = runCatching {
        if (raw.isBlank() || raw.length > MAX_URL_LENGTH) return null
        val uri = URI(raw)
        val scheme = uri.scheme?.lowercase()
        if (scheme !in setOf("http", "https") || uri.host.isNullOrBlank() ||
            uri.rawUserInfo != null || uri.fragment != null) return null
        uri.toASCIIString()
    }.getOrNull()

    private fun isHttpPage(raw: String): Boolean = canonicalHttpUrl(raw.substringBefore('#')) != null

    internal fun canReview(
        request: BrowserReaderRequest, tabId: String, page: String, epoch: Int,
        activeView: Boolean, isPrivate: Boolean, profileMatches: Boolean,
    ): Boolean = profileMatches && BrowserReaderPolicy.isCurrent(request, tabId, page, epoch, activeView, isPrivate)

    private fun cleanImageMime(raw: String?): String? {
        val value = raw?.substringBefore(';')?.trim()?.lowercase() ?: return null
        return value.takeIf { it.startsWith("image/") && it.length <= 80 }
    }

    /**
     * Query-only script run after an explicit user action. It does not mutate loading attributes,
     * scroll the page, inspect URL naming patterns, or fetch any resource.
     */
    private val SCRIPT = """
(() => {
  try {
    const MAX_IMAGES = 120, MAX_VARIANTS = 240, MAX_URL = 16384, MAX_LABEL = 180;
    const page = location.href;
    if (!/^https?:/.test(location.protocol)) return JSON.stringify({page, images:[]});
    const visible = img => {
      try {
        if (!(img instanceof HTMLImageElement) || img.naturalWidth <= 0 || img.naturalHeight <= 0) return false;
        for (let node = img; node && node.nodeType === 1; node = node.parentElement) {
          const style = getComputedStyle(node);
          if (style.display === 'none' || style.visibility === 'hidden' || Number(style.opacity) === 0) return false;
        }
        const r = img.getBoundingClientRect();
        return r.width > 0 && r.height > 0 && r.right > 0 && r.bottom > 0 &&
          r.left < innerWidth && r.top < innerHeight;
      } catch (_) { return false; }
    };
    const safeUrl = raw => {
      try {
        const u = new URL(raw, page);
        return /^https?:$/.test(u.protocol) && !u.username && !u.password && u.href.length <= MAX_URL ? u.href : '';
      } catch (_) { return ''; }
    };
    const output = [], seen = new Map();
    let previewCount = 0;
    const makePreview = img => {
      if (previewCount >= 30) return '';
      previewCount++;
      try {
        const canvas = document.createElement('canvas');
        const scale = Math.min(1, 72 / Math.max(img.naturalWidth, img.naturalHeight));
        canvas.width = Math.max(1, Math.round(img.naturalWidth * scale));
        canvas.height = Math.max(1, Math.round(img.naturalHeight * scale));
        canvas.getContext('2d').drawImage(img, 0, 0, canvas.width, canvas.height);
        const value = canvas.toDataURL('image/jpeg', 0.48).split(',')[1] || '';
        return value.length <= 5000 ? value : '';
      } catch (_) { return ''; } // Cross-origin canvas is intentionally unreadable.
    };
    const add = (raw, img, responsive, mime) => {
      const url = safeUrl(raw);
      if (!url) return;
      const index = seen.get(url);
      if (index !== undefined && (responsive || !output[index].responsive)) return;
      if (index === undefined && output.length >= MAX_VARIANTS) return;
      const label = String(img.alt || img.getAttribute('aria-label') || '').replace(/[\u0000-\u001f\u007f]/g, '').slice(0, MAX_LABEL);
      const item = {
        url, label, responsive: !!responsive, mime: String(mime || '').slice(0, 80),
        width: responsive ? 0 : img.naturalWidth, height: responsive ? 0 : img.naturalHeight,
        preview: responsive ? '' : makePreview(img)
      };
      if (index === undefined) { seen.set(url, output.length); output.push(item); }
      else output[index] = item;
    };
    const addSrcset = (srcset, img, mime) => {
      // srcset is metadata already present in the DOM; no candidate is requested here.
      String(srcset || '').split(',').slice(0, 16).forEach(part => {
        const token = part.trim().split(/\s+/, 1)[0];
        if (token) add(token, img, true, mime);
      });
    };
    let accepted = 0;
    for (let i = 0; i < Math.min(document.images.length, 2_000); i++) {
      if (accepted >= MAX_IMAGES || output.length >= MAX_VARIANTS) break;
      const img = document.images[i];
      if (!visible(img)) continue;
      accepted++;
      const picture = img.closest('picture');
      const current = img.currentSrc || img.src;
      if (current) add(current, img, false, '');
      addSrcset(img.getAttribute('srcset'), img, '');
      if (picture) {
        for (const source of Array.from(picture.querySelectorAll('source')).slice(0, 12)) {
          addSrcset(source.getAttribute('srcset'), img, source.getAttribute('type') || '');
        }
      }
    }
    return JSON.stringify({page, images:output});
  } catch (_) { return JSON.stringify({page:location.href, images:[]}); }
})()
""".trimIndent()
}

private fun decodeGalleryPreview(data: String?): Bitmap? = runCatching {
    if (data.isNullOrEmpty() || data.length > 5000) return null
    val bytes = android.util.Base64.decode(data, android.util.Base64.NO_WRAP)
    val probe = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, probe)
    if (probe.outWidth !in 1..72 || probe.outHeight !in 1..72 || probe.outMimeType != "image/jpeg") return null
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}.getOrNull()

private fun galleryImageFormat(item: BrowserImageCapture.Candidate): String? =
    item.mimeType?.substringAfter("image/")?.lowercase() ?: runCatching {
        URI(item.url).path.orEmpty().substringAfterLast('.', "").lowercase()
            .takeIf { it in setOf("jpeg", "jpg", "png", "webp", "avif", "gif", "bmp", "svg", "heif") }
    }.getOrNull()

/** Native result list. Confirming returns selections to the caller only. */
@Composable
internal fun BrowserImagesDialog(
    candidates: List<BrowserImageCapture.Candidate>,
    onDismiss: () -> Unit,
    onConfirm: (List<BrowserImageCapture.Candidate>) -> Unit,
) {
    var selected by remember(candidates) { mutableStateOf(emptySet<String>()) }
    var formatOnly by remember(candidates) { mutableStateOf<String?>(null) }
    var largeOnly by remember(candidates) { mutableStateOf(false) }
    var formatMenu by remember(candidates) { mutableStateOf(false) }
    val formats = remember(candidates) { candidates.mapNotNull(::galleryImageFormat).distinct().sorted() }
    val filtered = remember(candidates, formatOnly, largeOnly) {
        candidates.filter { item -> (formatOnly == null || galleryImageFormat(item) == formatOnly) &&
            (!largeOnly || ((item.width ?: 0) >= 1000 && (item.height ?: 0) >= 600)) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Imagens desta página") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Mostrando imagens visíveis já carregadas e variantes responsivas declaradas pela página. " +
                        "Nenhum endereço foi consultado. Tamanho do arquivo desconhecido.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (candidates.isEmpty()) {
                    Text("Nenhuma imagem visível e carregada foi encontrada.")
                } else {
                    Row {
                        androidx.compose.foundation.layout.Box {
                            TextButton(onClick = { formatMenu = true }, enabled = formats.isNotEmpty()) {
                                Text(formatOnly?.uppercase() ?: "Formatos")
                            }
                            androidx.compose.material3.DropdownMenu(formatMenu, { formatMenu = false }) {
                                androidx.compose.material3.DropdownMenuItem(text = { Text("Todos") },
                                    onClick = { formatOnly = null; formatMenu = false })
                                formats.forEach { format ->
                                    androidx.compose.material3.DropdownMenuItem(text = { Text(format.uppercase()) },
                                        onClick = { formatOnly = format; formatMenu = false })
                                }
                            }
                        }
                        TextButton(onClick = { largeOnly = !largeOnly }) {
                            Text(if (largeOnly) "Ver todos os tamanhos" else "Só imagens grandes")
                        }
                    }
                    Text("${selected.size} selecionadas · até 20 por vez", style = MaterialTheme.typography.bodySmall)
                    if (filtered.isEmpty()) Text("Nenhuma imagem com esses filtros.")

                    LazyColumn(
                        modifier = Modifier.heightIn(max = 420.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(filtered, key = { it.url }) { item ->
                            val checked = item.url in selected
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    enabled = checked || selected.size < 20,
                                    onCheckedChange = {
                                        selected = if (it) selected + item.url else selected - item.url
                                    },
                                )
                                val thumbnail = remember(item.thumbnail) { decodeGalleryPreview(item.thumbnail) }
                                thumbnail?.let {
                                    Image(it.asImageBitmap(), "Prévia", modifier = Modifier.size(52.dp))
                                }
                                val displayAddress = item.url.substringBefore('?').substringBefore('#')
                                Column(Modifier.padding(start = 8.dp)) {
                                    Text(
                                        item.label.ifBlank { displayAddress },
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    val details = buildList {
                                        add(if (item.responsiveVariant) "Variante responsiva" else "Imagem carregada")
                                        add(if (item.width != null && item.height != null)
                                            "${item.width} × ${item.height} px" else "Dimensões desconhecidas")
                                        add(item.mimeType ?: "Tipo MIME desconhecido")
                                    }.joinToString(" · ")
                                    Text(
                                        details,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        displayAddress,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
        confirmButton = {
            TextButton(
                enabled = selected.isNotEmpty(),
                onClick = { onConfirm(candidates.filter { it.url in selected }) },
            ) { Text("Revisar downloads") }
        },
    )
}
