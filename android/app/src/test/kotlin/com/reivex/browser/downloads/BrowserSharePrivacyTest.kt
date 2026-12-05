package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserSharePrivacyTest {
    @Test fun removesOnlyAllowlistedTrackingFieldsAndPreservesRawRemainder() {
        assertEquals(
            "https://example.test/p?name=a%2Bb&quality=720&name=second#chapter",
            BrowserSharePrivacy.stripTrackingParameters(
                "https://example.test/p?utm_source=mail&name=a%2Bb&gclid=click&quality=720&name=second#chapter",
            ),
        )
    }

    @Test fun leavesMalformedQueriesUntouched() {
        val malformed = "https://example.test/p?utm_source=mail&bad=%GG#keep"
        assertEquals(malformed, BrowserSharePrivacy.stripTrackingParameters(malformed))
        val overLimit = "https://example.test/p?" + (1..65).joinToString("&") { "utm_source=$it" }
        assertEquals(overLimit, BrowserSharePrivacy.stripTrackingParameters(overLimit))
    }

    @Test fun preservesSignedAndAuthenticatedUrlsVerbatim() {
        val signed = "https://example.test/p?utm_source=mail&X-Amz-Signature=abc#frag"
        assertEquals(signed, BrowserSharePrivacy.stripTrackingParameters(signed))
        val token = "https://example.test/p?fbclid=x&token=a%2Fb"
        assertEquals(token, BrowserSharePrivacy.stripTrackingParameters(token))
    }

    @Test fun preservesUrlsWithUserInfoVerbatim() {
        val url = "https://user:pass@example.test/p?utm_source=mail&view=full"
        assertEquals(url, BrowserSharePrivacy.stripTrackingParameters(url))
    }

    @Test fun leavesFragmentsAndUnrecognizedParametersAlone() {
        assertEquals(
            "https://example.test/p?view=full#utm_source=fragment",
            BrowserSharePrivacy.stripTrackingParameters(
                "https://example.test/p?view=full&utm_source=mail#utm_source=fragment",
            ),
        )
    }
    @org.junit.Test fun neverTreatsFragmentAsQueryOrTouchesAmbiguousDelimiters() {
        listOf("https://example.com/#?utm_source=x",
            "https://example.com/?utm_source=x;signature=my-signature",
            "https://bad_host/?utm_source=x").forEach { original ->
            org.junit.Assert.assertEquals(original, BrowserSharePrivacy.stripTrackingParameters(original))
        }
    }
}
