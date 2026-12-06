package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class DownloadHttpDigestPolicyTest {
    // Two different checksums for the complete representation and its fragment,
    // from the partial response example in RFC 9530, Appendix B.3.
    private val whole = "sha-256=:RK/0qy18MlBSVnWgjwz6lZEWjP/lF5HF9bvEF8FabDg=:"
    private val fragment = "sha-256=:jjcgBDWNAtbYUXI37CVG3gRuGOAjaaDRGpIUFsdyepQ=:"
    private val wholeHex = "44aff4ab2d7c3250525675a08f0cfa9591168cffe51791c5f5bbc417c15a6c38"
    private val legacy = "a".repeat(32) to "MD5"

    private fun choose(
        code: Int = 200,
        range: String? = null,
        encoding: String? = null,
        type: String? = null,
        resume: Long = 0,
        repr: List<String> = emptyList(),
        content: List<String> = emptyList(),
        fallback: () -> Pair<String, String>? = { legacy },
    ) = DownloadHttpDigestPolicy.select(resume, code, range, encoding, type, { repr }, { content }, fallback)

    @Test fun acceptsFullIdentityContentDigest() {
        assertEquals(wholeHex to "SHA-256", choose(content = listOf(whole), encoding = "Identity"))
        assertEquals(wholeHex to "SHA-256", choose(code = 206, range = "bytes 0-18/19", content = listOf(whole)))
    }

    @Test fun selectsWholeRepresentationOverDigestOfThePartialContent() {
        assertEquals(wholeHex to "SHA-256", choose(code = 206, range = "bytes 0-8/19",
            repr = listOf(whole), content = listOf(fragment)))
        assertNull(choose(code = 206, range = "bytes 0-8/19", content = listOf(fragment),
            fallback = { fail("Do not apply a legacy hash to a partial response"); null }))
    }

    @Test fun doesNotReadDigestOnResumeOrInvalidRange() {
        assertNull(choose(code = 206, range = "bytes 1-18/19", resume = 1, repr = listOf(whole)))
        assertNull(choose(code = 206, range = "bytes 1-18/19", repr = listOf(whole)))
        assertNull(choose(code = 206, range = "bytes 0-18/*", repr = listOf(whole)))
        assertNull(choose(code = 200, range = "bytes 0-18/19", repr = listOf(whole)))
    }

    @Test fun excludesEncodedMultipartAndNonSuccessResponses() {
        assertNull(choose(encoding = "gzip", repr = listOf(whole)))
        assertNull(choose(type = "Multipart/ByteRanges; boundary=part", repr = listOf(whole)))
        assertNull(choose(code = 404, repr = listOf(whole)))
    }

    @Test fun supportsMultipleDictionaryLinesButRejectsDuplicateAndMalformedValues() {
        assertEquals(wholeHex to "SHA-256", choose(repr = listOf("test=:YmFy:", whole)))
        assertEquals(legacy, choose(repr = listOf(whole, fragment)))
        assertEquals(legacy, choose(repr = listOf(whole.replace("=:", ":"))))
        assertEquals(legacy, choose(repr = listOf("sha-256=:YWJj:")))
        assertEquals(legacy, choose(repr = listOf("a".repeat(4097))))
    }

    @Test fun keepsLegacyFallbackAndUsesModernDigestFirst() {
        assertEquals(legacy, choose())
        assertEquals(wholeHex to "SHA-256", choose(repr = listOf(whole),
            fallback = { fail("Do not parse legacy when SHA-256 is known"); null }))
        assertNull(choose(fallback = { null }))
    }
}
