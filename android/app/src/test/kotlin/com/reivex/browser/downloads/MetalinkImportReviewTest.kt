package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MetalinkImportReviewTest {
    private fun item(
        name: String,
        digest: MetalinkImportParser.Digest?,
        url: String = "https://mirror.example.org/file.bin",
    ) = MetalinkImportParser.File(
        name = name,
        size = 7,
        digest = digest,
        sources = listOf(MetalinkImportParser.Source(url, 1, 0)),
    )

    @Test fun onlyCompleteSha256EntriesStartSelected() {
        val plan = MetalinkImportParser.Plan(
            files = listOf(
                item("verified.bin", MetalinkImportParser.Digest("SHA-256", "a".repeat(64))),
                item("sha512.bin", MetalinkImportParser.Digest("SHA-512", "b".repeat(128))),
                item("unknown.bin", null),
            ),
            warnings = emptyList(),
        )
        val review = MetalinkImportReview.create(plan)
        assertEquals(setOf(0), review.selectedIndexes)
        assertTrue(review.rows[0].enabled)
        assertFalse(review.rows[1].enabled)
        assertTrue(review.rows[1].disabledReason!!.contains("SHA-512"))
        assertFalse(review.rows[2].enabled)
        assertTrue(review.rows[2].disabledReason!!.contains("Sem hash"))
        assertEquals(listOf("verified.bin"), review.selectedFiles().map { it.name })
    }

    @Test fun selectedSha256CarriesExactPrimaryUrlSizeAndStoreHashFields() {
        val digest = "A".repeat(64)
        val plan = MetalinkImportParser.Plan(
            files = listOf(item(
                "release.bin",
                MetalinkImportParser.Digest("sha-256", digest),
                "https://mirror.example.org/path/file?sig=a%2Fb",
            )),
            warnings = emptyList(),
        )
        val candidate = MetalinkImportReview.create(plan).selectedQueueCandidates().single()
        assertEquals("release.bin", candidate.name)
        assertEquals("https://mirror.example.org/path/file?sig=a%2Fb", candidate.url)
        assertEquals(7L, candidate.declaredSize)
        assertEquals(digest.lowercase(), candidate.expectedHash)
        assertEquals("SHA-256", candidate.hashType)
    }

    @Test fun invalidDigestNameAndAddressCannotBeSelected() {
        val plan = MetalinkImportParser.Plan(
            files = listOf(
                item("bad-hash.bin", MetalinkImportParser.Digest("SHA-256", "z".repeat(64))),
                item("../escape.bin", MetalinkImportParser.Digest("SHA-256", "a".repeat(64))),
                item("bad-host.bin", MetalinkImportParser.Digest("SHA-256", "a".repeat(64)),
                    "file:///etc/passwd"),
            ),
            warnings = emptyList(),
        )
        val review = MetalinkImportReview.create(plan)
        assertTrue(review.selectedIndexes.isEmpty())
        assertTrue(review.rows.all { !it.enabled })
        assertTrue(review.toggle(0).selectedIndexes.isEmpty())
    }

    @Test fun userCanDeselectAndReSelectOnlyVerifiedRows() {
        val plan = MetalinkImportParser.Plan(
            files = listOf(item("a.bin", MetalinkImportParser.Digest("SHA-256", "a".repeat(64)))),
            warnings = emptyList(),
        )
        val review = MetalinkImportReview.create(plan)
        assertTrue(review.toggle(0).selectedIndexes.isEmpty())
        assertEquals(setOf(0), review.toggle(0).toggle(0).selectedIndexes)
    }
}
