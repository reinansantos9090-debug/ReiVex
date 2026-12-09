package com.reivex.browser.torrent

import java.security.MessageDigest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentPublicReferenceProofTest {
    @Test fun acceptsV1V2AndHybridOnlyWithTheEntireExpectedNativeIdentitySet() {
        for ((v1, v2) in listOf(true to false, false to true, true to true)) {
            val info = info(v1, v2)
            val ids = identities(info, v1, v2)
            val proof = requireNotNull(TorrentPublicReferenceProof.verify(wrap(info), ids))
            assertTrue(proof.matches(ids))
            assertFalse(proof.matches(emptySet()))
            assertNull(TorrentPublicReferenceProof.verify(wrap(info), emptySet()))
            if (ids.size == 2) ids.forEach { assertNull(TorrentPublicReferenceProof.verify(wrap(info), setOf(it))) }
            val other = TorrentIdentity("btih", "a".repeat(40))
            assertNull(TorrentPublicReferenceProof.verify(wrap(info), setOf(other)))
        }
    }

    @Test fun onlyExactExplicitIntegerZeroInsideInfoSupportsAPublicProof() {
        for (value in listOf(null, "i1e", "i-0e", "i00e", "1:0", "i-1e", "i2e")) {
            val info = info(true, false, value)
            assertNull(TorrentPublicReferenceProof.verify(wrap(info), identities(info, true, false)))
        }
        val missing = info(true, false, null)
        assertNull(TorrentPublicReferenceProof.verify(("d4:info${missing}7:privatei0ee").encodeToByteArray(),
            identities(missing, true, false)))
    }

    @Test fun rejectsDuplicateUnsortedTruncatedAndTrailingFormsEvenIfDigestMatches() {
        val original = info(true, false)
        val invalid = listOf(
            original.replace("7:privatei0e", "7:privatei0e7:privatei0e"),
            original.replace("7:privatei0e", "07:privatei0e"),
            original.replace("4:name1:a", "7:privatei0e4:name1:a").replaceAfterLast("6:pieces20:" + "a".repeat(20), "e"),
            original.replace("6:lengthi1e", "6:lengthi9223372036854775808e"),
        )
        invalid.forEach { assertNull(TorrentPublicReferenceProof.verify(wrap(it), identities(it, true, false))) }
        val bytes = wrap(original)
        val ids = identities(original, true, false)
        assertNull(TorrentPublicReferenceProof.verify(bytes.copyOf(bytes.size - 1), ids))
        assertNull(TorrentPublicReferenceProof.verify(bytes + "0:".encodeToByteArray(), ids))
        assertNull(TorrentPublicReferenceProof.verify(("d4:info${original}4:info${original}e").encodeToByteArray(), ids))
    }

    @Test fun unsupportedShapeDoesNotBorrowAnIdentityFromIgnoredTopLevelData() {
        val original = info(true, false)
        val altered = original.replace("6:pieces20:" + "a".repeat(20), "")
        assertNull(TorrentPublicReferenceProof.verify(wrap(altered), identities(altered, true, false)))
        val unsupported = info(false, true).replace("12:meta versioni2e", "12:meta versioni3e")
        assertNull(TorrentPublicReferenceProof.verify(wrap(unsupported), identities(unsupported, false, true)))
        val ids = identities(original, true, false)
        val otherTopLevelData = "d8:announce22:https://x.test/secret!4:info${original}e".encodeToByteArray()
        val proof = requireNotNull(TorrentPublicReferenceProof.verify(otherTopLevelData, ids))
        assertFalse(proof.toString().contains("secret"))
        assertNotNull(TorrentPublicReferenceProof.verify(wrap(original), ids))
    }

    @Test fun rejectsOverBudgetBytesTokensAndNesting() {
        val i = info(true, false)
        val ids = identities(i, true, false)
        assertNull(TorrentPublicReferenceProof.verify(ByteArray(MAX_TORRENT_METADATA_BYTES + 1), ids))
        assertNull(TorrentPublicReferenceProof.verify(("d1:al" + "i1e".repeat(65_537) + "e4:info${i}e").encodeToByteArray(), ids))
        assertNull(TorrentPublicReferenceProof.verify(("d1:a" + "l".repeat(50) + "e".repeat(50) + "4:info${i}e").encodeToByteArray(), ids))
    }

    private fun info(v1: Boolean, v2: Boolean, privateValue: String? = "i0e"): String =
        "d" + (if (v2) "9:file treed1:ad0:d6:lengthi1e11:pieces root32:" + "z".repeat(32) + "eee" else "") +
            (if (v1) "6:lengthi1e" else "") + (if (v2) "12:meta versioni2e" else "") +
            "4:name1:a12:piece lengthi16384e" + (if (v1) "6:pieces20:" + "a".repeat(20) else "") +
            (privateValue?.let { "7:private$it" } ?: "") + "e"

    private fun wrap(info: String) = "d4:info${info}e".encodeToByteArray()

    private fun identities(info: String, v1: Boolean, v2: Boolean): Set<TorrentIdentity> = buildSet {
        fun digest(algo: String) = MessageDigest.getInstance(algo).digest(info.encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        if (v1) add(TorrentIdentity("btih", digest("SHA-1")))
        if (v2) add(TorrentIdentity("btmh", digest("SHA-256")))
    }

}
