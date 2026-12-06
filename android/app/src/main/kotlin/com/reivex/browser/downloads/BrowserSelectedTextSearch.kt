package com.reivex.browser.downloads

import java.net.URI
import org.json.JSONTokener

/** Pure, memory-only policy for an explicit selected-text search request. */
internal object BrowserSelectedTextSearch {
    const val MAX_SELECTION_CODE_POINTS = 500
    const val MAX_DOCUMENT_URL_LENGTH = 8192
    private const val MAX_INSPECTED_ELEMENTS = 2048

    internal data class RequestStamp(
        val tabId: String,
        val profileId: String,
        val navigationEpoch: Long,
        val documentUrl: String,
    )

    internal data class CurrentPage(
        val tabId: String,
        val profileId: String,
        val navigationEpoch: Long,
        val documentUrl: String?,
        val privateMode: Boolean,
    )

    /** Called only from an explicit normal-browser menu action; null means fail closed. */
    fun beginRequest(
        tabId: String,
        profileId: String,
        navigationEpoch: Long,
        documentUrl: String?,
        privateMode: Boolean,
        explicitUserAction: Boolean,
    ): RequestStamp? {
        if (!explicitUserAction || privateMode || tabId.isBlank() || profileId.isBlank() || navigationEpoch < 0) return null
        val safeUrl = documentUrl?.takeIf(::isSafeDocumentUrl) ?: return null
        return RequestStamp(tabId, profileId, navigationEpoch, safeUrl)
    }

    /** Treat JavaScript output as untrusted plain text; reject controls, then cap by Unicode code point. */
    fun sanitizeSelection(rawText: String?, collapsed: Boolean = false): String? {
        if (collapsed || rawText.isNullOrEmpty() || rawText.any { Character.isISOControl(it) }) return null
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return null
        val count = trimmed.codePointCount(0, trimmed.length)
        val end = if (count > MAX_SELECTION_CODE_POINTS)
            trimmed.offsetByCodePoints(0, MAX_SELECTION_CODE_POINTS) else trimmed.length
        return trimmed.substring(0, end).takeIf { it.isNotBlank() }
    }

    /** WebView JSON-encodes the script result, which is itself a JSON string or null. */
    fun decodeWebViewResult(encoded: String?): String? {
        if (encoded == null || encoded.length > 12_000) return null
        return runCatching {
            val envelope = JSONTokener(encoded).nextValue() as? String ?: return null
            val value = JSONTokener(envelope).nextValue() as? String
            sanitizeSelection(value)
        }.getOrNull()
    }

    fun isCurrentRequest(request: RequestStamp, current: CurrentPage): Boolean =
        !current.privateMode && current.tabId == request.tabId && current.profileId == request.profileId &&
            current.navigationEpoch == request.navigationEpoch &&
            current.documentUrl?.takeIf(::isSafeDocumentUrl) == request.documentUrl

    /**
     * Returns the previewed plain-text query only after explicit confirmation and a fresh context.
     * This does not resolve a search URL, navigate, send, store, or log the text.
     */
    fun confirmedQuery(
        request: RequestStamp,
        current: CurrentPage,
        previewText: String?,
        selectionCollapsed: Boolean,
        previewConfirmed: Boolean,
    ): String? {
        if (!previewConfirmed || !isCurrentRequest(request, current)) return null
        return sanitizeSelection(previewText, selectionCollapsed)
    }

    private fun isSafeDocumentUrl(raw: String): Boolean {
        if (raw.isBlank() || raw.length > MAX_DOCUMENT_URL_LENGTH ||
            raw.any { Character.isISOControl(it) || it.isWhitespace() }) return false
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        return uri.isAbsolute && !uri.isOpaque && uri.scheme?.lowercase() in setOf("http", "https") &&
            !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
            (uri.port == -1 || uri.port in 1..65535)
    }

    /**
     * Minimal main-frame JavaScript: obtains only window.getSelection().toString(), after rejecting
     * protected selections. It never reads form values, element text/content, iframe documents,
     * clipboard, storage, headers, or page URLs. It returns JSON.stringify(text) or null.
     * The bounded DOM walk inspects only element tags/attributes/styles and fails closed if large.
     */
    val extractionScript: String = """(function(){
      try {
        if (window.top !== window.self || !document.body || document.designMode === 'on') return null;
        var selection = window.getSelection();
        if (!selection || selection.isCollapsed || selection.rangeCount !== 1) return null;
        var range = selection.getRangeAt(0);
        function elementFor(node) { return node && (node.nodeType === 1 ? node : node.parentElement); }
        function excluded(element) {
          if (!element || element.nodeType !== 1) return false;
          var tag = element.tagName.toLowerCase();
          if (tag === 'input' || tag === 'textarea' || tag === 'select' || tag === 'option' ||
              tag === 'iframe' || tag === 'frame' || tag === 'object' || tag === 'embed') return true;
          if (element.isContentEditable || element.hidden || element.hasAttribute('hidden') ||
              element.getAttribute('aria-hidden') === 'true') return true;
          var editable = element.getAttribute('contenteditable');
          if (editable !== null && editable.toLowerCase() !== 'false' && editable.toLowerCase() !== 'inherit') return true;
          var style = window.getComputedStyle(element);
          return style.display === 'none' || style.visibility === 'hidden' || style.visibility === 'collapse' ||
              style.contentVisibility === 'hidden' || Number(style.opacity) === 0;
        }
        function excludedThroughBody(element) {
          for (var current = element; current && current.nodeType === 1; current = current.parentElement) {
            if (excluded(current)) return true;
            if (current === document.body) return false;
          }
          return true;
        }
        var active = elementFor(document.activeElement);
        if (active && excludedThroughBody(active)) return null;
        var start = elementFor(range.startContainer), end = elementFor(range.endContainer);
        if (!start || !end || !document.body.contains(start) || !document.body.contains(end) ||
            excludedThroughBody(start) || excludedThroughBody(end)) return null;
        if (!range.getClientRects || range.getClientRects().length === 0) return null;
        var root = elementFor(range.commonAncestorContainer);
        if (!root || !document.body.contains(root) || excludedThroughBody(root)) return null;
        var walker = document.createTreeWalker(root, NodeFilter.SHOW_ELEMENT);
        var inspected = 0, node;
        while ((node = walker.nextNode())) {
          if (++inspected > $MAX_INSPECTED_ELEMENTS) return null;
          if (range.intersectsNode(node) && excluded(node)) return null;
        }
        if (range.startContainer === range.endContainer && range.startContainer.nodeType === 3) {
          if (range.endOffset - range.startOffset > 4096) return null;
        } else {
          var textNodes = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
          var measured = 0, chars = 0;
          while ((node = textNodes.nextNode())) {
            if (++measured > 2048) return null;
            if (range.intersectsNode(node)) {
              chars += node.length;
              if (chars > 4096) return null;
            }
          }
        }
        var text = selection.toString();
        if (!text) return null;
        var bounded = '', index = 0, codePoints = 0;
        while (index < text.length && codePoints < $MAX_SELECTION_CODE_POINTS) {
          var point = text.codePointAt(index);
          if (point <= 31 || (point >= 127 && point <= 159)) return null;
          bounded += String.fromCodePoint(point);
          index += point > 65535 ? 2 : 1;
          codePoints++;
        }
        bounded = bounded.trim();
        return bounded ? JSON.stringify(bounded) : null;
      } catch (_) { return null; }
    })()""".trimIndent()
}
