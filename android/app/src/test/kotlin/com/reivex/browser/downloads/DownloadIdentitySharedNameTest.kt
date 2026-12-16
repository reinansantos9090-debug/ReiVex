package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DownloadIdentitySharedNameTest {
    @Test fun nuvioSharedEpisodeTitleOverridesGenericManifestName() {
        assertEquals("Solo Leveling - Episódio 01.mp4",DownloadIdentity.suggestedName(
            "Solo Leveling - Episódio 1",
            "https://cdn.example/streams/solo-leveling/index.m3u8", "index.m3u8"))
    }

    @Test fun namedVideoIsNeverOverwrittenByCdnTitle() {
        assertEquals("Black Clover Episódio 03.mkv",DownloadIdentity.suggestedName(
            "Solo Leveling - Episódio 1",
            "https://cdn.example/index.m3u8", "Black Clover Episódio 03.mkv"))
    }

    @Test fun unknownEpisodeNumberIsNotInvented() {
        // Series name is useful even without a known episode number.
        assertEquals("Solo Leveling.mp4",DownloadIdentity.suggestedName(
            "Solo Leveling",
            "https://cdn.example/index.m3u8", "index.m3u8"))
        assertTrue(DownloadIdentity.isGenericMediaName("videoplayback.bin.mp4"))
        assertTrue(DownloadIdentity.isGenericMediaName("index.avi"))
    }
    @Test fun sharedAnimeTitleReplacesCdnTokenEverywhereBeforeEnqueue() {
        val token="v1.zW4qkAXt-NJKrGdCHKFzzfPFHquCg123K6aN6a9yNsAQdiftVMcDuJWCIAr.mp4"
        assertEquals("Hanaori-san Still Wants to Fight in the Next Life.mp4",
            DownloadIdentity.suggestedName("Hanaori-san Still Wants to Fight in the Next Life",
                "https://cdn.example/$token",token))
    }
    @Test fun genericVFilenameCanUseAnExplicitEpisodeInItsReferrer() {
        assertEquals("Solo Leveling Episódio 01.mp4",DownloadIdentity.suggestedName(
            "", "https://cdn.example/v", "v",
            "https://site.example/series/solo-leveling/episode/1",
        ))
    }

    @Test fun genericPlayerPageTitleDoesNotReplaceTheResourceIdentity() {
        assertTrue(DownloadIdentity.isGenericMediaName("Player"))
        assertEquals("v.mp4",DownloadIdentity.capturedFileName(
            "Player - Animes Online", "https://cdn.example/v", "video/mp4"))
    }

    @Test fun numberedDubbedPageKeepsEpisodeInSavedFilename() {
        val title=DownloadIdentity.episodeTitleFromPage("One Piece Dublado 005 - Animes Online", "https://site.example/1234/")
        assertEquals("One Piece Dublado Episódio 5",title)
        assertEquals("One Piece Dublado Episódio 5.mp4",
            DownloadIdentity.capturedFileName(title,"https://cdn.example/video.mp4","video/mp4"))
        assertFalse(DownloadIdentity.episodeTitleFromPage("86","https://site.example/86").contains("Episódio"))
    }

    @Test fun emDashInsideEpisodeTitleIsPreservedAndSiteSuffixAloneIsRemoved() {
        val pageTitle="Star Wars: Visions Presents – The Ninth Jedi Dublado 01 - Animesonline.io"
        val expected="Star Wars: Visions Presents – The Ninth Jedi Dublado Episódio 1"
        assertEquals(expected,DownloadIdentity.episodeTitleFromPage(
            pageTitle,"https://animesonline.io/62453/"))
        assertEquals("$expected.mp4",DownloadIdentity.capturedFileName(
            pageTitle,"https://rr1---sn-example.googlevideo.com/videoplayback?id=opaque","video/mp4"))
        assertEquals("",DownloadIdentity.episodeTitleFromPage(
            "Animesonline.io","https://animesonline.io/"))
    }
}
