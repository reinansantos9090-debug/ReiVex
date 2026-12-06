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
        val imageToken: String = url,
        val variantGroup: String? = null,
        val descriptorType: String? = null,
        val descriptorValue: Double? = null,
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
            val descriptorType = row.optString("descriptorType").takeIf { it == "w" || it == "x" }
            val descriptorValue = row.optDouble("descriptorValue", Double.NaN)
                .takeIf { descriptorType != null && it.isFinite() && it > 0.0 && it <= 1_000_000.0 }
            val imageToken = row.optString("imageToken").takeIf { it.isNotBlank() && it.length <= 32 } ?: url
            val variantGroup = row.optString("variantGroup").takeIf {
                descriptorValue != null && it.isNotBlank() && it.length <= 64
            }
            val width = row.optInt("width", 0).takeIf { it in 1..100_000 && !variant }
            val height = row.optInt("height", 0).takeIf { it in 1..100_000 && !variant }
            val mime = cleanImageMime(row.optString("mime").takeIf { it.isNotBlank() })
            val label = row.optString("label").filterNot(Char::isISOControl).take(MAX_LABEL_LENGTH)
            val key = url
            val thumbnail = row.optString("preview").takeIf { !variant && it.length in 12..5000 }
            val candidate = Candidate(
                url, label, variant, mime, width, height, thumbnail,
                imageToken, variantGroup, descriptorType.takeIf { variantGroup != null },
                descriptorValue.takeIf { variantGroup != null },
            )
            val previous = out[key]
            // Preserve the loaded preview, but retain a srcset descriptor for the same URL.
            if (previous == null || (previous.responsiveVariant && !variant)) out[key] = candidate
            else if (!previous.responsiveVariant && variant && variantGroup != null &&
                previous.imageToken == imageToken) {
                out[key] = previous.copy(
                    variantGroup = variantGroup,
                    descriptorType = descriptorType,
                    descriptorValue = descriptorValue,
                )
            }
            if (out.size >= MAX_IMAGES + MAX_VARIANTS) break
        }
        Result(expectedPage, out.values.toList())
    }.getOrNull()

    internal fun bestDeclaredPerImage(candidates: List<Candidate>, limit: Int = 20): List<Candidate> {
        if (limit <= 0) return emptyList()
        return candidates.groupBy { it.imageToken }.values.mapNotNull { image ->
            val groups = image.mapNotNull { it.variantGroup }.distinct()
            val groupRows = if (groups.size == 1) image.filter {
                it.variantGroup == groups.single() &&
                    (it.descriptorType == "w" || it.descriptorType == "x") &&
                    it.descriptorValue?.isFinite() == true && it.descriptorValue > 0.0
            } else emptyList()
            // A responsive set must have one descriptor kind; w and x are different units.
            val kinds = groupRows.mapNotNull { it.descriptorType }.distinct()
            val declared = if (groups.size == 1 && kinds.size == 1) {
                groupRows.maxByOrNull { it.descriptorValue!! }
            } else null
            declared ?: image.firstOrNull { !it.responsiveVariant }
        }.distinctBy { it.url }.take(limit.coerceAtMost(20))
    }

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
    const add = (raw, img, responsive, mime, imageToken, variantGroup, descriptorType, descriptorValue) => {
      const url = safeUrl(raw);
      if (!url || output.length >= MAX_VARIANTS) return;
      const index = seen.get(url);
      if (index !== undefined) {
        const existing = output[index];
        // Keep the loaded preview/dimensions, while retaining declared srcset metadata.
        if (responsive && variantGroup && !existing.responsive && existing.imageToken === imageToken) {
          existing.variantGroup = variantGroup;
          existing.descriptorType = descriptorType;
          existing.descriptorValue = descriptorValue;
        }
        return;
      }
      const label = String(img.alt || img.getAttribute('aria-label') || '').replace(/[\u0000-\u001f\u007f]/g, '').slice(0, MAX_LABEL);
      const item = {
        url, label, responsive: !!responsive, mime: String(mime || '').slice(0, 80),
        width: responsive ? 0 : img.naturalWidth, height: responsive ? 0 : img.naturalHeight,
        preview: responsive ? '' : makePreview(img), imageToken,
        variantGroup: responsive ? variantGroup : '',
        descriptorType: responsive ? descriptorType : '',
        descriptorValue: responsive ? descriptorValue : 0
      };
      seen.set(url, output.length); output.push(item);
    };
    const parseSrcset = srcset => {
      const raw = String(srcset || '').trim();
      if (!raw) return null;
      const rows = raw.split(',');
      if (!rows.length || rows.length > 16) return null;
      const parsed = new Map();
      let kind = '';
      for (const part of rows) {
        const match = part.trim().match(/^(\S+)(?:\s+(\S+))?$/);
        if (!match || !match[2]) return null;
        const d = match[2].match(/^(\d+)w$/) || match[2].match(/^(\d+(?:\.\d+)?)x$/);
        if (!d) return null;
        const next = match[2].endsWith('w') ? 'w' : 'x';
        const value = Number(d[1]), url = safeUrl(match[1]);
        if (!url || !Number.isFinite(value) || value <= 0 || value > 1000000 || (kind && kind !== next)) return null;
        kind = next;
        const previous = parsed.get(url);
        if (previous && previous.value !== value) return null;
        if (!previous) parsed.set(url, {url, kind, value});
      }
      return parsed.size ? {kind, rows:Array.from(parsed.values())} : null;
    };
    const activePictureSource = (picture, current) => {
      if (!picture || !current) return null;
      const matches = [];
      for (const source of Array.from(picture.querySelectorAll('source')).slice(0, 12)) {
        const media = source.getAttribute('media') || '';
        if (media && !matchMedia(media).matches) continue;
        const raw = source.getAttribute('srcset') || '';
        const containsCurrent = raw.split(',').slice(0, 16).some(part =>
          safeUrl(part.trim().split(/\s+/, 1)[0]) === current);
        if (containsCurrent) matches.push({
          set:parseSrcset(raw), source, type:source.getAttribute('type') || ''
        });
      }
      // If a matching <source> is invalid or ambiguous, do not borrow the IMG fallback set.
      if (matches.length === 1 && matches[0].set) return matches[0];
      return matches.length ? {ambiguous:true} : null;
    };
    // Retain ordinary manual review of declared variants, even when a set
    // cannot safely be used for automatic ranking (art direction, descriptors).
    const addManualSources = (raw, img, mime, imageToken) => {
      String(raw || '').split(',').slice(0, 16).forEach(part => {
        const token = part.trim().split(/\s+/, 1)[0];
        if (token) add(token, img, true, mime, imageToken, '', '', 0);
      });
    };
    let accepted = 0;
    for (let i = 0; i < Math.min(document.images.length, 2_000); i++) {
      if (accepted >= MAX_IMAGES || output.length >= MAX_VARIANTS) break;
      const img = document.images[i];
      if (!visible(img)) continue;
      accepted++;
      const picture = img.closest('picture');
      const imageToken = 'img:' + i;
      const current = safeUrl(img.currentSrc || img.src);
      if (current) add(current, img, false, '', imageToken, '', '', 0);
      // Read only the one srcset containing currentSrc. If none matches, retain
      // the already-loaded image and do not infer a quality level.
      const sourceChoice = activePictureSource(picture, current);
      let activeSet = sourceChoice && sourceChoice.set;
      let mime = sourceChoice ? sourceChoice.type || '' : '';
      if (!sourceChoice) {
        const imageSet = parseSrcset(img.getAttribute('srcset'));
        if (imageSet && current && imageSet.rows.some(row => row.url === current)) activeSet = imageSet;
        mime = '';
      }
      if (activeSet) {
        const group = imageToken + ':srcset';
        activeSet.rows.forEach(row =>
          add(row.url, img, true, mime, imageToken, group, row.kind, row.value));
      }
      addManualSources(img.getAttribute('srcset'), img, '', imageToken);
      if (picture) for (const source of Array.from(picture.querySelectorAll('source')).slice(0, 12))
        addManualSources(source.getAttribute('srcset'), img, source.getAttribute('type') || '', imageToken);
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
                    Row {
                        TextButton(onClick = {
                            // Reveal selections made across the entire page, including
                            // variants whose true dimensions are not yet measured.
                            formatOnly = null
                            largeOnly = false
                            selected = BrowserImageCapture.bestDeclaredPerImage(candidates, 20)
                                .map { it.url }.toSet()
                        }) { Text("Maior resolução declarada") }
                    }
                    Text("A qualidade é indicada pelo site e não foi verificada.", style = MaterialTheme.typography.bodySmall)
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
                                        if (item.descriptorValue != null && item.descriptorType != null)
                                            add("Resolução declarada: ${item.descriptorValue}${item.descriptorType}")
                                        else add(if (item.responsiveVariant)
                                            "Qualidade indicada pelo site; não verificada"
                                        else "Imagem carregada; resolução não confirmada")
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
