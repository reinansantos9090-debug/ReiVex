package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.AddTorrentParams
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.SessionParams
import com.frostwire.jlibtorrent.SettingsPack
import com.frostwire.jlibtorrent.TorrentBuilder
import com.frostwire.jlibtorrent.TorrentFlags
import com.frostwire.jlibtorrent.TorrentHandle
import com.frostwire.jlibtorrent.TorrentInfo
import com.frostwire.jlibtorrent.TorrentStatus
import com.frostwire.jlibtorrent.swig.error_code
import com.frostwire.jlibtorrent.swig.settings_pack
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class TorrentCommandNativeTest {
    @Test fun nativeRecheckCompletesForLiveHandleWithoutPeers() {
        assumeTrue(System.getenv("REIVEX_TORRENT_SMOKE") == "1")
        val root = Files.createTempDirectory("reivex-command-recheck").toFile()
        val session = SessionManager()
        val inbox = TorrentEngineCommandInbox()
        val lease = inbox.open("fixture")
        val commands = TorrentNativeCommands(session, inbox, lease)
        try {
            val file = File(root, "fixture.bin").apply { writeBytes(ByteArray(100_000) { it.toByte() }) }
            val bytes = TorrentBuilder().path(file).generate().entry().bencode()
            val info = TorrentInfo(bytes)
            val empty = File(root, "receiving").apply { mkdir() }
            val settings = SettingsPack().listenInterfaces("").apply {
                setEnableDht(false)
                setEnableLsd(false)
                setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), false)
                setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), false)
            }
            session.start(SessionParams(settings))
            session.resume()
            val args = AddTorrentParams().apply {
                torrentInfo(info)
                savePath(empty.absolutePath)
                flags(flags().and_(TorrentFlags.AUTO_MANAGED.inv()).and_(TorrentFlags.PAUSED.inv()))
            }
            val err = error_code()
            val handle = try {
                TorrentHandle(session.swig().add_torrent(args.swig(), err)).also {
                    assertEquals(0, err.value())
                    assertTrue(it.isValid)
                    it.resume()
                }
            } finally { err.delete() }
            try {
                runBlocking {
                    withTimeout(5_000) {
                        while (handle.status(true).state() != TorrentStatus.State.DOWNLOADING) delay(20)
                    }
                    val noTracker = checkNotNull(inbox.submit(lease.id, TorrentEngineCommand.ANNOUNCE))
                    commands.tick(handle, { true }) {}
                    assertEquals(TorrentEngineResult.NO_TRACKER, noTracker.result.await())

                    val request = checkNotNull(inbox.submit(lease.id, TorrentEngineCommand.RECHECK))
                    var unpublished = false
                    commands.tick(handle, { true }) { unpublished = true }
                    assertEquals(TorrentEngineResult.REQUESTED, request.result.await())
                    assertTrue(unpublished)
                    assertTrue(commands.waitingForRecheck)
                    withTimeout(5_000) {
                        while (!commands.recheckCompleted(handle.status(true))) delay(20)
                    }
                    assertFalse(commands.waitingForRecheck)
                    assertEquals(0L, handle.status(true).totalWantedDone())
                }
            } finally {
                commands.clearCheck()
                session.remove(handle)
                info.swigParams().delete()
            }
        } finally {
            inbox.close(lease)
            session.stop()
            root.deleteRecursively()
        }
    }
}
