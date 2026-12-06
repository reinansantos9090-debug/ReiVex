package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadRenameRuleTest {
    private val policy = DownloadRenameRule

    @Test fun compoundArchiveExtensionAndOriginalWhitespaceAreHandledSafely() {
        val operation = DownloadRenameRule.Operation.SuffixBeforeExtension("_copy")
        assertEquals("archive_copy.tar.gz",
            DownloadRenameRule.preview("archive.tar.gz", enabled = true, operation).proposedFilename)
        assertEquals(DownloadRenameRule.Status.INVALID_FILENAME,
            DownloadRenameRule.preview(" archive.tar.gz", enabled = true, operation).status)
    }

    @Test
    fun prefixSuffixAndLiteralReplacePreserveExtension() {
        assertEquals("[site] video.final.MP4", policy.preview(
            "video.final.MP4", true, DownloadRenameRule.Operation.Prefix("[site] "),
        ).proposedFilename)
        assertEquals("video.final-cut.MP4", policy.preview(
            "video.final.MP4", true, DownloadRenameRule.Operation.SuffixBeforeExtension("-cut"),
        ).proposedFilename)
        assertEquals("clip-02.mkv", policy.preview(
            "episode-01.mkv", true, DownloadRenameRule.Operation.ReplaceLiteral("episode-01", "clip-02"),
        ).proposedFilename)
    }

    @Test
    fun disabledAndUnchangedOrInapplicableRulesDoNotProposeAChange() {
        val operation = DownloadRenameRule.Operation.Prefix("new-")
        assertEquals(DownloadRenameRule.Status.DISABLED, policy.preview("video.mp4", operation = operation).status)
        assertNull(policy.preview("video.mp4", operation = operation).proposedFilename)
        assertEquals(DownloadRenameRule.Status.NOT_APPLICABLE, policy.preview(
            "video.mp4", true, DownloadRenameRule.Operation.ReplaceLiteral("missing", "x"),
        ).status)
        assertEquals(DownloadRenameRule.Status.UNCHANGED, policy.preview(
            "video.mp4", true, DownloadRenameRule.Operation.ReplaceLiteral("video", "video"),
        ).status)
    }

    @Test
    fun blankSpecialAndUnsafeSourceNamesAreSkipped() {
        listOf(
            "", "   ", ".", "..", ".hidden", "folder/file.mp4", "folder\\file.mp4", "/absolute.mp4",
            "C:\\absolute.mp4", "bad:name.mp4", "bad|name.mp4", "bad\u0001name.mp4", "trailing.",
            "trailing ", "CON.txt", "LPT1.log",
        ).forEach { name ->
            assertEquals(name, DownloadRenameRule.Status.INVALID_FILENAME,
                policy.preview(name, true, DownloadRenameRule.Operation.Prefix("x-")).status)
        }
    }

    @Test
    fun unsafeOrBlankRuleLiteralsAreRejected() {
        listOf("", "../", "a/b", "a\\b", "a:b", "a?b", "x\n").forEach { literal ->
            assertEquals(DownloadRenameRule.Status.INVALID_RULE, policy.preview(
                "video.mp4", true, DownloadRenameRule.Operation.Prefix(literal),
            ).status)
        }
    }

    @Test
    fun outputLengthIsCappedAndNeverTruncated() {
        val original = "v".repeat(150) + ".mp4"
        val preview = policy.preview(original, true, DownloadRenameRule.Operation.Prefix("x".repeat(64)))
        assertEquals(DownloadRenameRule.Status.TOO_LONG, preview.status)
        assertNull(preview.proposedFilename)
    }

    @Test
    fun applyingProposalRequiresExplicitConfirmationAndEligibleNewItem() {
        val preview = policy.preview("video.mp4", true, DownloadRenameRule.Operation.Prefix("new-"))
        assertNull(policy.confirmedFilename(preview, explicitlyConfirmed = false, eligibleNewItem = true))
        assertNull(policy.confirmedFilename(preview, explicitlyConfirmed = true, eligibleNewItem = false))
        assertEquals("new-video.mp4", policy.confirmedFilename(preview, true, true))
    }
}
