package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class AdaptiveStreamAssemblyTest {
    @Test fun argumentsCopyEveryAvsStreamAndRequireExternalTracks() {
        val inputs = listOf(
            StreamMuxInput("/local/video", LocalStreamDemuxer.MP4, StreamTrackType.VIDEO),
            StreamMuxInput("/local/audio", LocalStreamDemuxer.AAC, StreamTrackType.AUDIO,
                language = "pt", title = "Português", defaultTrack = true),
            StreamMuxInput("/local/text", LocalStreamDemuxer.WEBVTT, StreamTrackType.SUBTITLE),
        )
        val counts = listOf(mapOf(StreamTrackType.VIDEO to 1, StreamTrackType.AUDIO to 1),
            mapOf(StreamTrackType.AUDIO to 1), mapOf(StreamTrackType.SUBTITLE to 1))
        val args = StreamRemuxArguments.build(inputs, "/local/output", StreamOutputFormat.MKV, counts).toList()
        fun values(option: String) = args.zipWithNext().filter { it.first == option }.map { it.second }
        assertEquals(listOf("0:v", "0:a?", "0:s?", "1:a", "2:s"), values("-map"))
        assertEquals(listOf("copy"), values("-c"))
        assertEquals(listOf("mov", "aac", "webvtt", "matroska"), values("-f"))
        assertEquals(listOf("file", "file", "file"), values("-protocol_whitelist"))
        assertTrue(args.containsAll(listOf("-abort_on", "empty_output_stream", "-copyts")))
        assertTrue(args.containsAll(listOf("-metadata:s:a:1", "language=por", "title=Português",
            "-disposition:a:1", "+default")))
        assertEquals("mp4", StreamOutputFormat.MP4.muxer)
        assertEquals("video/x-matroska", StreamOutputFormat.MKV.mime)
    }

    @Test fun onlyPlainWebVttMayUseTheMp4TextCodec() {
        val cue = "WEBVTT\n\n00:00.200 --> 00:01.200\nLegenda de teste"
        assertTrue(plainlyTimedWebVtt(cue))
        assertFalse(plainlyTimedWebVtt(cue + " <b>estilo</b>"))
        assertFalse(plainlyTimedWebVtt(cue.replace("01.200", "01.200 align:start")))
        assertFalse(plainlyTimedWebVtt(cue.replace("WEBVTT", "WEBVTT\nX-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:90000")))
        val inputs = listOf(StreamMuxInput("/local/video"),StreamMuxInput(
            "/local/text",LocalStreamDemuxer.WEBVTT,StreamTrackType.SUBTITLE))
        val mp4=StreamRemuxArguments.build(inputs,"/local/video.mp4",StreamOutputFormat.MP4,
            simpleWebVttOrdinals=setOf(0)).toList()
        assertTrue(mp4.containsAll(listOf("-c","copy","-c:s:0","mov_text")))
        val mkv=StreamRemuxArguments.build(inputs,"/local/video.mkv",StreamOutputFormat.MKV,
            simpleWebVttOrdinals=setOf(0)).toList()
        assertFalse(mkv.contains("mov_text"))
    }

    @Test fun hlsKeepsOnlyChosenGroupsIncludingAlternateAudioAndSubtitles() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="main",NAME="Original",URI="audio/en.m3u8",LANGUAGE="en",DEFAULT=YES
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="main",NAME="Português",URI="audio/pt.m3u8",LANGUAGE="pt"
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="Português",URI="sub/pt.m3u8",LANGUAGE="pt"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="small",NAME="Embedded"
            #EXT-X-STREAM-INF:BANDWIDTH=1000,AUDIO="small"
            small.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2000,AUDIO="main",SUBTITLES="subs",CLOSED-CAPTIONS="cc"
            big.m3u8
        """.trimIndent()
        val source = "https://media.example/catalog/master.m3u8"
        val chosen = HlsAssemblyPlan.chooseVariant(master, source)
        val tracks = HlsAssemblyPlan.externalTracks(master, source, chosen)
        assertEquals("https://media.example/catalog/big.m3u8", chosen.url)
        assertEquals(listOf(StreamTrackType.AUDIO, StreamTrackType.AUDIO, StreamTrackType.SUBTITLE),
            tracks.map { it.type })
        assertEquals(listOf("en", "pt", "pt"), tracks.map { it.language })
        assertTrue(tracks.first().defaultTrack)
        assertFalse(HlsAssemblyPlan.hasInBandAudio(master, chosen))
    }

    @Test fun unknownOrMissingSubtitleGroupRejectsAssemblyInsteadOfDroppingTrack() {
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4,SUBTITLES=\"missing\"\nvideo.m3u8"
        val source = "https://media.example/master.m3u8"
        assertThrows(IllegalArgumentException::class.java) {
            HlsAssemblyPlan.externalTracks(master, source, HlsAssemblyPlan.chooseVariant(master, source))
        }
    }

    @Test fun unknownBytesAndEmbeddedManifestsHaveNoNativeDemuxer() {
        for (text in listOf("#EXTM3U\nvideo.ts", "<MPD></MPD>", "<html>Erro</html>", "ffconcat version 1.0")) {
            assertNull(localStreamDemuxer(text.toByteArray(), StreamTrackType.VIDEO))
        }
        assertEquals(LocalStreamDemuxer.MP4,
            localStreamDemuxer(byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray(), StreamTrackType.VIDEO))
        assertEquals(LocalStreamDemuxer.WEBVTT,
            localStreamDemuxer("WEBVTT\n\n00:00.000 --> 00:01.000\nLegendas".toByteArray(), StreamTrackType.SUBTITLE))
    }

    @Test fun dashPreflightRejectsDeclarationsAndProtection() {
        validateClearDashXml("<MPD><Period/></MPD>".toByteArray())
        for (manifest in listOf("<!DOCTYPE MPD><MPD/>", "<MPD><m:ContentProtection/></MPD>")) {
            assertThrows(DownloadAdaptiveTransfer.Unsupported::class.java) {
                validateClearDashXml(manifest.toByteArray())
            }
        }
    }
}
