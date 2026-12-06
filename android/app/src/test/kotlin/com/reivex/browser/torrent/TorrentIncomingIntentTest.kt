package com.reivex.browser.torrent

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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
        val handoff = match.single { it.activityInfo.name == TorrentHandoffActivity::class.java.name }.activityInfo
        assertTrue(handoff.exported)
        assertTrue(handoff.theme != 0)
        assertTrue(match.none { it.activityInfo.name == TorrentActivity::class.java.name })
        val temporaryPlayer = Intent(Intent.ACTION_VIEW).setDataAndType(
            Uri.parse("http://127.0.0.1:11111/stream/index"), "video/*")
        assertTrue(packages.queryIntentActivities(temporaryPlayer, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            .none { it.activityInfo.name == TorrentHandoffActivity::class.java.name })
    }

    @Test fun untypedForkHandoffCarriesMemberAndSeparateTrackerArray() {
        val link = "torrent://0123456789abcdef0123456789abcdef01234567?index=3"
        val first = "udp://tracker.example.net:6969/announce"
        val second = "https://tracker.example.org/announce"
        // Android passes the selected inner ACTION_VIEW to the destination, not ACTION_CHOOSER.
        val selected = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_DEFAULT)
            .putExtra(Intent.EXTRA_TITLE, "Episódio \u202E3\n")
            .putExtra("torrent_trackers", arrayOf(first, second, first, "bad", "http://127.0.0.1:1234/announce",
                "https://unsafe.example.org/announce?passkey=not-displayed", "https://unsafe.example.org/key/announce"))
        val incoming = torrentIncomingRequest(selected) as TorrentIncomingRequest.Reference
        assertEquals(3, incoming.value.memberIndex)
        assertEquals("Episódio 3", incoming.titleHint)
        assertEquals(magnet, identityOnlyMagnet(incoming.value.magnet))
        assertEquals(listOf(first, second), torrentMagnetInput(incoming.value.magnet)?.trackers)
        assertTrue("passkey" !in incoming.value.toString())
        val packages = org.robolectric.RuntimeEnvironment.getApplication().packageManager
        assertTrue(packages.queryIntentActivities(selected, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            .any { it.activityInfo.name == TorrentHandoffActivity::class.java.name })
    }

    @Test fun magnetFirstForkKeepsSingleIndexAndTrackerWithoutPassingSoToEngine() {
        val tracker = "https://tracker.example.net/announce"
        val encoded = java.net.URLEncoder.encode(tracker, Charsets.UTF_8.name())
        val selected = Intent(Intent.ACTION_VIEW, Uri.parse("$magnet&tr=$encoded&so=9"))
            .putExtra("torrent_trackers", arrayOf(tracker))
        val incoming = torrentIncomingRequest(selected) as TorrentIncomingRequest.Reference
        assertEquals(9, incoming.value.memberIndex)
        assertEquals(listOf(tracker), torrentMagnetInput(incoming.value.magnet)?.trackers)
        assertTrue("&so=" !in incoming.value.magnet)
        assertEquals(magnet, identityOnlyMagnet(incoming.value.magnet))
        for (selection in listOf("", "99999", "1%2C2", "1-2", "1&so=2", "-1")) {
            assertSame(TorrentIncomingRequest.Rejected, torrentIncomingRequest(
                Intent(Intent.ACTION_VIEW, Uri.parse("$magnet&so=$selection")),
            ))
        }
        assertNull(torrentIncomingRequest(Intent(Intent.ACTION_VIEW,
            Uri.parse("http://127.0.0.1:11111/play/torrent?index=3"))))
    }

    @Test fun optionalTrackerDataCannotOverrideHashOrTurnUnexpectedInputIntoTorrent() {
        val data = Uri.parse("torrent://0123456789abcdef0123456789abcdef01234567?index=0")
        val selected = Intent(Intent.ACTION_VIEW, data).putExtra("torrent_trackers", "https://tracker.example.net/announce")
        val reference = (torrentIncomingRequest(selected) as TorrentIncomingRequest.Reference).value
        assertEquals(0, reference.memberIndex)
        assertEquals(magnet, reference.magnet)
        assertSame(TorrentIncomingRequest.Rejected, torrentIncomingRequest(
            Intent(Intent.ACTION_VIEW, Uri.parse("$data&untrusted=1")).putExtra("torrent_trackers", emptyArray<String>()),
        ))
    }
}
