package com.reivex.browser.downloads

/** Reuse the pager for one local block without leaving an observer waiting for another block. */
internal object BrowserGuideCollectionJavascript {
    fun singleRead(scan: String, cleanup: String): String = """
        (function(){
          try { const result = $scan; return result; }
          finally { $cleanup }
        })();
    """.trimIndent()
}
