package com.reivex.browser.downloads

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.webkit.WebView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI
import java.util.Locale

/**
 * A user-started snapshot of visible IMG sources and bounded, declared CSS backgrounds.
 * It never requests candidate URLs, reads page cookies, or starts a download.
 */
internal object BrowserImageCapture {
    const val MAX_IMAGES = 120
    const val MAX_VARIANTS = 240
    const val MAX_URL_LENGTH = 16_384
    private const val MAX_LABEL_LENGTH = 180
    private const val MAX_INTRINSIC_DIMENSION = 100_000
    private const val MAX_CSS_BACKGROUNDS = 24
    private const val MAX_CSS_URL_LENGTH = 4096
    private val cssRasterExtensions = setOf("jpg", "jpeg", "png", "webp", "avif", "gif", "bmp")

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
        val cssBackground: Boolean = false,
        /** Advisory markup evidence only; never a content or file-type classification. */
        val declaredDecorative: Boolean = false,
    )

    enum class Aspect(val label: String) {
        ANY("Qualquer proporção"),
        LANDSCAPE("Horizontal"),
        PORTRAIT("Vertical"),
        SQUARE("Quadrada (1:1)"),
        WIDE("16:9 (exata)"),
        STANDARD("4:3 (exata)"),
        TALL("9:16 (exata)");

        fun accepts(width: Int, height: Int): Boolean = when (this) {
            ANY -> true
            LANDSCAPE -> width > height
            PORTRAIT -> width < height
            SQUARE -> width == height
            WIDE -> width.toLong() * 9 == height.toLong() * 16
            STANDARD -> width.toLong() * 3 == height.toLong() * 4
            TALL -> width.toLong() * 16 == height.toLong() * 9
        }
    }

    data class DimensionFilter(
        val minWidth: Int? = null,
        val maxWidth: Int? = null,
        val minHeight: Int? = null,
        val maxHeight: Int? = null,
        val aspect: Aspect = Aspect.ANY,
    ) {
        val active: Boolean get() = minWidth != null || maxWidth != null ||
            minHeight != null || maxHeight != null || aspect != Aspect.ANY

        fun accepts(candidate: Candidate): Boolean {
            if (!active) return true
            if (candidate.cssBackground || candidate.responsiveVariant) return false
            val width = candidate.width?.takeIf { it in 1..MAX_INTRINSIC_DIMENSION } ?: return false
            val height = candidate.height?.takeIf { it in 1..MAX_INTRINSIC_DIMENSION } ?: return false
            return (minWidth == null || width >= minWidth) && (maxWidth == null || width <= maxWidth) &&
                (minHeight == null || height >= minHeight) && (maxHeight == null || height <= maxHeight) &&
                aspect.accepts(width, height)
        }

        companion object {
            val ALL = DimensionFilter()
            val LARGE = DimensionFilter(minWidth = 1000, minHeight = 600)
        }
    }

    data class DimensionFilterInput(val filter: DimensionFilter?, val error: String?)

    fun parseDimensionFilter(
        minWidth: String, maxWidth: String, minHeight: String, maxHeight: String, aspect: Aspect,
    ): DimensionFilterInput {
        val raw = listOf(minWidth, maxWidth, minHeight, maxHeight).map(String::trim)
        val bounds = raw.map { value ->
            value.takeIf { it.isNotEmpty() && it.length <= 6 && it.all { digit -> digit in '0'..'9' } }
                ?.toIntOrNull()?.takeIf { it in 1..MAX_INTRINSIC_DIMENSION }
        }
        if (raw.indices.any { raw[it].isNotEmpty() && bounds[it] == null })
            return DimensionFilterInput(null, "Use números inteiros entre 1 e 100.000 px.")
        val (lowWidth, highWidth, lowHeight, highHeight) = bounds
        if (lowWidth != null && highWidth != null && lowWidth > highWidth ||
            lowHeight != null && highHeight != null && lowHeight > highHeight) {
            return DimensionFilterInput(null, "O mínimo não pode ser maior que o máximo.")
        }
        return DimensionFilterInput(DimensionFilter(lowWidth, highWidth, lowHeight, highHeight, aspect), null)
    }

    private fun intrinsicDimension(row: JSONObject, key: String): Int? {
        val number = (row.opt(key) as? Number)?.toDouble() ?: return null
        if (!number.isFinite() || number < 1.0 || number > MAX_INTRINSIC_DIMENSION || number % 1.0 != 0.0)
            return null
        return number.toInt()
    }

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
        var cssCount = 0
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val url = canonicalHttpUrl(row.optString("url")) ?: continue
            if (row.optString("source") == "css-background") {
                if (!isCssRasterAddress(url)) continue
                val previous = out[url]
                if (previous != null) {
                    // A CSS use carries no IMG semantics for the same resource.
                    if (previous.declaredDecorative) out[url] = previous.copy(declaredDecorative = false)
                    continue
                }
                if (cssCount >= MAX_CSS_BACKGROUNDS) continue
                // The element box and URL suffix cannot report the image dimensions or Content-Type.
                out[url] = Candidate(url, "", false, null, null, null, cssBackground = true)
                cssCount++
                continue
            }
            val variant = row.optBoolean("responsive", false)
            val descriptorType = row.optString("descriptorType").takeIf { it == "w" || it == "x" }
            val descriptorValue = row.optDouble("descriptorValue", Double.NaN)
                .takeIf { descriptorType != null && it.isFinite() && it > 0.0 && it <= 1_000_000.0 }
            val imageToken = row.optString("imageToken").takeIf { it.isNotBlank() && it.length <= 32 } ?: url
            val variantGroup = row.optString("variantGroup").takeIf {
                descriptorValue != null && it.isNotBlank() && it.length <= 64
            }
            val width = if (variant) null else intrinsicDimension(row, "width")
            val height = if (variant) null else intrinsicDimension(row, "height")
            val mime = cleanImageMime(row.optString("mime").takeIf { it.isNotBlank() })
            val label = row.optString("label").filterNot(Char::isISOControl).take(MAX_LABEL_LENGTH)
            val key = url
            val thumbnail = row.optString("preview").takeIf { !variant && it.length in 12..5000 }
            val previous = out[key]
            val decoration = row.opt("declaredDecorative") == true && label.isBlank() &&
                previous?.declaredDecorative != false
            val candidate = Candidate(
                url, label, variant, mime, width, height, thumbnail,
                imageToken, variantGroup, descriptorType.takeIf { variantGroup != null },
                descriptorValue.takeIf { variantGroup != null },
                declaredDecorative = decoration,
            )
            // Preserve the loaded preview, but retain a srcset descriptor for the same URL.
            if (previous == null || previous.cssBackground || (previous.responsiveVariant && !variant)) {
                if (previous?.cssBackground == true) cssCount--
                out[key] = candidate
            } else if (!previous.responsiveVariant && variant && variantGroup != null &&
                previous.imageToken == imageToken) {
                out[key] = previous.copy(
                    variantGroup = variantGroup,
                    descriptorType = descriptorType,
                    descriptorValue = descriptorValue,
                    declaredDecorative = decoration,
                )
            } else if (previous.declaredDecorative && !decoration) {
                out[key] = previous.copy(declaredDecorative = false)
            }
            if (out.size >= MAX_IMAGES + MAX_VARIANTS) break
        }
        Result(expectedPage, out.values.toList())
    }.getOrNull()

    internal fun bestDeclaredPerImage(candidates: List<Candidate>, limit: Int = 20): List<Candidate> {
        if (limit <= 0) return emptyList()
        return candidates.filterNot { it.cssBackground }.groupBy { it.imageToken }.values.mapNotNull { image ->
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

    internal fun visibleWithDecorationsFilter(candidate: Candidate, hideDecorative: Boolean): Boolean =
        !hideDecorative || !candidate.declaredDecorative || candidate.cssBackground

    internal fun bestDeclaredSelection(
        candidates: List<Candidate>, alreadySelected: Set<String>, hideDecorative: Boolean, limit: Int = 20,
    ): Set<String> {
        val capacity = limit.coerceIn(0, 20)
        val retainedHidden = candidates.asSequence()
            .filter { it.url in alreadySelected && !visibleWithDecorationsFilter(it, hideDecorative) }
            .map { it.url }.distinct().take(capacity).toSet()
        val available = candidates.filter { visibleWithDecorationsFilter(it, hideDecorative) }
        return retainedHidden + bestDeclaredPerImage(available, capacity - retainedHidden.size).map { it.url }
    }

    internal fun canonicalHttpUrl(raw: String): String? = runCatching {
        if (raw.isBlank() || raw.length > MAX_URL_LENGTH) return null
        val uri = URI(raw)
        val scheme = uri.scheme?.lowercase()
        if (scheme !in setOf("http", "https") || uri.host.isNullOrBlank() ||
            uri.rawUserInfo != null || uri.fragment != null) return null
        uri.toASCIIString()
    }.getOrNull()

    private fun isCssRasterAddress(url: String): Boolean =
        url.length <= MAX_CSS_URL_LENGTH &&
            URI(url).rawPath.orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT) in cssRasterExtensions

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
     * scroll the page, read external stylesheets, or fetch any resource. CSS URLs must have a
     * raster suffix and are not decoded, rendered to canvas, or treated as loaded images.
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
    // The page's own explicit metadata is only a conservative review hint.
    // A named, interactive or semantically ambiguous element stays visible.
    const isDeclaredDecorative = img => {
      try {
        if (typeof window === 'undefined' || window !== window.top) return false;
        const attr = name => String(img.getAttribute(name) || '').trim();
        const role = attr('role').toLowerCase();
        if (role !== 'presentation' && role !== 'none' && attr('aria-hidden').toLowerCase() !== 'true') return false;
        if (attr('alt') || attr('aria-label') || attr('aria-labelledby') || attr('title') || attr('aria-describedby')) return false;
        if (img.getAttribute('usemap') !== null || img.getAttribute('ismap') !== null ||
          img.closest('a[href],button,[role="button"],[role="link"],[tabindex],[onclick]')) return false;
        return true;
      } catch (_) { return false; }
    };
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
    const add = (raw, img, responsive, mime, imageToken, variantGroup, descriptorType, descriptorValue, decorative) => {
      const url = safeUrl(raw);
      if (!url || output.length >= MAX_VARIANTS) return;
      const index = seen.get(url);
      if (index !== undefined) {
        const existing = output[index];
        // Any reuse without the hint keeps the shared URL visible.
        if (!decorative) delete existing.declaredDecorative;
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
      if (decorative) item.declaredDecorative = true;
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
    const addManualSources = (raw, img, mime, imageToken, decorative) => {
      String(raw || '').split(',').slice(0, 16).forEach(part => {
        const token = part.trim().split(/\s+/, 1)[0];
        if (token) add(token, img, true, mime, imageToken, '', '', 0, decorative);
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
      const decorative = isDeclaredDecorative(img);
      const current = safeUrl(img.currentSrc || img.src);
      if (current) add(current, img, false, '', imageToken, '', '', 0, decorative);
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
          add(row.url, img, true, mime, imageToken, group, row.kind, row.value, decorative));
      }
      addManualSources(img.getAttribute('srcset'), img, '', imageToken, decorative);
      if (picture) for (const source of Array.from(picture.querySelectorAll('source')).slice(0, 12))
        addManualSources(source.getAttribute('srcset'), img, source.getAttribute('type') || '', imageToken, decorative);
    }
    let imgSnapshot = JSON.stringify({page, images:output});
    if (imgSnapshot.length > 512000 && output.some(item => item.declaredDecorative)) {
      // Optional review evidence never makes an otherwise accepted image snapshot too large.
      output.forEach(item => { delete item.declaredDecorative; });
      imgSnapshot = JSON.stringify({page, images:output});
    }
    if (!document.body || typeof window === 'undefined' || window !== window.top) return imgSnapshot;
    const CSS_SCAN_NODES = 240, CSS_STYLE_READS = 192, CSS_ANCESTORS = 24;
    const MAX_CSS_ROWS = $MAX_CSS_BACKGROUNDS, MAX_CSS_URL = $MAX_CSS_URL_LENGTH, MAX_CSS_STYLE = 4608;
    // Existing IMG results keep their full allowance. CSS cannot push an accepted snapshot
    // above the native payload limit or consume the previously allocated IMG slots.
    const cssBudget = Math.min(24576, 512000 - imgSnapshot.length);
    if (cssBudget <= 0 || output.length >= MAX_VARIANTS) return imgSnapshot;
    let cssCount = 0, cssChars = 0, decorationChanged = false;
    const ignoredTags = new Set(['iframe','frame','canvas','svg','object','embed','script','style','template','noscript']);
    const htmlElement = el => el.namespaceURI === 'http://www.w3.org/1999/xhtml' && !ignoredTags.has(el.localName);
    const styles = new Map(), boxes = new Map();
    const styleFor = el => {
      if (styles.has(el)) return styles.get(el);
      if (styles.size >= CSS_STYLE_READS) return null;
      const style = getComputedStyle(el);
      styles.set(el, style);
      return style;
    };
    const boxFor = el => {
      if (!boxes.has(el)) boxes.set(el, el.getBoundingClientRect());
      return boxes.get(el);
    };
    const clips = value => /^(?:auto|scroll|hidden|clip)$/.test(value || '');
    const visibleCss = (el, box) => {
      let left = Math.max(0, box.left), right = Math.min(innerWidth, box.right);
      let top = Math.max(0, box.top), bottom = Math.min(innerHeight, box.bottom);
      const substantive = () => right - left >= 96 && bottom - top >= 64 &&
        (right - left) * (bottom - top) >= 9216;
      if (!substantive()) return false;
      let depth = 0;
      for (let node = el; node && node.nodeType === 1; node = node.parentElement) {
        if (depth++ >= CSS_ANCESTORS || !htmlElement(node)) return false;
        const style = styleFor(node);
        if (!style || style.display === 'none' || /^(?:hidden|collapse)$/.test(style.visibility) ||
            style.contentVisibility === 'hidden' || Number(style.opacity) <= 0) return false;
        if (node !== el && (clips(style.overflowX) || clips(style.overflowY))) {
          const clip = boxFor(node);
          if (clips(style.overflowX)) { left = Math.max(left, clip.left); right = Math.min(right, clip.right); }
          if (clips(style.overflowY)) { top = Math.max(top, clip.top); bottom = Math.min(bottom, clip.bottom); }
          if (!substantive()) return false;
        }
      }
      return true;
    };
    try {
      const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_ELEMENT);
      for (let i = 0; i < CSS_SCAN_NODES && cssCount < MAX_CSS_ROWS && output.length < MAX_VARIANTS; i++) {
        const el = walker.nextNode();
        if (!el) break;
        if (!htmlElement(el)) continue;
        const box = boxFor(el);
        if (Math.min(innerWidth, box.right) - Math.max(0, box.left) < 96 ||
            Math.min(innerHeight, box.bottom) - Math.max(0, box.top) < 64) continue;
        const background = styleFor(el)?.backgroundImage;
        if (!background || background.length > MAX_CSS_STYLE) continue;
        // Do not parse layers, gradients, image-set, escapes or embedded/generated images.
        const match = /^url\(\s*(?:"([^"\\\s()]+)"|'([^'\\\s()]+)'|([^"'\\\s()]+))\s*\)$/i.exec(background.trim());
        if (!match) continue;
        const url = safeUrl(match[1] || match[2] || match[3]);
        if (!url || url.length > MAX_CSS_URL || url.includes('#')) continue;
        const priorIndex = seen.get(url);
        if (priorIndex !== undefined && !output[priorIndex].declaredDecorative) continue;
        if (!/\.(?:jpe?g|png|webp|avif|gif|bmp)$/i.test(new URL(url).pathname) || !visibleCss(el, box)) continue;
        if (priorIndex !== undefined) {
          delete output[priorIndex].declaredDecorative;
          decorationChanged = true;
          continue;
        }
        const item = {url, source:'css-background'};
        const itemChars = JSON.stringify(item).length + 1;
        if (cssChars + itemChars > cssBudget) continue;
        cssCount++;
        cssChars += itemChars;
        seen.set(url, output.length);
        output.push(item);
      }
    } catch (_) {} // An unavailable CSS snapshot cannot erase existing IMG results.
    return cssCount || decorationChanged ? JSON.stringify({page, images:output}) : imgSnapshot;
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
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrowserImagesDialog(
    candidates: List<BrowserImageCapture.Candidate>,
    onDismiss: () -> Unit,
    onConfirm: (List<BrowserImageCapture.Candidate>) -> Unit,
) {
    var selected by remember(candidates) { mutableStateOf(emptySet<String>()) }
    var formatOnly by remember(candidates) { mutableStateOf<String?>(null) }
    var hideDecorative by remember(candidates) { mutableStateOf(false) }
    var dimensions by remember(candidates) { mutableStateOf(BrowserImageCapture.DimensionFilter.ALL) }
    var dimensionDialog by remember(candidates) { mutableStateOf(false) }
    var formatMenu by remember(candidates) { mutableStateOf(false) }
    val formats = remember(candidates) { candidates.mapNotNull(::galleryImageFormat).distinct().sorted() }
    val filtered = remember(candidates, formatOnly, dimensions, hideDecorative) {
        candidates.filter { item -> (formatOnly == null || galleryImageFormat(item) == formatOnly) &&
            dimensions.accepts(item) && BrowserImageCapture.visibleWithDecorationsFilter(item, hideDecorative) }
    }
    val selectedOutsideFilters = remember(filtered, selected) {
        selected.size - filtered.count { it.url in selected }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Imagens desta página") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Imagens carregadas, variantes responsivas e links simples de fundos CSS visíveis. " +
                        "Nenhum endereço foi consultado. Tamanho do arquivo desconhecido.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (candidates.isEmpty()) {
                    Text("Nenhuma imagem ou fundo CSS compatível foi encontrado na área visível.")
                } else {
                    FlowRow {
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
                        TextButton(onClick = { dimensionDialog = true }) {
                            Text(if (dimensions.active) "Dimensões filtradas" else "Dimensões")
                        }
                        val largeOnly = dimensions == BrowserImageCapture.DimensionFilter.LARGE
                        TextButton(onClick = {
                            dimensions = if (largeOnly) BrowserImageCapture.DimensionFilter.ALL
                                else BrowserImageCapture.DimensionFilter.LARGE
                        }) {
                            Text(if (largeOnly) "Ver todos os tamanhos" else "Só imagens grandes")
                        }
                        TextButton(onClick = { hideDecorative = !hideDecorative }) {
                            Text(if (hideDecorative) "Mostrar imagens decorativas" else "Ocultar imagens decorativas")
                        }
                    }
                    Row {
                        TextButton(enabled = candidates.any {
                            !it.cssBackground && BrowserImageCapture.visibleWithDecorationsFilter(it, hideDecorative)
                        }, onClick = {
                            // Reveal selections made across the entire page, including
                            // variants whose true dimensions are not yet measured.
                            formatOnly = null
                            dimensions = BrowserImageCapture.DimensionFilter.ALL
                            selected = BrowserImageCapture.bestDeclaredSelection(candidates, selected, hideDecorative)
                        }) { Text("Maior resolução declarada") }
                    }
                    if (dimensions.active) {
                        Text("O filtro de dimensões ou proporção oculta imagens sem medidas conhecidas.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (hideDecorative) {
                        Text("Só oculta imagens que a página marcou como decorativas. Sua seleção é mantida.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Text("A qualidade é indicada pelo site e não foi verificada.", style = MaterialTheme.typography.bodySmall)
                    val selectedSummary = "${selected.size} selecionadas · até 20 por vez"
                    Text(
                        if (selectedOutsideFilters == 0) selectedSummary
                        else "$selectedSummary · $selectedOutsideFilters fora dos filtros",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (filtered.isEmpty()) Text("Nenhuma imagem com esses filtros.")

                    LazyColumn(
                        modifier = Modifier.heightIn(max = 420.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(filtered, key = { it.url }) { item ->
                            val checked = item.url in selected
                            val canToggle = checked || selected.size < 20
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                    .toggleable(
                                        value = checked, enabled = canToggle, role = Role.Checkbox,
                                        onValueChange = { selected = if (it) selected + item.url else selected - item.url },
                                    )
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = checked,
                                    enabled = canToggle,
                                    onCheckedChange = null,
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
                                        if (item.cssBackground) {
                                            add("Fundo CSS")
                                        } else {
                                            add(if (item.responsiveVariant) "Variante responsiva" else "Imagem carregada")
                                            if (item.descriptorValue != null && item.descriptorType != null)
                                                add("Resolução declarada: ${item.descriptorValue}${item.descriptorType}")
                                            else add(if (item.responsiveVariant)
                                                "Qualidade indicada pelo site; não verificada"
                                            else "Imagem carregada; resolução não confirmada")
                                        }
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
    if (dimensionDialog) {
        GalleryDimensionsDialog(
            current = dimensions,
            onDismiss = { dimensionDialog = false },
            onApply = {
                dimensions = it
                dimensionDialog = false
            },
        )
    }
}

@Composable
private fun GalleryDimensionsDialog(
    current: BrowserImageCapture.DimensionFilter,
    onDismiss: () -> Unit,
    onApply: (BrowserImageCapture.DimensionFilter) -> Unit,
) {
    var minWidth by remember(current) { mutableStateOf(current.minWidth?.toString().orEmpty()) }
    var maxWidth by remember(current) { mutableStateOf(current.maxWidth?.toString().orEmpty()) }
    var minHeight by remember(current) { mutableStateOf(current.minHeight?.toString().orEmpty()) }
    var maxHeight by remember(current) { mutableStateOf(current.maxHeight?.toString().orEmpty()) }
    var aspect by remember(current) { mutableStateOf(current.aspect) }
    var choosingAspect by remember(current) { mutableStateOf(false) }
    val parsed = remember(minWidth, maxWidth, minHeight, maxHeight, aspect) {
        BrowserImageCapture.parseDimensionFilter(minWidth, maxWidth, minHeight, maxHeight, aspect)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Dimensões e proporção") },
        text = {
            Column(
                Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Medidas em pixels. Deixe em branco para não limitar.",
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GalleryPixelField(minWidth, { minWidth = it }, "Largura mín.", Modifier.weight(1f))
                    GalleryPixelField(maxWidth, { maxWidth = it }, "Largura máx.", Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GalleryPixelField(minHeight, { minHeight = it }, "Altura mín.", Modifier.weight(1f))
                    GalleryPixelField(maxHeight, { maxHeight = it }, "Altura máx.", Modifier.weight(1f))
                }
                androidx.compose.foundation.layout.Box {
                    TextButton(onClick = { choosingAspect = true }) { Text(aspect.label) }
                    DropdownMenu(expanded = choosingAspect, onDismissRequest = { choosingAspect = false }) {
                        BrowserImageCapture.Aspect.entries.forEach { option ->
                            DropdownMenuItem(
                                modifier = Modifier.semantics { selected = aspect == option },
                                text = { Text(option.label) },
                                onClick = { aspect = option; choosingAspect = false },
                            )
                        }
                    }
                }
                parsed.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss) { Text("Cancelar") }
                TextButton(onClick = { onApply(BrowserImageCapture.DimensionFilter.ALL) }) { Text("Limpar") }
            }
        },
        confirmButton = {
            TextButton(
                enabled = parsed.filter != null,
                onClick = { parsed.filter?.let(onApply) },
            ) { Text("Aplicar") }
        },
    )
}

@Composable
private fun GalleryPixelField(value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(it.take(24)) },
        modifier = modifier,
        singleLine = true,
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}
