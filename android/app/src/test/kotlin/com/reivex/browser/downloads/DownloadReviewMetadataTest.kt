package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadReviewMetadataTest {
    private val originalUrl = "https://origem.test/Catalogo.apk"
    private val redirectedUrl = "https://cdn.test/object"
    private val disposition = "attachment; filename=Manual-final.pdf"

    private fun explicitName(status: Int, length: Long, range: String?, mime: String?, header: String?,
        url: String, endpoint: String = redirectedUrl, encoding: String? = null): String? =
        directReviewDispositionName(status, length, range, mime, header, url, endpoint, encoding)

    @Test fun selectedBrowserFileIsCheckedWithoutAnExplicitRefresh() {
        val target = "https://media.example/video?id=1&sig=a%2Bb"
        val plan = planDownloadReviewMetadata(" $target ", fromBrowser = true, hlsHint = false)
        assertEquals(target, plan?.url)
        assertEquals(true, plan?.headersOnly)
        assertEquals(true, planDownloadReviewMetadata("https://example.com/file.zip", true, false)?.headersOnly)
    }

    @Test fun knownPlaylistCanUseManifestMetadataButSignedDirectFilesStayLimited() {
        assertEquals(false, planDownloadReviewMetadata("https://example.com/play?sig=1", true, true)?.headersOnly)
        assertEquals(false, planDownloadReviewMetadata("https://example.com/master.m3u8?sig=1", true, false)?.headersOnly)
        assertEquals(false, planDownloadReviewMetadata("https://example.com/manifest.mpd", true, false)?.headersOnly)
        assertEquals(true, planDownloadReviewMetadata("https://example.com/download?token=abc", false, false)?.headersOnly)
        assertEquals(false, planDownloadReviewMetadata("https://example.com/file.zip", false, false)?.headersOnly)
    }

    @Test fun freshExternalOfferAutomaticallyUsesOnlyHeaders() {
        for (target in listOf("https://handoff.example/s/opaque-entry?token=one%2Btwo",
            "https://handoff.example/a.m3u8")) {
            val hls = target.endsWith(".m3u8")
            val expected = DownloadReviewMetadata(target, headersOnly = true)
            assertEquals(expected, planDownloadReviewMetadata(target, false, hls, externalReview = true))
            assertEquals(expected,
                planDownloadReviewMetadata(target, false, hls, externalReview = true, explicitRefresh = true))
        }
    }

    @Test fun editingExternalOfferCredentialsDoesNotProbeAgainWithoutRefresh() {
        val target = "https://handoff.example/opaque"
        assertNull(planDownloadReviewMetadata(target, false, false, externalReview = true, inputRevision = 1))
        assertEquals(DownloadReviewMetadata(target, headersOnly = true), planDownloadReviewMetadata(target,
            false, false, externalReview = true, explicitRefresh = true, inputRevision = 1))
    }

    @Test fun opaqueExternalOfferDoesNotLookLikePageWithoutServerEvidence() {
        val offer = "https://gateway.example/ff/r/CapTokenQk92aKz7sXd91ljP2"
        assertFalse(reviewShouldShowPageWarning(offer, externalReview = true, metadata = null))
        assertTrue(reviewShouldShowPageWarning(offer, externalReview = true,
            metadata = DownloadSizeProbe.Result(null, false, "headers-only", mime = "text/html",
                responsePage = true)))
        assertFalse(reviewShouldShowPageWarning("https://cdn.example/video.mp4", externalReview = false,
            metadata = DownloadSizeProbe.Result(8192, true, "headers-only", mime = "video/mp4")))
        assertTrue(reviewShouldShowPageWarning("https://site.example/watch/episode", false, null))
    }

    @Test fun onlySuccessfulNonAttachmentHtmlIsEvidenceOfPage() {
        assertTrue(isExternalReviewPageResponse(200, "text/html; charset=UTF-8", null))
        assertFalse(isExternalReviewPageResponse(405, "text/html", null))
        assertFalse(isExternalReviewPageResponse(403, "text/html", null))
        assertFalse(isExternalReviewPageResponse(200, "text/html", "attachment; filename=Page.html"))
    }

    @Test fun invalidOrCredentialEmbeddedUrlNeverStartsAProbe() {
        for (url in listOf("", "copy link here", "content://local/video", "https://u:p@example.com/video")) {
            assertNull(planDownloadReviewMetadata(url, true, false))
        }
    }

    @Test fun explicitResponseNameChangesFolderUsingTheOriginalHost() {
        val plan = checkNotNull(planDownloadReviewMetadata(originalUrl, fromBrowser = false, hlsHint = false))
        assertTrue(plan.headersOnly)
        val preliminary = DownloadIdentity.suggestedName("", plan.url, "")
        assertEquals("Catalogo.apk", preliminary)
        val responseName = DownloadResourceIdentity.resolvedName(disposition, redirectedUrl, plan.url, "application/pdf")
        val explicitName = explicitName(200, 8192, null, "application/pdf", disposition, plan.url)
        val accepted = suggestedDownloadReviewName(preliminary, responseName, explicitName, canSuggestName = true)
        assertEquals("Manual-final.pdf", accepted)
        assertEquals(responseName, accepted)

        fun rule(id: String, host: String, extension: String) = DownloadFolderRules.Entry(
            DownloadDestinationRulePolicy.Rule(id, host, extension,
                destination = DownloadDestinationRulePolicy.Destination(id, DownloadDestinationRulePolicy.DestinationKind.SAF_TREE)),
            "synthetic-$id",
        )
        val rules = listOf(
            rule("cdn", "cdn.test", "pdf"), rule("apps", "origem.test", "apk"), rule("docs", "origem.test", "pdf"),
        )
        val folders = DownloadFolderRules.Snapshot(rules, rules.map { it.tree }.toSet())
        assertEquals("synthetic-apps", folders.suggest(plan.url, preliminary, 8192))
        assertEquals("synthetic-docs", folders.suggest(plan.url, accepted, 8192))
    }

    @Test fun onlyExplicitSafeNamesFromDirectResponsesCanOverrideADifferentStem() {
        val signedUrl = "$originalUrl?response-content-disposition=attachment%3B%20filename%3DManual-final.pdf"
        val rejected = listOf(
            explicitName(200, 8192, null, "application/pdf", null, signedUrl),
            explicitName(405, 8192, null, "application/pdf", disposition, originalUrl),
            explicitName(200, 8192, null, "text/html; charset=utf-8", disposition, originalUrl),
            explicitName(200, 8192, null, "application/xhtml+xml", disposition, originalUrl),
            explicitName(200, 8192, null, "application/vnd.apple.mpegurl", disposition, originalUrl),
            explicitName(200, 8192, null, "application/pdf", disposition, "https://origem.test/list.mpd"),
            explicitName(206, 1, "bytes 1-1/8192", "application/pdf", disposition, originalUrl),
            explicitName(206, 2, "bytes 0-0/8192", "application/pdf", disposition, originalUrl),
            explicitName(200, 8192, null, "application/pdf", "attachment; filename=download.bin", originalUrl),
            explicitName(200, 8192, null, "application/pdf", disposition, originalUrl, "https://cdn.test/list.M3U8?x=1"),
            explicitName(200, 8192, null, "application/pdf", disposition, originalUrl, "https://cdn.test/list.mpd"),
            explicitName(200, 8192, null, "application/pdf", disposition, originalUrl, encoding = "gzip"),
        )
        for (explicitName in rejected) {
            assertNull(explicitName)
            assertEquals("Catalogo.apk", suggestedDownloadReviewName(
                "Catalogo.apk", "Manual-final.pdf", explicitName, canSuggestName = true,
            ))
        }
        assertEquals("Catalogo.pdf", suggestedDownloadReviewName(
            "Catalogo.apk", "Catalogo.pdf", null, canSuggestName = true,
        ))
    }

    @Test fun explicitNameUsesSanitizedFilenameStarEvenWhenSizeIsUnknown() {
        val header = "attachment; filename=Fallback.pdf; filename*=UTF-8''Pasta%2FManual%20final.pdf"
        assertEquals("Pasta Manual final.pdf",
            explicitName(200, -1, null, "application/pdf", header, originalUrl))
        assertEquals("Manual-final.pdf",
            explicitName(206, 1, "bytes 0-0/8192", "application/pdf", disposition, originalUrl, encoding = "IDENTITY"))
    }

    @Test fun explicitNamePreservesUserAndEpisodeChoices() {
        val explicitName = explicitName(200, 8192, null, "application/pdf", disposition, originalUrl)
        assertEquals("download.apk", suggestedDownloadReviewName(
            "download.apk", "Manual-final.pdf", explicitName, canSuggestName = false,
        ))
        assertEquals("Série - Episódio 2.mp4", suggestedDownloadReviewName(
            "Série - Episódio 2.mp4", "Manual-final.pdf", explicitName, canSuggestName = true,
        ))
    }

    @Test fun rejectedHeadersCannotWinEvenWithAMatchingStem() {
        val matchingStem = "attachment; filename=Catalogo.pdf"
        for ((status, type) in listOf(405 to "application/pdf", 200 to "text/html", 200 to "application/xhtml+xml")) {
            val response = DownloadSizeProbe.directHeadersResult(originalUrl, redirectedUrl, status, 100,
                null, type, matchingStem, null, boundedS3Range = false)
            assertNull(response.directDispositionName)
            assertEquals("Catalogo.apk", suggestedDownloadReviewName(
                "Catalogo.apk", response.name, response.directDispositionName, canSuggestName = true,
            ))
        }
        val fallback = DownloadSizeProbe.directHeadersResult("https://origem.test/Catalogo", redirectedUrl,
            405, -1, null, "application/pdf", matchingStem, null, boundedS3Range = false)
        assertEquals("head-not-supported", fallback.source)
        assertEquals("Catalogo.pdf", fallback.name)
    }

    @Test fun aNewAttemptDropsTheOldDirectNameWhileKeepingAnyUserChoice() {
        val prior = DirectDownloadReviewName("Catalogo.apk", "Manual-final.pdf")
        val provisional = prior.restore(prior.accepted, userChoseName = false)
        val failed = DownloadSizeProbe.directHeadersResult(originalUrl, redirectedUrl, 200, 100,
            null, "text/html", disposition, null, boundedS3Range = false)
        assertEquals("Catalogo.apk", suggestedDownloadReviewName(
            provisional, failed.name, failed.directDispositionName, canSuggestName = true,
        ))
        assertEquals("Manual-final.pdf", prior.restore(prior.accepted, userChoseName = true))
        assertEquals("Nome escolhido.pdf", prior.restore("Nome escolhido.pdf", userChoseName = true))
    }

    @Test fun anEditedDirectUrlInvalidatesItsSuggestedNameWhenCredentialsChange() {
        val initialPlaylist = "https://origem.test/playlist.m3u8"
        assertTrue(hlsHintAppliesToReviewUrl(true, initialPlaylist, initialPlaylist))
        val activeHint = hlsHintAppliesToReviewUrl(true, originalUrl, initialPlaylist)
        assertFalse(activeHint)
        assertTrue(checkNotNull(planDownloadReviewMetadata(originalUrl, false, activeHint)).headersOnly)
        val response = DownloadSizeProbe.directHeadersResult(originalUrl, redirectedUrl, 200, 8192,
            null, "application/pdf", disposition, null, boundedS3Range = false)
        val provisional = "Catalogo.apk"
        val accepted = suggestedDownloadReviewName(provisional, response.name, response.directDispositionName, true)
        assertEquals("Manual-final.pdf", accepted)
        val displayed = DisplayedDownloadReview(accepted, "", null, suggestedByRule = false)
        val restoredAfterHeaderEdit = DirectDownloadReviewName(provisional, accepted)
            .restore(accepted, userChoseName = false)
        assertEquals(provisional, restoredAfterHeaderEdit)
        assertEquals(DisplayedDownloadReview.Confirmation.NAME_CHANGED,
            displayed.confirm(restoredAfterHeaderEdit, "", currentSuggestedByRule = false))
    }

    @Test fun metadataFromTheOriginalSessionCannotSelectAFolderAfterCredentialsChange() {
        val path = "https://origem.test/Manual.pdf"
        val size = DownloadSizeProbe.Result(8192, true, "webview-content-length", directDispositionName = null)
        val rule = DownloadFolderRules.Entry(DownloadDestinationRulePolicy.Rule("large", "origem.test", "pdf",
            minimumBytes = 4096,
            destination = DownloadDestinationRulePolicy.Destination("large", DownloadDestinationRulePolicy.DestinationKind.SAF_TREE)),
            "content://test/tree/large")
        val folders = DownloadFolderRules.Snapshot(listOf(rule), setOf(rule.tree))
        assertEquals(rule.tree, folders.suggest(path, "Manual.pdf", initialDownloadReviewSize(size, 0)?.bytes))
        assertNull(folders.suggest(path, "Manual.pdf", initialDownloadReviewSize(size, 1)?.bytes))
    }

    @Test fun onlyTheNameAndDestinationOnTheDisplayedReviewCanBeConfirmed() {
        val apps = "content://test/tree/apps"
        val docs = "content://test/tree/docs"
        val oldLabel = DownloadReviewFolderLabel(apps, "Aplicativos")
        val old = DisplayedDownloadReview("Catalogo.apk", apps, oldLabel, suggestedByRule = true)
        val changed = DisplayedDownloadReview("Manual-final.pdf", docs, oldLabel, suggestedByRule = true)
        val newLabel = DownloadReviewFolderLabel(docs, "Documentos")
        val ready = changed.copy(folderLabel = newLabel)
        assertEquals(DisplayedDownloadReview.Confirmation.DESTINATION_CHANGED, old.confirm(ready.name, docs, true))
        assertEquals(DisplayedDownloadReview.Confirmation.NAME_CHANGED, old.confirm(ready.name, apps, true))
        assertNull(changed.resolvedLabel)
        assertEquals(DisplayedDownloadReview.Confirmation.FOLDER_UNIDENTIFIED, changed.confirm(changed.name, docs, true))
        assertEquals(DisplayedDownloadReview.Confirmation.READY, ready.confirm(ready.name, docs, true))
    }

    @Test fun aSelectedFolderCanBeConfirmedWithoutWaitingForALabel() {
        val manual = "content://test/tree/manual"
        val pending = DisplayedDownloadReview("Escolhido.pdf", manual, null, suggestedByRule = false)
        val selected = pending.copy(folderLabel = DownloadReviewFolderLabel(manual, "Minha pasta"))
        for (label in listOf(null, DownloadReviewFolderLabel(manual, null), DownloadReviewFolderLabel(manual, " "))) {
            val review = pending.copy(folderLabel = label)
            assertTrue(review.usesUnlabeledDestination)
            assertTrue(review.canConfirm)
            assertEquals(DisplayedDownloadReview.Confirmation.READY, review.confirm(review.name, manual, false))
            assertEquals(DisplayedDownloadReview.Confirmation.DESTINATION_CHANGED,
                review.confirm(review.name, "content://test/tree/other", false))
        }
        assertFalse(selected.usesUnlabeledDestination)
        assertEquals(DisplayedDownloadReview.Confirmation.READY, selected.confirm(selected.name, manual, false))
    }

    @Test fun aPendingRuleFolderRequiresIdentificationAndTheAppDefaultDoesNot() {
        val rule = DisplayedDownloadReview("Escolhido.pdf", "content://test/tree/rule", null, suggestedByRule = true)
        val failed = rule.copy(folderLabel = DownloadReviewFolderLabel(rule.destination, null))
        val default = rule.copy(destination = "", suggestedByRule = false)
        assertFalse(rule.canConfirm)
        assertFalse(rule.usesUnlabeledDestination)
        assertFalse(rule.folderLookupFailed)
        assertEquals(DisplayedDownloadReview.Confirmation.FOLDER_UNIDENTIFIED,
            rule.confirm(rule.name, rule.destination, true))
        assertTrue(failed.folderLookupFailed)
        assertFalse(failed.canConfirm)
        assertEquals(DisplayedDownloadReview.Confirmation.DESTINATION_CHANGED,
            rule.copy(suggestedByRule = false).confirm(rule.name, rule.destination, true))
        assertEquals(DisplayedDownloadReview.Confirmation.DESTINATION_CHANGED, rule.confirm(rule.name, "", false))
        assertFalse(default.usesUnlabeledDestination)
        assertEquals(DisplayedDownloadReview.Confirmation.READY, default.confirm(default.name, "", false))
    }
    @Test fun oneLetterCdnFilenameCanBeReplacedByTrustedMediaMetadata() {
        assertTrue(DownloadIdentity.isGenericMediaName("v"))
        assertTrue(DownloadIdentity.isGenericMediaName("v.mp4"))
        assertEquals("v.mp4", suggestedDownloadReviewName("v", "v.mp4", null, true))
        assertEquals("v", suggestedDownloadReviewName("v", "v.bin", null, true))
        assertEquals("Anime Title Episódio 01.mp4", suggestedDownloadReviewName(
            "v", "Anime Title Episódio 01.mp4", null, canSuggestName = true,
        ))
        assertEquals("v", suggestedDownloadReviewName(
            "v", "Anime Title Episódio 01.mp4", null, canSuggestName = false,
        ))
    }

    @Test fun freeSpaceIsHiddenWhenTheSelectedDestinationIsNotTheDefaultVolume() {
        assertEquals(8_000_000_000L, downloadReviewAvailableBytes(8_000_000_000L, ""))
        assertNull(downloadReviewAvailableBytes(8_000_000_000L, "content://provider/tree/sd-card"))
        assertNull(downloadReviewAvailableBytes(null, ""))
        assertNull(downloadReviewAvailableBytes(-1L, ""))
    }

}
