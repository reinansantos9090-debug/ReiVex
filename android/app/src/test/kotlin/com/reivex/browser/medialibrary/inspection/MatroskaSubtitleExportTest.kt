package com.reivex.browser.medialibrary.inspection

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MatroskaSubtitleExportTest {
    @Test fun exportsOnlyTheChosenTrackUsingExactMatroskaDurations() {
        val parser = parser(fixture())
        val tracks = parser.tracks()
        assertEquals(listOf(MatroskaSubtitleExport.Track(2L, "por"), MatroskaSubtitleExport.Track(3L, "eng")), tracks)
        assertEquals(
            "1\n00:00:00,125 --> 00:00:01,250\nOlá, mundo.\n\n2\n00:00:02,425 --> 00:00:03,010\nOutra linha.\n\n",
            parser.export(tracks.first()).toString(Charsets.UTF_8),
        )
        assertEquals("1\n00:00:00,500 --> 00:00:01,200\nHello.\n\n",
            parser.export(tracks.last()).toString(Charsets.UTF_8))
    }

    @Test fun refusesToGuessMissingDurationEvenWhenAnotherCueHasTiming() {
        val input = fixture()
        val duration = input.indices.first { i ->
            i + 3 < input.size && input[i] == 0x9B.toByte() && input[i + 1] == 0x82.toByte() &&
                input[i + 2] == 0x04.toByte() && input[i + 3] == 0x65.toByte()
        }
        input[duration] = 0xEC.toByte() // Replace one BlockDuration with a same-sized EBML Void.
        val parser = parser(input)
        val badTrack = assertThrows(MatroskaSubtitleExport.Rejected::class.java) { parser.export(parser.tracks().first()) }
        assertEquals(MatroskaSubtitleExport.Reason.UNSUPPORTED_TIMING, badTrack.reason)
        assertEquals("1\n00:00:00,500 --> 00:00:01,200\nHello.\n\n",
            parser.export(parser.tracks().last()).toString(Charsets.UTF_8))
    }

    @Test fun refusesTruncationAndChangedTrackAndChecksCancellation() {
        val bytes = fixture()
        val truncated = assertThrows(MatroskaSubtitleExport.Rejected::class.java) {
            parser(bytes.copyOf(bytes.size - 1)).tracks()
        }
        assertEquals(MatroskaSubtitleExport.Reason.INVALID_CONTAINER, truncated.reason)
        val changed = assertThrows(MatroskaSubtitleExport.Rejected::class.java) {
            parser(bytes).export(MatroskaSubtitleExport.Track(2L, "eng"))
        }
        assertEquals(MatroskaSubtitleExport.Reason.CHANGED_TRACK, changed.reason)
        assertThrows(InterruptedException::class.java) {
            MatroskaSubtitleExport(bytes.size.toLong(), { _, _ -> error("Read after cancellation") },
                { throw InterruptedException() }).tracks()
        }
    }

    private fun parser(bytes: ByteArray) = MatroskaSubtitleExport(bytes.size.toLong(), { offset, out ->
        val start = offset.toInt()
        bytes.copyInto(out, startIndex = start, endIndex = start + out.size)
    }, {})

    // FFmpeg Matroska muxer output, with a synthetic 16x16 FFV1 video and two SRT tracks.
    private fun fixture(): ByteArray = Base64.getDecoder().decode(
        "GkXfo6NChoEBQveBAULygQRC84EIQoKIbWF0cm9za2FCh4EEQoWBAhhTgGcB/////////xFNm3Sxv4QzpOqyTbuLU6uEFUmpZlOsgaFNu4tTq4QW" +
        "VK5rU6yB5E27jFOrhBJUw2dTrIIB0uwBAAAAAAAAYgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" +
        "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAFUmpZr6/hCwEKMMq17GDD0JATYCMTGF2ZjYxLjcuMTAzV0GMTGF2" +
        "ZjYxLjcuMTAzc6SQjHRxsiYDh8xa154gjIfHdRZUrmtA6L+ENhgJnq4BAAAAAAAAdNeBAXPFiAbrujR6fRA7nIEAIrWcg3VuZIiBAIOBASPjg4Q7" +
        "msoAho9WX01TL1ZGVy9GT1VSQ0PgkLCBELqBEJqBAlWwhFW5gQFjoqgoAAAAEAAAABAAAAABABgARkZWMQADAAAAAAAAAAAAAAAAAAAAAAAArgEA" +
        "AAAAAAAo14ECc8WIN4VPpl7owmCcgQAitZyDcG9yhotTX1RFWFQvVVRGOIOBEa4BAAAAAAAAK9eBA3PFiIiWwhNPTKKPnIEAIrWcg2VuZ4iBAIaL" +
        "U19URVhUL1VURjiDgRESVMNnQL+/hI3/HfRzc59jwIBnyJlFo4dFTkNPREVSRIeMTGF2ZjYxLjcuMTAzc3OwY8CLY8WIBuu6NHp9EDtnyJ9Fo4dF" +
        "TkNPREVSRIeSTGF2YzYxLjE5LjEwMSBmZnYxc3OvY8CLY8WIN4VPpl7owmBnyJ5Fo4dFTkNPREVSRIeRTGF2YzYxLjE5LjEwMSBzcnRzc69jwItj" +
        "xYiIlsITT0yij2fInkWjh0VOQ09ERVJEh5FMYXZjNjEuMTkuMTAxIHNydB9DtnX2v4TOnggP54EAo6qBAACA9MdXMano6XcQAXxw/aIIa7VqbQDS" +
        "v/5////4AD0lfP//n7/v//iglqGQggB9AE9sw6EsIG11bmRvLpuCBGWgkKGKgwH0AEhlbGxvLpuCAryjlYED6AAAOf/+////8+v9//8+P///4B9D" +
        "tnXQv4T6l0lc54IH0KOVgQAAAAA1//7////z2////np////AoJahkIIBqQBPdXRyYSBsaW5oYS6bggJJo5WBA+gAADH//////+eX///88P///4A=",
    )
}
