package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class GeneratedBlobJavaScriptTest {
    @Test fun appValuesRemainOnlyJavaScriptLiteralArguments() {
        assertEquals(
            """globalThis.__reiVexGeneratedBlob.probe("https://example.test","https://example.test/\u0022);x=1//\u005c\u000a\u2028\u2029\ud83d\ude00")""",
            GeneratedBlobJavaScript.probe("https://example.test", "https://example.test/\");x=1//\\\n\u2028\u2029😀"),
        )
        assertEquals("globalThis.__reiVexGeneratedBlob.cancel(null)", GeneratedBlobJavaScript.cancel(null))
    }
}
