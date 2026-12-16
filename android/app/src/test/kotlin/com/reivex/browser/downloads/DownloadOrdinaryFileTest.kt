package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
class DownloadOrdinaryFileTest {
    private val githubPage="GitHub - recloudstream/cloudstream: Android App for streaming and downloading media"
    private val apkUrl="https://github.com/recloudstream/cloudstream/releases/download/v1/CloudStream.apk"
    private val zipHeader=byteArrayOf(0x50,0x4b,0x03,0x04)+ByteArray(512)
    private val pdfHeader="%PDF-1.7\n".toByteArray()+ByteArray(512)

    @Test fun githubApkIsNotConsideredAStreamingVideo() {
        assertFalse(DownloadFileKind.isVideoDownload(
            apkUrl,null,"application/vnd.android.package-archive",false))
        assertFalse(DownloadFileKind.isVideoDownload(
            apkUrl,null,"application/octet-stream",false))
        assertFalse(DownloadFileKind.isVideoDownload(
            "https://example.com/download?id=42",
            "attachment; filename=\"cloudstream.apk\"","application/octet-stream",false))
        assertEquals("CloudStream.apk",DownloadResourceIdentity.bestName(
            null,apkUrl,"application/octet-stream"))
        assertEquals("CloudStream.apk",DownloadResourceIdentity.bestName(
            null,"https://downloads.example/CloudStream",
            "application/vnd.android.package-archive"))
        assertEquals("manual.pdf",DownloadResourceIdentity.bestName(
            null,"https://downloads.example/manual","application/pdf"))
        assertEquals("archive.zip",DownloadResourceIdentity.bestName(
            null,"https://downloads.example/archive","application/zip"))
        assertEquals("CloudStream.apk",DownloadIdentity.suggestedName(
            githubPage,apkUrl,"CloudStream.apk"))
    }

    @Test fun opaqueRedirectWithKnownArchiveMimeGetsReplaceableFilename() {
        val redirected="https://cdn.example/objects/8fe665d3e6f704da38443162bcd2a408"
        val provisional=DownloadResourceIdentity.bestName(
            null,redirected,"application/vnd.android.package-archive")
        assertEquals("download.apk",provisional)
        assertTrue(DownloadIdentity.isGenericMediaName(provisional!!))
        assertFalse(DownloadFileKind.isVideoDownload(
            redirected,null,"application/vnd.android.package-archive",false))

        // A later response name (including GitHub's signed redirect query
        // equivalent) replaces the provisional stem without exposing a token.
        assertEquals("CandyBrowser-v0.49.0-arm64-v8a-release.apk",
            DownloadResourceIdentity.bestName(
                "attachment; filename*=UTF-8''CandyBrowser-v0.49.0-arm64-v8a-release.apk",
                redirected,"application/vnd.android.package-archive"))
        assertEquals("CandyBrowser-v0.49.0-arm64-v8a-release.apk",
            DownloadResourceIdentity.bestName(null,
                "$redirected?response-content-disposition=attachment%3B%20filename%3DCandyBrowser-v0.49.0-arm64-v8a-release.apk",
                "application/vnd.android.package-archive"))
    }

    @Test fun mimeFallbackDoesNotInventFilesForPagesOrUnknownBinary() {
        val opaque="https://cdn.example/objects/8fe665d3e6f704da38443162bcd2a408"
        assertNull(DownloadResourceIdentity.bestName(null,opaque,"application/octet-stream"))
        assertNull(DownloadResourceIdentity.bestName(null,opaque,"text/html"))
        assertFalse(BrowserDownloadTargetPolicy.allows(
            "https://github.com/project/releases/latest", "text/html", responseObserved = true))
    }

    @Test fun longVersionedGitHubApkIsNeitherOpaqueNorVideoAndCanStartBeforeSize() {
        val name = "CandyBrowser-v0.49.0-systemwebview-release.apk"
        val source = "https://github.com/sk2andy/candy-browser/releases/download/v0.49.0/$name"
        val cdn = "https://release-assets.githubusercontent.com/github-production-release-asset/123/445912df-e4dc-417c-a640-864366f7b514"
        assertFalse(DownloadResourceIdentity.opaque(name))
        assertEquals(name, DownloadIdentity.suggestedName("Candy Browser releases", source, "download.bin"))
        assertEquals(name, DownloadResourceIdentity.resolvedName(null, cdn, source, "application/octet-stream"))
        assertEquals(name, DownloadResourceIdentity.resolvedName(null, cdn, source, "application/vnd.android.package-archive"))
        assertEquals(name, DownloadResourceIdentity.bestName("attachment; filename=$name", cdn, "application/octet-stream"))
        assertEquals("package.apk", DownloadResourceIdentity.bestName(
            "attachment; filename=package.bin", cdn, "application/vnd.android.package-archive"))
        assertFalse(DownloadFileKind.isVideoDownload(source, null, "application/octet-stream", true))
        assertTrue(directReviewMayStartWithoutSize(source))
        assertTrue(planDownloadReviewMetadata(source, fromBrowser = false, hlsHint = false)!!.headersOnly)
        assertFalse(directReviewMayStartWithoutSize("https://github.com/sk2andy/candy-browser/releases"))
        assertFalse(directReviewMayStartWithoutSize("https://cdn.example/index.m3u8"))
        assertFalse(directReviewMayStartWithoutSize("https://cdn.example/watch?filename=$name"))
    }

    @Test fun mediaPageCannotOverrideNonVideoExtension() {
        assertEquals("CloudStream.apk",DownloadIdentity.capturedFileName(
            githubPage,apkUrl,"application/vnd.android.package-archive"))
        assertEquals("manual.pdf",DownloadIdentity.capturedFileName(
            "Documentation","https://example.com/manual.pdf","application/pdf"))
        assertEquals("files.zip",DownloadIdentity.capturedFileName(
            "Project archive","https://example.com/files.zip","application/zip"))
        assertEquals("releases.zip",DownloadIdentity.suggestedName(
            "Project on GitHub","https://example.com/releases.zip","releases.zip"))
        assertEquals("guide.pdf",DownloadResourceIdentity.bestName(
            "attachment; filename=\"guide.pdf\"",
            "https://example.com/fetch","video/mp4"))
    }

    @Test fun recoverMislabeledApkButNeverGuessApkFromZipBytesAlone() {
        assertEquals("CloudStream.apk",DownloadFileKind.recoveredName(
            "GitHub - recloudstream cloudstream.mp4","CloudStream.apk",
            "application/octet-stream",zipHeader))
        assertEquals("CloudStream.zip",DownloadFileKind.recoveredName(
            "CloudStream.mp4",null,"application/octet-stream",zipHeader))
        assertEquals("CloudStream.apk",DownloadFileKind.recoveredName(
            "CloudStream.mp4",null,"application/vnd.android.package-archive",zipHeader))
        assertNull(DownloadFileKind.recoveredName(
            "CloudStream.apk","CloudStream.apk",null,zipHeader))
    }

    @Test fun recoverMislabeledPdfAndOtherNonVideoFiles() {
        assertEquals("Document.pdf",DownloadFileKind.recoveredName(
            "Document.mp4",null,"application/octet-stream",pdfHeader))
        assertEquals("Document.pdf",DownloadFileKind.recoveredName(
            "Document.bin",null,"application/pdf",pdfHeader))
        assertNull(DownloadFileKind.recoveredName(
            "Video.mp4","Project.apk","application/vnd.android.package-archive",
            byteArrayOf(0,0,0,24)+"ftypisom".toByteArray()))
    }

    @Test fun signaturesCoverArchivesImagesAndAudioWithoutGuessingContainerSubtype() {
        fun bytes(vararg values:Int)=values.map(Int::toByte).toByteArray()
        val zip=DownloadFileKind.signature(bytes(0x50,0x4b,0x03,0x04))!!
        assertEquals("zip",zip.extension)
        assertEquals(DownloadFileKind.SignatureKind.ARCHIVE,zip.kind)
        assertNotEquals("apk",zip.extension)
        assertEquals("rar",DownloadFileKind.signature(bytes(0x52,0x61,0x72,0x21,0x1a,0x07,0x01,0x00))?.extension)
        assertEquals("7z",DownloadFileKind.signature(bytes(0x37,0x7a,0xbc,0xaf,0x27,0x1c))?.extension)
        assertEquals("webp",DownloadFileKind.signature("RIFF0000WEBP".toByteArray())?.extension)
        assertEquals("flac",DownloadFileKind.signature("fLaC".toByteArray())?.extension)
        assertEquals("wav",DownloadFileKind.signature("RIFF0000WAVE".toByteArray())?.extension)
        assertEquals("mp3",DownloadFileKind.signature(
            byteArrayOf(0x49,0x44,0x33,0x04,0x00,0x00,0x00,0x00,0x00,0x00))?.extension)

        val mp4=DownloadFileKind.signature(bytes(0x00,0x00,0x00,0x18)+"ftypisom".toByteArray())!!
        val ebml=DownloadFileKind.signature(bytes(0x1a,0x45,0xdf,0xa3))!!
        val ogg=DownloadFileKind.signature("OggS".toByteArray())!!
        for(ambiguous in listOf(mp4,ebml,ogg)) {
            assertNull(ambiguous.extension)
            assertEquals(DownloadFileKind.SignatureKind.AMBIGUOUS_CONTAINER,ambiguous.kind)
        }
    }

    @Test fun doesNotAppendMimeExtensionToExistingNameAndPreservesExplicitDuplicates() {
        assertEquals("installer.apk.apk",DownloadResourceIdentity.bestName(
            "attachment; filename=installer.apk.apk","https://cdn.example/object","application/octet-stream"))
        assertEquals("installer.apk",DownloadResourceIdentity.bestName(
            "attachment; filename=installer.apk","https://cdn.example/object","application/vnd.android.package-archive"))
        assertEquals("package.apk",DownloadResourceIdentity.bestName(
            "attachment; filename=package.bin","https://cdn.example/object","application/vnd.android.package-archive"))
        assertEquals("archive.zip",DownloadResourceIdentity.bestName(
            "attachment; filename=archive.zip","https://cdn.example/object","application/vnd.android.package-archive"))
    }

    @Test fun directBrowserOffersKeepNamesInsteadOfBorrowingPageTitles() {
        val page="Solo Leveling - Episódio 01"
        assertEquals("recording.avi",DownloadIdentity.browserOfferName(page,
            "https://source.test/recording.avi",null,"video/x-msvideo",false))
        assertEquals("Manual final.docx",DownloadIdentity.browserOfferName(page,
            "https://source.test/contents","attachment; filename*=UTF-8''Manual%20final.docx",
            "application/octet-stream",false))
        assertEquals("download",DownloadIdentity.browserOfferName(page,
            "https://cdn.test/object/8fe665d3e6f704da38443162bcd2a408",null,"application/octet-stream",false))
        assertEquals("Solo Leveling - Episódio 01.mp4",DownloadIdentity.browserOfferName(page,
            "https://cdn.test/video.mp4",null,"video/mp4",true))
    }

    @Test fun keepActualVideoFlowsIntact() {
        val page="Solo Leveling - Episódio 01"
        val videoUrl="https://cdn.example/solo.mp4"
        assertTrue(DownloadFileKind.isVideoDownload(videoUrl,null,"video/mp4",false))
        assertTrue(DownloadFileKind.isVideoDownload(
            "https://cdn.example/index.m3u8",null,
            "application/vnd.apple.mpegurl",false))
        assertEquals("Solo Leveling - Episódio 01.mp4",
            DownloadIdentity.capturedFileName(page,videoUrl,"video/mp4"))
        assertEquals("Solo Leveling - Episódio 01.mp4",
            DownloadIdentity.suggestedName(page,"https://cdn.example/index.m3u8","index.m3u8"))
    }

    @Test fun directOpaqueVideoUsesEpisodeTitleButNamedFilesKeepTheirServerName() {
        val page="Star Wars: Visions Presents – The Ninth Jedi Dublado 01"
        val opaque="https://rr1---sn-example.googlevideo.com/videoplayback?id=opaque"
        assertEquals("Star Wars: Visions Presents – The Ninth Jedi Dublado Episódio 1.mp4",
            DownloadIdentity.browserOfferName(page,opaque,null,"video/mp4",false))
        assertEquals("one-piece-heroines-dublado.mp4",DownloadIdentity.browserOfferName(
            "one-piece-heroines-dublado","https://cdn.example/video.mp4",null,"video/mp4",false))
        assertEquals("recording.avi",DownloadIdentity.browserOfferName(page,
            "https://source.test/recording.avi",null,"video/x-msvideo",false))
        assertEquals("manual.pdf",DownloadIdentity.browserOfferName(page,
            "https://cdn.example/object?id=pdf", "attachment; filename=manual.pdf","application/pdf",false))
    }

    @Test fun unknownGenericDownloadMustNotBecomeGithubMp4() {
        assertFalse(DownloadFileKind.isVideoDownload(
            "https://github.com/some/project/releases/download/v1/opaque-token",
            null,"application/octet-stream",false))
        assertEquals("download",DownloadIdentity.suggestedName(
            githubPage,"https://example.com/a/0123456789abcdef0123456789abcdef",
            "download.bin"))
    }
}
