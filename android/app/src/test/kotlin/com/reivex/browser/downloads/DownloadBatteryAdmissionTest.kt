package com.reivex.browser.downloads

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

class DownloadBatteryReadingTest {
    @Test fun requiresAnOptInValidLowLevelAndAllowsCharging() {
        assertEquals(0, parseDownloadBatteryStartMinimum(null))
        assertEquals(0, parseDownloadBatteryStartMinimum("39"))
        assertEquals(40, parseDownloadBatteryStartMinimum("40"))
        val below = DownloadBatteryReading.from(39, 100, false)
        assertTrue(below.holdsNewDownload(40))
        assertFalse(below.holdsNewDownload(0))
        assertFalse(DownloadBatteryReading.from(2, 5, false).holdsNewDownload(40))
        assertFalse(DownloadBatteryReading.from(1, 100, true).holdsNewDownload(40))
        assertFalse(DownloadBatteryReading.from(1, 0, false).holdsNewDownload(40))
        assertFalse(DownloadBatteryReading.from(-1, 100, false).holdsNewDownload(40))
        assertFalse(DownloadBatteryReading.from(7, 5, false).holdsNewDownload(40))
        assertEquals(100, DownloadBatteryReading.from(Int.MAX_VALUE, Int.MAX_VALUE, false).percent)
    }

    @Test fun unknownPowerDoesNotBlockEvenWithValidLevel() {
        fun holds(status: Int, plugged: Int) = downloadBatterySystemReading(10, 100, status, plugged)
            .holdsNewDownload(40)
        assertFalse(holds(BatteryManager.BATTERY_STATUS_UNKNOWN, -1))
        assertFalse(holds(Int.MIN_VALUE, -1))
        assertFalse(holds(BatteryManager.BATTERY_STATUS_NOT_CHARGING, -1))
        assertTrue(holds(BatteryManager.BATTERY_STATUS_UNKNOWN, 0))
        assertTrue(holds(BatteryManager.BATTERY_STATUS_DISCHARGING, -1))
        assertFalse(holds(BatteryManager.BATTERY_STATUS_CHARGING, 0))
        assertFalse(holds(BatteryManager.BATTERY_STATUS_FULL, -1))
        assertFalse(holds(BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_PLUGGED_USB))
    }

    @Test fun newerCallbackOverridesEvenIfStickySeedArrivesLater() {
        val cache = DownloadBatteryReadingCache()
        val stale = DownloadBatteryReading.from(10, 100, false)
        val now = DownloadBatteryReading.from(60, 100, false)
        cache.update(now)
        cache.seed(stale)
        assertEquals(now, cache.latest)
        cache.update(DownloadBatteryReading(null, false))
        cache.seed(stale)
        assertFalse(checkNotNull(cache.latest).holdsNewDownload(40))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadBatteryAdmissionTest {
    @Test fun monitorIsOptInRegistersOnceAndClosesItsReceiver() {
        val fixture = BatteryContext(RuntimeEnvironment.getApplication())
        val monitor = DownloadBatteryAdmission(fixture)
        monitor.observeIfEligible(false)
        assertEquals(0, fixture.registrations)
        assertFalse(monitor.canAdmitHttp(25, observedForPlan = false))
        assertTrue(monitor.canAdmitHttp(0, observedForPlan = false))
        monitor.observeIfEligible(true)
        monitor.observeIfEligible(true)
        assertEquals(1, fixture.registrations)
        assertTrue(monitor.holdsHttp(25))
        fixture.deliver(battery(15, plugged = true))
        assertFalse(monitor.holdsHttp(50))
        assertFalse(monitor.canAdmitHttp(50, observedForPlan = false))
        assertTrue(monitor.canAdmitHttp(50, observedForPlan = true))
        fixture.deliver(battery(49))
        assertTrue(monitor.holdsHttp(50))
        assertFalse(monitor.canAdmitHttp(50, observedForPlan = true))
        assertFalse(monitor.holdsHttp(0))
        monitor.close()
        monitor.close()
        assertEquals(1, fixture.unregistrations)
    }

    @Test fun filteredHttpDoesNotOccupyFtpsOrSftpAdmissionSlots() {
        fun candidate(id: String, priority: Int): JSONObject =
            JSONObject().put("id", id).put("state", "QUEUED").put("priority", priority)
        val http = DownloadItem(candidate("direct", 100))
        val hls = DownloadItem(candidate("playlist", 90).put("hls", true))
        val dash = DownloadItem(candidate("manifest", 80).put("adaptiveDash", true))
        val dav = DownloadItem(candidate("remote", 70).put(DOWNLOAD_WEBDAV_SOURCE, true))
        val ftps = DownloadItem(candidate("ftps", 3).put(DOWNLOAD_FTPS_SOURCE, true))
        val sftp = DownloadItem(candidate("sftp", 2).put(DOWNLOAD_SFTP_SOURCE, true))
        val items = listOf(http, hls, dash, dav, ftps, sftp)
        val weak = chooseDownloadQueueAdmissions(items.filteredForBatteryStart(true), emptyList(), emptyMap(), 2, 1L)
        assertEquals(listOf(ftps.id, sftp.id), weak.map { it.id })
        val normal = chooseDownloadQueueAdmissions(items.filteredForBatteryStart(false), emptyList(), emptyMap(), 2, 1L)
        assertEquals(listOf(http.id, hls.id), normal.map { it.id })
    }

    @Test fun lowBatteryDoesNotConnectAndAChargingObservationAllowsTheNextRun() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val fixture = BatteryContext(app)
        val prefs = ReiVexPreferences(app)
        val store = DownloadStore(app, object : DownloadSecretCodec {
            override fun encrypt(text: String) = text
            override fun decrypt(text: String) = text
        })
        val requests = AtomicInteger()
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val endpoint = thread(isDaemon = true) {
            try {
                server.accept().use { socket ->
                    requests.incrementAndGet()
                    socket.soTimeout = 2_000
                    val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        flush()
                    }
                }
            } catch (failure: Exception) {
                if (!server.isClosed) throw failure
            }
        }
        try {
            ShadowStatFs.registerStats(store.directory, 200_000, 190_000, 190_000)
            prefs.setPreference(DOWNLOAD_MIN_BATTERY_TO_START, "40")
            val item = store.enqueue("http://127.0.0.1:${server.localPort}/file.txt", "file.txt", "", "", "SHA-256",
                emptyMap(), recordQueueActivity = false)
            val partial = store.partial(item.id).apply { writeBytes(byteArrayOf(42)) }
            val engine = DownloadEngine(fixture, store)
            val messages = mutableListOf<String>()
            assertTrue(withTimeout(10_000) { engine.run({ messages.add(it) }) })
            assertTrue(messages.contains("Aguardando bateria suficiente para iniciar downloads HTTP"))
            assertEquals(0, requests.get())
            assertEquals("QUEUED", store.get(item.id)?.state)
            assertArrayEquals(byteArrayOf(42), partial.readBytes())
            assertEquals(1, fixture.unregistrations)
            fixture.sticky = battery(15, plugged = true)
            assertFalse(withTimeout(10_000) { engine.run({}) })
            assertEquals("ERROR", store.get(item.id)?.state)
            assertEquals(1, requests.get())
            assertEquals(2, fixture.unregistrations)
        } finally {
            prefs.setPreference(DOWNLOAD_MIN_BATTERY_TO_START, "0")
            ShadowStatFs.unregisterStats(store.directory)
            server.close()
            endpoint.join(3_000)
        }
    }

    private class BatteryContext(context: Context) : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        var sticky = battery(15)
        var registrations = 0
        var unregistrations = 0
        private var receiver: BroadcastReceiver? = null

        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?): Intent? {
            if (filter?.hasAction(Intent.ACTION_BATTERY_CHANGED) != true) return super.registerReceiver(receiver, filter)
            check(filter.countActions() == 1)
            check(this.receiver == null)
            this.receiver = checkNotNull(receiver)
            registrations++
            return sticky
        }

        override fun unregisterReceiver(receiver: BroadcastReceiver?) {
            if (this.receiver == null || this.receiver !== receiver) {
                super.unregisterReceiver(receiver)
            } else {
                this.receiver = null
                unregistrations++
            }
        }

        fun deliver(intent: Intent) = checkNotNull(receiver).onReceive(this, intent)
    }

    companion object {
        private fun battery(level: Int, plugged: Boolean = false) = Intent(Intent.ACTION_BATTERY_CHANGED)
            .putExtra(BatteryManager.EXTRA_LEVEL, level).putExtra(BatteryManager.EXTRA_SCALE, 100)
            .putExtra(BatteryManager.EXTRA_PLUGGED, if (plugged) BatteryManager.BATTERY_PLUGGED_AC else 0)
    }
}
