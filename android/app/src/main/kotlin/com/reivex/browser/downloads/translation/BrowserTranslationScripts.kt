package com.reivex.browser.downloads.translation

/**
 * This script only reads visible text nodes and later changes their nodeValue.
 * It does not insert HTML, evaluate translated strings, or send page content over the network.
 * The nonce-scoped closure keeps originals only in the active page's memory until undo/clear.
 */
internal object BrowserTranslationScripts {
    fun extract(token: String): String? {
        if (!BrowserTranslationPolicy.isValidToken(token)) return null

        val maxNodes = BrowserTranslationPolicy.MAX_NODES
        val maxNodeChars = BrowserTranslationPolicy.MAX_NODE_CHARS
        val maxTotalChars = BrowserTranslationPolicy.MAX_TOTAL_CHARS

        return """
          (() => {
            const key = "__rvx_translation_$token";
            const previous = window[key];
            if (previous) previous.undo();

            const excluded =
              'script,style,noscript,template,svg,canvas,iframe,object,embed,' +
              'nav,footer,aside,form,input,select,textarea,option,button,' +
              '[role="navigation"],[role="contentinfo"],[role="button"],' +
              '[role="menu"],[role="menuitem"],[role="tab"],[role="toolbar"],' +
              '[role="search"],[role="dialog"],[contenteditable],' +
              '[aria-hidden="true"],[hidden]';

            const isVisible = node => {
              const element = node && node.parentElement;
              if (!element || element.closest(excluded)) return false;
              let depth = 0;
              for (let current = element; current; current = current.parentElement) {
                if (++depth > 48) return false;
                const style = getComputedStyle(current);
                if (style.display === 'none' ||
                    style.visibility === 'hidden' ||
                    style.visibility === 'collapse' ||
                    Number(style.opacity) === 0) return false;
              }
              return true;
            };

            const records = [];
            const output = [];
            let total = 0;
            let inspected = 0;
            let bounded = false;

            if (document.body) {
              const walker = document.createTreeWalker(
                document.body, NodeFilter.SHOW_TEXT
              );
              let node;
              while ((node = walker.nextNode())) {
                if (++inspected > 1600 || records.length >= $maxNodes) {
                  bounded = true;
                  break;
                }
                const original = node.nodeValue || '';
                if (!original || original.length > $maxNodeChars * 2) {
                  if (original) bounded = true;
                  continue;
                }
                if (!isVisible(node)) continue;
                const start = original.length - original.trimStart().length;
                const end = original.trimEnd().length;
                const text = original.slice(start, end);
                if (!text) continue;
                if (text.length > $maxNodeChars) { bounded = true; continue; }
                if (text.length > $maxTotalChars - total) { bounded = true; break; }

                const id = 'n' + records.length;
                records.push({
                  id, node, original,
                  prefix: original.slice(0, start),
                  suffix: original.slice(end),
                  applied: null
                });
                output.push({ id, text });
                total += text.length;
              }
            }

            window[key] = {
              apply(values) {
                let changed = 0;
                for (const record of records) {
                  const value = values && values[record.id];
                  if (typeof value !== 'string' || !value.trim() ||
                      value.length > $maxNodeChars) continue;
                  if (!record.node.isConnected ||
                      record.node.nodeValue !== record.original) continue;

                  const translated = record.prefix + value + record.suffix;
                  record.node.nodeValue = translated;
                  record.applied = translated;
                  changed++;
                }
                return changed;
              },
              undo() {
                let restored = 0;
                for (const record of records) {
                  if (!record.applied || !record.node.isConnected) continue;
                  if (record.node.nodeValue === record.applied) {
                    record.node.nodeValue = record.original;
                    restored++;
                  }
                  record.applied = null;
                }
                delete window[key];
                return restored;
              }
            };

            return JSON.stringify({
              token: "$token", nodes: output, bounded,
              language: (document.documentElement?.lang || '').slice(0, 35)
            });
          })()
        """.trimIndent()
    }
}
