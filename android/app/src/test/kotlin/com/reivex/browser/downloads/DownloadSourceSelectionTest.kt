package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadSourceSelectionTest {
    @Test fun androidViewResourceBeatsAnAlternativeFilenameAndOwnsTheSuppliedHeaders() {
        val view = "https://handoff.example/opaque%2Bentry"
        val alternate = "https://alternate.example/label.mp4"
        val chosen = DownloadSourceSelection.incoming(listOf(alternate), listOf(view), view)
        assertEquals(listOf(view, alternate), chosen.map { it.url })
        val provided = mapOf("User-Agent" to "MediaSender-Test", "X-Session" to "test-value")
        assertEquals(provided, DownloadSourceSelection.scopedIncomingHeaders(provided, view, chosen.first().url))
        assertEquals(emptyMap<String,String>(), DownloadSourceSelection.scopedIncomingHeaders(provided, view, alternate))
        assertEquals(emptyMap<String,String>(), DownloadSourceSelection.scopedIncomingHeaders(provided, null, alternate))
        assertEquals(alternate, DownloadSourceSelection.incoming(listOf(alternate), listOf(view), null).first().url)
    }

    @Test fun directSharedLinkWinsAgainstGatewayEvenIfGatewayComesFirst() {
        val text="Player: https://frost.example/watch/ep01\n"+
            "Arquivo: https://cdn.example/episode-01.mp4?token=abc123"
        val results=DownloadSourceSelection.choose(listOf(text))
        assertEquals(2,results.size)
        assertEquals("https://cdn.example/episode-01.mp4?token=abc123",results.first().url)
        assertEquals(DownloadSourceSelection.Kind.DIRECT_FILE,results.first().kind)
        assertEquals(DownloadSourceSelection.Kind.PAGE_OR_GATEWAY,results.last().kind)
    }

    @Test fun extractedDirectMediaFromExplicitShareFieldsWinsOverPage() {
        val results=DownloadSourceSelection.choose(
            texts=listOf("https://player.example/episode/1"),
            explicitUrls=listOf("https://media.example/series/ep1.mkv?signature=abc")
        )
        assertEquals("https://media.example/series/ep1.mkv?signature=abc",results.first().url)
    }

    @Test fun nestedUserProvidedMediaUrlIsOfferedUnchanged() {
        val wrapper="https://player.example/download?url=https%3A%2F%2Fcdn.example%2Fep.mp4%3Fsign%3Da%252Bb"
        val found=DownloadSourceSelection.choose(listOf(wrapper))
        assertEquals("https://cdn.example/ep.mp4?sign=a%2Bb",found.first().url)
        assertEquals(2,found.size)
    }

    @Test fun signedOpaqueCDNIsPossibleMediaNotAutomaticallyPage() {
        assertEquals(DownloadSourceSelection.Kind.POSSIBLE_MEDIA,
            DownloadSourceSelection.kind("https://cdn.example/resources/ab12cd?sign=abc"))
        assertFalse(DownloadSourceSelection.clearlyPage(
            "https://cdn.example/resources/ab12cd"))
    }

    @Test fun knownPlayersAndHtmlRemainPages() {
        assertTrue(DownloadSourceSelection.clearlyPage(
            "https://frost.example/watch/episode-1"))
        assertTrue(DownloadSourceSelection.clearlyPage(
            "https://frost.example/index.html"))
        assertFalse(DownloadSourceSelection.clearlyPage(
            "https://cdn.example/resources/ep.mp4"))
    }

    @Test fun rejectsNonHttpAndCredentialUrlsAndPreservesSignedQuery() {
        val results=DownloadSourceSelection.choose(listOf(
            "javascript:alert(1) https://user:secret@cdn.example/ep.mp4 "+
            "https://cdn.example/ep.mp4?X-Amz-Signature=a%2Bb%3D"
        ))
        assertEquals(1,results.size)
        assertEquals("https://cdn.example/ep.mp4?X-Amz-Signature=a%2Bb%3D",
            results.first().url)
    }

    @Test fun ordinaryFilesRankBeforeGatewayAndNeverUseTheVideoLabel() {
        val samples = listOf("program.apk", "program.apkm", "program.apks", "program.xapk", "book.epub",
            "report.docx", "picture.webp", "image.gif", "audio.flac", "sound.ogg", "bundle.7z", "data.json")
        for (file in samples) {
            val url = "https://cdn.example/watch/files/$file?sign=A%2BB"
            val result = DownloadSourceSelection.choose(listOf("https://example.test/episode/1 $url")).first()
            assertEquals(url, result.url)
            assertEquals(DownloadSourceSelection.Kind.ORDINARY_FILE, result.kind)
            assertEquals("Arquivo direto", result.label)
            assertFalse(DownloadSourceSelection.clearlyPage(url))
        }
    }

    @Test fun neverInventsDirectLinkWhenOnlyIntermediateExists() {
        val only=DownloadSourceSelection.choose(listOf(
            "Veja o player: https://frost.example/player/episode-1"))
        assertEquals(1,only.size)
        assertEquals(DownloadSourceSelection.Kind.PAGE_OR_GATEWAY,only.first().kind)
    }
}
