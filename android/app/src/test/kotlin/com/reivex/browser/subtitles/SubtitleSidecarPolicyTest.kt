package com.reivex.browser.subtitles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleSidecarPolicyTest {
    @Test fun explicitDirectUrlPreservesSignedQueryAndBuildsVideoSidecarName() {
        val result = SubtitleSidecarPolicy.directSubtitle(
            "https://cdn.example/subs/My%20subtitle.SRT?token=a%2Bb",
            "My Movie 2026.mkv",
            "pt-BR",
        )
        assertNotNull(result)
        assertEquals("https://cdn.example/subs/My%20subtitle.SRT?token=a%2Bb", result!!.url)
        assertEquals("My Movie 2026.pt-BR.srt", result.outputName)
        assertEquals("srt", result.extension)
    }

    @Test fun acceptsSupportedSubtitleFormatsCaseInsensitively() {
        listOf("srt", "vtt", "ass", "ssa", "ttml").forEach { extension ->
            assertNotNull(SubtitleSidecarPolicy.directSubtitle(
                "https://example.org/caption.$extension", "video.mp4",
            ))
        }
    }

    @Test fun rejectsNonDirectOrUnsafeUrlsAndUnsupportedArchives() {
        listOf(
            "javascript:alert(1)",
            "file:///sdcard/subtitle.srt",
            "https://user:password@example.org/sub.srt",
            "https://example.org/sub.zip",
            "https://example.org/",
            "https://example.org/sub.srt#fragment",
            "https://example.org/a%2F..%2Fsub.srt",
        ).forEach { url ->
            assertNull(url, SubtitleSidecarPolicy.directSubtitle(url, "video.mkv"))
        }
    }

    @Test fun rejectsInvalidLanguageTagsAndUnsafeVideoNames() {
        assertNull(SubtitleSidecarPolicy.directSubtitle("https://e.org/sub.srt", "video.mkv", "../pt"))
        assertNull(SubtitleSidecarPolicy.directSubtitle("https://e.org/sub.srt", "\u0000.mkv"))
    }

    @Test fun matchesOnlyTheExactLocalVideoBasenameAndOptionalLanguageTag() {
        assertTrue(SubtitleSidecarPolicy.isSidecarFor("Movie.mkv", "Movie.srt"))
        assertTrue(SubtitleSidecarPolicy.isSidecarFor("Movie.mkv", "Movie.pt-BR.vtt"))
        assertFalse(SubtitleSidecarPolicy.isSidecarFor("Movie.mkv", "Movie2.srt"))
        assertFalse(SubtitleSidecarPolicy.isSidecarFor("Movie.mkv", "Movie.arbitrary.srt"))
        assertFalse(SubtitleSidecarPolicy.isSidecarFor("Movie.mkv", "Movie.zip"))
    }
}
