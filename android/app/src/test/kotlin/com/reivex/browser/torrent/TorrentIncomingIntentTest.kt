package com.reivex.browser.torrent

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TorrentIncomingIntentTest {
    private val magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"
    private val document = Uri.parse("content://test.documents/owned.torrent")

    @Test fun exactMagnetViewAndSharesButNotHttpPlayback() {
        assertEquals(magnet, torrentIncomingIntent(Intent(Intent.ACTION_VIEW, Uri.parse(magnet)))?.toString())
        assertEquals(magnet, torrentIncomingIntent(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, magnet))?.toString())
        val clip = Intent(Intent.ACTION_SEND).setType("text/plain").apply {
            clipData = ClipData.newPlainText("torrent", magnet)
        }
        assertEquals(magnet, torrentIncomingIntent(clip)?.toString())
        assertNull(torrentIncomingIntent(Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("http://127.0.0.1:11111/play/file"), "video/*")))
        assertNull(torrentIncomingIntent(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "episode $magnet")))
    }

    @Test fun contentDescriptorMustBeTypedLocalAndUnambiguous() {
        assertEquals(document, torrentIncomingIntent(Intent(Intent.ACTION_VIEW)
            .setDataAndType(document, TORRENT_DOCUMENT_MIME)))
        val share = Intent(Intent.ACTION_SEND).setType(TORRENT_DOCUMENT_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(Intent.EXTRA_STREAM, document)
        assertEquals(document, torrentIncomingIntent(share))
        assertNull(torrentIncomingIntent(Intent(share).setType("application/octet-stream")))
        assertNull(torrentIncomingIntent(Intent(share).setAction(Intent.ACTION_SEND_MULTIPLE)))
        assertNull(torrentIncomingIntent(Intent(share).putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///test.torrent"))))
        assertNull(torrentIncomingIntent(Intent(share).apply {
            clipData = ClipData.newRawUri("other", Uri.parse("content://test.documents/other.torrent"))
        }))
    }

    @Test fun androidResolvesTypedNuvioHandoffWithoutResolvingLoopbackAsTorrent() {
        val source = Uri.parse("torrent://0123456789abcdef0123456789abcdef01234567?index=3")
        val intent = Intent(Intent.ACTION_VIEW).addCategory(Intent.CATEGORY_DEFAULT).setDataAndType(source, "video/*")
        assertEquals(source, torrentIncomingIntent(intent))
        assertNull(torrentIncomingIntent(Intent(intent).setDataAndType(source, "text/html")))
        val packages = org.robolectric.RuntimeEnvironment.getApplication().packageManager
        val match = packages.queryIntentActivities(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
        org.junit.Assert.assertTrue(match.any { it.activityInfo.name == TorrentHandoffActivity::class.java.name })
    }
    @Test fun floatingHandoffPreservesSelectionAndValidatedTrackers() {
        val supplied = "$magnet&so=3&tr=udp%3A%2F%2Ftracker.example.org%3A6969&dn=Fallback"
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(supplied), "video/*")
            .putExtra(Intent.EXTRA_TITLE, "Episódio 3")
        val request = requireNotNull(torrentHandoffFromIntent(intent))
        assertEquals(3, request.memberIndex)
        assertEquals("Episódio 3", request.displayTitle)
        assertEquals(listOf("udp://tracker.example.org:6969"), torrentMagnetInput(request.magnet)?.trackers)
        assertNull(torrentHandoffFromIntent(Intent(intent).setDataAndType(Uri.parse("$magnet&so=2-3"), "video/*")))
        assertNull(torrentHandoffReference("$magnet&so=3&so=4"))
        assertNotNull(torrentHandoffReference("$magnet&so=3&xs=https://example.org/hidden"))
        assertNull(torrentHandoffReference("http://127.0.0.1:11111/play/file"))
    }

    @Test fun sharedMagnetPreservesNativeZeroAcrossForwardingAndReview() {
        val shared = Intent(Intent.ACTION_SEND).setType("text/plain").apply {
            clipData = ClipData.newPlainText("torrent", "$magnet&%73%6f=%30")
        }
        val forwarded = Intent(Intent.ACTION_VIEW, requireNotNull(torrentIncomingIntent(shared)))
        val received = requireNotNull(torrentIncomingIntent(forwarded))
        val reference = requireNotNull(torrentHandoffReference(received.toString()))
        assertEquals(IndexedTorrentReference(magnet, 0), reference)

        val files = listOf(TorrentMember("owned/first.txt", 4, index = 0),
            TorrentMember("owned/second.txt", 6, index = 2))
        val input = requireNotNull(torrentMagnetInput(reference.magnet))
        val manifest = TorrentManifest("owned", files, input.identities, torrentMagnetRevision(input.identities, files))
        val selected = requireNotNull(initialTorrentReviewSelection(files, reference.memberIndex,
            requireExplicitSelection = true))
        assertEquals(setOf(0), reviewTorrentMagnetSelection(input, manifest, selected, emptySet()).indices)
    }

    @Test fun absentIndexStartsWithNoSelectionWhenOpeningFilePicker() {
        val handoff = requireNotNull(torrentHandoffFromIntent(Intent(Intent.ACTION_VIEW, Uri.parse(magnet))))
        val received = requireNotNull(torrentIncomingIntent(Intent(Intent.ACTION_VIEW, Uri.parse(handoff.magnet))))
        val reference = requireNotNull(torrentHandoffReference(received.toString()))
        assertNull(handoff.memberIndex)
        assertNull(reference.memberIndex)

        val files = listOf(TorrentMember("owned/first.txt", 4, index = 0),
            TorrentMember("owned/second.txt", 6, index = 2))
        val input = requireNotNull(torrentMagnetInput(reference.magnet))
        val manifest = TorrentManifest("owned", files, input.identities, torrentMagnetRevision(input.identities, files))
        val initial = requireNotNull(initialTorrentReviewSelection(files, reference.memberIndex,
            requireExplicitSelection = true))
        assertEquals(emptySet<Int>(), initial)
        assertEquals(setOf(0, 2), initialTorrentReviewSelection(files, null, requireExplicitSelection = false))
        assertThrows(IllegalArgumentException::class.java) {
            reviewTorrentMagnetSelection(input, manifest, initial, emptySet())
        }
        assertEquals(setOf(2), reviewTorrentMagnetSelection(input, manifest, setOf(2), emptySet()).indices)
    }

    @Test fun invalidIndicesAreRejectedAndUnavailableIndicesCannotSelectEverything() {
        for (suffix in listOf("&so=", "&so=-1", "&so=10000", "&so=0&so=0", "&so=0-2")) {
            val view = Intent(Intent.ACTION_VIEW, Uri.parse(magnet + suffix))
            val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, magnet + suffix)
            assertNull(torrentHandoffFromIntent(view))
            assertNull(torrentIncomingIntent(view))
            assertNull(torrentIncomingIntent(share))
        }

        val files = listOf(TorrentMember("owned/first.txt", 4, index = 0),
            TorrentMember("owned/second.txt", 6, index = 2),
            TorrentMember("owned/empty.txt", 0, index = 3))
        for (index in listOf(1, 3, 9999)) {
            val view = Intent(Intent.ACTION_VIEW, Uri.parse("$magnet&so=$index"))
            val received = requireNotNull(torrentIncomingIntent(view))
            val reference = requireNotNull(torrentHandoffReference(received.toString()))
            assertEquals(index, reference.memberIndex)
            assertNull(initialTorrentReviewSelection(files, reference.memberIndex, requireExplicitSelection = true))
        }
    }
}
