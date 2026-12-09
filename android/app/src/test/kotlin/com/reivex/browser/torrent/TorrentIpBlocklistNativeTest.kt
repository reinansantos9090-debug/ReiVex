package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.AddTorrentParams
import com.frostwire.jlibtorrent.AlertListener
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.SessionParams
import com.frostwire.jlibtorrent.SettingsPack
import com.frostwire.jlibtorrent.TcpEndpoint
import com.frostwire.jlibtorrent.TorrentBuilder
import com.frostwire.jlibtorrent.TorrentFlags
import com.frostwire.jlibtorrent.TorrentHandle
import com.frostwire.jlibtorrent.TorrentInfo
import com.frostwire.jlibtorrent.alerts.Alert
import com.frostwire.jlibtorrent.alerts.AlertType
import com.frostwire.jlibtorrent.alerts.PeerBlockedAlert
import com.frostwire.jlibtorrent.swig.address
import com.frostwire.jlibtorrent.swig.error_code
import com.frostwire.jlibtorrent.swig.ip_filter
import com.frostwire.jlibtorrent.swig.settings_pack
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in on the existing pinned Linux JNI library; no external traffic. */
class TorrentIpBlocklistNativeTest {
    private fun fixture(text: String = "192.0.2.4/30\n2001:db8::8-2001:db8::a"): SessionParams {
        val settings = SettingsPack().listenInterfaces("127.0.0.1:0").apply {
            setEnableDht(false)
            setEnableLsd(false)
            setWebtorrentStunServer("")
            setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), false)
            setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), false)
        }
        val review = TorrentIpBlocklist.readDocument(text.byteInputStream())
        return SessionParams(settings).apply { installTorrentPeerBlocklist(review.rules) }
    }

    private fun assertFilter(filter: ip_filter) {
        val error = error_code()
        try {
            fun flags(raw: String): Long {
                error.clear()
                val input = address.from_string(raw, error)
                try {
                    assertFalse(error.failed())
                    return filter.access(input)
                } finally { input.delete() }
            }
            val blocked = ip_filter.access_flags.blocked.swigValue().toLong()
            for (ip in listOf("192.0.2.4", "192.0.2.7", "2001:db8::8", "2001:db8::9", "2001:db8::a")) {
                assertEquals(blocked, flags(ip))
            }
            for (ip in listOf("192.0.2.3", "192.0.2.8", "2001:db8::7", "2001:db8::b", "127.0.0.1", "::1")) {
                assertEquals(0L, flags(ip))
            }
        } finally { error.delete() }
    }

    @Test fun nativeParamsOwnVerifiedIpv4AndIpv6FilterAndKeepTrackerBehavior() {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val params = fixture()
        try {
            assertFalse(params.getSettings().getBoolean(settings_pack.bool_types.apply_ip_filter_to_trackers.swigValue()))
            assertFilter(params.swig().getIp_filter())
        } finally { params.swig().delete() }
    }

    @Test fun startedSessionHasTheFilterWithoutAnyTorrentOrExternalTraffic() {
        assumeTrue(System.getenv("REIVEX_TORRENT_LOOPBACK") == "1")
        val params = fixture()
        val session = SessionManager()
        try {
            session.start(params)
            assertTrue(session.isRunning)
            val filter = session.swig().get_ip_filter()
            try { assertFilter(filter) } finally { filter.delete() }
        } finally {
            session.stop()
            params.swig().delete()
        }
    }

    @Test fun nativePeerAttemptToTheControlledLoopbackListenerIsBlockedByTheIpFilter() {
        assumeTrue(System.getenv("REIVEX_TORRENT_LOOPBACK") == "1")
        val localhost = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val storage = Files.createTempDirectory("torrent-filter-smoke").toFile()
        val params = fixture("127.0.0.1")
        val session = SessionManager()
        val blocked = CountDownLatch(1)
        val listener = object : AlertListener {
            override fun types(): IntArray = intArrayOf(AlertType.PEER_BLOCKED.swig())
            override fun alert(alert: Alert<*>) {
                if (alert is PeerBlockedAlert && alert.reason() == PeerBlockedAlert.Reason.IP_FILTER) blocked.countDown()
            }
        }
        try {
            val data = File(storage, "fixture.bin").apply { writeBytes(ByteArray(16_384) { it.toByte() }) }
            val target = File(storage, "receive").apply { mkdir() }
            val info = TorrentInfo(TorrentBuilder().path(data).setPrivate(true).generate().entry().bencode())
            assertTrue(info.trackers().isEmpty())
            session.addListener(listener)
            session.start(params)
            session.resume()
            val add = AddTorrentParams().apply {
                torrentInfo(info)
                savePath(target.absolutePath)
                flags(flags().and_(TorrentFlags.AUTO_MANAGED.inv()).and_(TorrentFlags.PAUSED.inv())
                    .or_(TorrentFlags.APPLY_IP_FILTER))
            }
            val error = error_code()
            val handle = try {
                TorrentHandle(session.swig().add_torrent(add.swig(), error)).also {
                    assertFalse(error.failed())
                    assertTrue(it.isValid)
                }
            } finally { error.delete() }
            ServerSocket(0, 1, localhost).use { peer ->
                val endpoint = TcpEndpoint("127.0.0.1", peer.localPort)
                handle.swig().connect_peer(endpoint.swig())
                assertTrue("expected a native IP_FILTER peer-block alert", blocked.await(5, TimeUnit.SECONDS))
                peer.soTimeout = 250
                assertThrows(SocketTimeoutException::class.java) { peer.accept().close() }
            }
        } finally {
            session.removeListener(listener)
            session.stop()
            params.swig().delete()
            storage.deleteRecursively()
        }
    }
}
