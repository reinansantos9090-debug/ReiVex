package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MetalinkImportReviewTest {
    private fun item(
        name: String,
        digest: MetalinkImportParser.Digest?,
        urls: List<String> = listOf("https://mirror.example.org/file.bin"),
    ) = MetalinkImportParser.File(
        name = name,
        size = 7,
        digest = digest,
        sources = urls.mapIndexed { index, url ->
            MetalinkImportParser.Source(url, index + 1, index)
        },
    )

    @Test fun onlyEntriesWithCompleteStrongDigestsStartSelected() {
        val plan = MetalinkImportParser.Plan(
            files = listOf(
                item("verified.bin", MetalinkImportParser.Digest("SHA-256", "a".repeat(64))),
                item("sha512.bin", MetalinkImportParser.Digest("SHA-512", "b".repeat(128))),
                item("unknown.bin", null),
            ),
            warnings = emptyList(),
        )
        val review = MetalinkImportReview.create(plan)
        assertEquals(setOf(0, 1), review.selectedIndexes)
        assertTrue(review.rows[0].enabled)
        assertTrue(review.rows[1].enabled)
        assertFalse(review.rows[2].enabled)
        assertTrue(review.rows[2].disabledReason!!.contains("Sem hash"))
        assertEquals(listOf("verified.bin", "sha512.bin"), review.selectedFiles().map { it.name })
        assertEquals(listOf("SHA-256", "SHA-512"), review.selectedQueueCandidates().map { it.hashType })
        assertEquals("b".repeat(128), review.selectedQueueCandidates().last().expectedHash)
    }

    @Test fun selectedSha256CarriesEveryConfirmedSourceInManifestOrder() {
        val digest = "A".repeat(64)
        val urls = listOf(
            "https://mirror.example.org/path/file?sig=a%2Fb",
            "https://backup.example.net/path/file",
        )
        val plan = MetalinkImportParser.Plan(
            files = listOf(item("release.bin", MetalinkImportParser.Digest("sha-256", digest), urls)),
            warnings = emptyList(),
        )
        val candidate = MetalinkImportReview.create(plan).selectedQueueCandidates().single()
        assertEquals("release.bin", candidate.name)
        assertEquals(urls.first(), candidate.url)
        assertEquals(urls, candidate.sourceUrls.urls)
        assertEquals(7L, candidate.declaredSize)
        assertEquals(digest.lowercase(), candidate.expectedHash)
        assertEquals("SHA-256", candidate.hashType)
    }

    @Test fun invalidDigestNameAndPrimaryAddressCannotBeSelected() {
        val plan = MetalinkImportParser.Plan(
            files = listOf(
                item("bad-hash.bin", MetalinkImportParser.Digest("SHA-256", "z".repeat(64))),
                item("short-sha512.bin", MetalinkImportParser.Digest("SHA-512", "a".repeat(64))),
                item("weak.bin", MetalinkImportParser.Digest("MD5", "a".repeat(32))),
                item("../escape.bin", MetalinkImportParser.Digest("SHA-256", "a".repeat(64))),
                item("bad-host.bin", MetalinkImportParser.Digest("SHA-256", "a".repeat(64)),
                    listOf("file:///etc/passwd")),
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
