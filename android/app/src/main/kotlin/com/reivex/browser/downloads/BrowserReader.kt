package com.reivex.browser.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale

/** A bounded, inert representation of text already present in the loaded WebView document. */
internal data class BrowserReaderBlock(val text: String, val heading: Boolean)

internal data class BrowserReaderDocument(val title: String, val blocks: List<BrowserReaderBlock>) {
    val characterCount: Int get() = blocks.sumOf { it.text.length }
}

internal data class BrowserReaderRequest(val tabId: String, val pageUrl: String, val pageEpoch: Int)

internal object BrowserReaderPolicy {
    const val MIN_CHARACTERS = 350
    const val MAX_CHARACTERS = 24_000
    const val MAX_BLOCKS = 100
    const val MAX_BLOCK_CHARACTERS = 1_600

    fun isHttpDocument(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") &&
            !uri.host.isNullOrBlank() && uri.userInfo == null
    }.getOrDefault(false)

    fun isCurrent(
        request: BrowserReaderRequest,
        tabId: String,
        pageUrl: String,
        pageEpoch: Int,
        activeWebView: Boolean,
        privateMode: Boolean,
    ): Boolean = !privateMode && activeWebView &&
        request.tabId == tabId &&
        request.pageUrl == pageUrl &&
        request.pageEpoch == pageEpoch &&
        isHttpDocument(pageUrl)
}

internal object BrowserReaderExtractor {
    /**
     * Reads only the live DOM in the already-loaded page. It never fetches, renders, or evaluates
     * returned markup. Every value that crosses back into the app is plain text in JSON.
     */
    val script: String = """
        (() => {
          const normalize = value => (value || "").replace(/\s+/g, " ").trim();
          const hidden = element => {
            if (!element || element.closest(
              'script,style,noscript,template,svg,canvas,nav,footer,aside,form,button,input,select,textarea,[role="navigation"],[role="contentinfo"],[role="button"],[role="menu"],[role="menuitem"],[role="tab"],[role="toolbar"],[contenteditable="true"],[aria-hidden="true"],[hidden]'
            )) return true;
            const style = window.getComputedStyle(element);
            return style.display === "none" || style.visibility === "hidden" ||
              style.visibility === "collapse" || Number(style.opacity) === 0;
          };
          const roots = Array.from(document.querySelectorAll('article,[role="main"],main'))
            .slice(0, 20)
            .filter(root => !hidden(root))
            .map(root => {
              const text = normalize(root.innerText || root.textContent);
              const rank = root.matches("article") ? 300 :
                root.matches('[role="main"]') ? 200 : 100;
              return { root, text, score: rank + Math.min(text.length, 12000) / 100 };
            })
            .filter(candidate => candidate.text.length >= __MIN_CHARS__)
            .sort((a, b) => b.score - a.score);
          const root = roots.length ? roots[0].root : document.body;
          const nodes = root ? Array.from(root.querySelectorAll("h1,h2,h3,h4,p,blockquote,li,pre")) : [];
          const blocks = [];
          let total = 0;
          let inspected = 0;
          for (const element of nodes) {
            if (++inspected > 1500 || blocks.length >= __MAX_BLOCKS__) break;
            if (hidden(element)) continue;
            const text = normalize(element.innerText || element.textContent)
              .slice(0, __MAX_BLOCK_CHARS__);
            if (!text || text.length < 2) continue;
            const remaining = __MAX_CHARS__ - total;
            if (remaining <= 0) break;
            const bounded = text.slice(0, remaining);
            blocks.push({ text: bounded, heading: /^H[1-4]$/.test(element.tagName) });
            total += bounded.length;
          }
          const titleNode = root && root.querySelector("h1");
          const title = normalize(titleNode && (titleNode.innerText || titleNode.textContent)) ||
            normalize(document.title) || "Página";
          return JSON.stringify({ title: title.slice(0, 240), blocks });
        })()
    """.trimIndent().replace("__MIN_CHARS__", "${BrowserReaderPolicy.MIN_CHARACTERS}")
        .replace("__MAX_BLOCKS__", "${BrowserReaderPolicy.MAX_BLOCKS}")
        .replace("__MAX_BLOCK_CHARS__", "${BrowserReaderPolicy.MAX_BLOCK_CHARACTERS}")
        .replace("__MAX_CHARS__", "${BrowserReaderPolicy.MAX_CHARACTERS}")

    /** WebView returns a JSON string containing another JSON document. Reject malformed or weak text. */
    fun decode(evaluatedValue: String?): BrowserReaderDocument? = runCatching {
        if (evaluatedValue.isNullOrBlank() || evaluatedValue == "null" || evaluatedValue.length > 330_000) return null
        val payload = JSONArray("[$evaluatedValue]").optString(0)
        if (payload.isBlank() || payload == "null") return null
        val json = JSONObject(payload)
        val source = json.optJSONArray("blocks") ?: return null
        val blocks = ArrayList<BrowserReaderBlock>(minOf(source.length(), BrowserReaderPolicy.MAX_BLOCKS))
        var total = 0
        for (index in 0 until minOf(source.length(), BrowserReaderPolicy.MAX_BLOCKS)) {
            val item = source.optJSONObject(index) ?: continue
            val text = item.optString("text").trim()
                .take(BrowserReaderPolicy.MAX_BLOCK_CHARACTERS)
            if (text.isBlank()) continue
            val remaining = BrowserReaderPolicy.MAX_CHARACTERS - total
            if (remaining <= 0) break
            val bounded = text.take(remaining)
            blocks += BrowserReaderBlock(bounded, item.optBoolean("heading"))
            total += bounded.length
        }
        if (total < BrowserReaderPolicy.MIN_CHARACTERS || blocks.isEmpty()) return null
        val title = json.optString("title").trim().take(240).ifBlank { "Página" }
        BrowserReaderDocument(title, blocks)
    }.getOrNull()
}

@Composable
internal fun BrowserReaderDialog(
    document: BrowserReaderDocument,
    saving: Boolean,
    onSave: () -> Unit,
    exporting: Boolean,
    onExport: () -> Unit,
    onClose: () -> Unit,
    saveEnabled: Boolean = true,
    savingRevision: Boolean = false,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Modo de leitura", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(document.title, style = MaterialTheme.typography.titleLarge,
                            maxLines = 2, fontWeight = FontWeight.SemiBold)
                        TextButton(onClick = onSave, enabled = saveEnabled && !saving) {
                            Text(when {
                                saving -> "Salvando…"
                                savingRevision -> "Salvar nova versão do artigo"
                                else -> "Salvar artigo offline"
                            })
                        }
                        TextButton(onClick = onExport, enabled = !exporting) {
                            Text(if (exporting) "Exportando…" else "Exportar EPUB")
                        }
                        BrowserReaderSpeechControls(document)
                    }
                    IconButton(onClick = onClose) {
                        Icon(Icons.Filled.Close, contentDescription = "Fechar modo de leitura")
                    }
                }
                Surface(
                    Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    SelectionContainer {
                        LazyColumn(
                            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 48.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            itemsIndexed(document.blocks) { _, block ->
                                if (block.heading) {
                                    Text(block.text, style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.SemiBold)
                                } else {
                                    Text(block.text, style = MaterialTheme.typography.bodyLarge,
                                        lineHeight = MaterialTheme.typography.bodyLarge.lineHeight)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
