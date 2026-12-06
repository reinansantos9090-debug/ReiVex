package com.reivex.browser.torrent

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertNull(torrentHandoffReference("$magnet&so=3&xs=https://example.org/hidden"))
        assertNull(torrentHandoffReference("http://127.0.0.1:11111/play/file"))
    }

}
