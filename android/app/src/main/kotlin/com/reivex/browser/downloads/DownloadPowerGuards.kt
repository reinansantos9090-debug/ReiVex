package com.reivex.browser.downloads

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.PowerManager
import java.io.Closeable

/** Optional locks belong to the queue runner, not the Activity nor each connection. */
internal class DownloadPowerGuards(context: Context) : Closeable {
    private val app = context.applicationContext
    private val prefs = DownloadAdvancedPreferences(app)
    private val power = app.getSystemService(PowerManager::class.java)
    private val wifi = app.getSystemService(WifiManager::class.java)
    private val network = app.getSystemService(ConnectivityManager::class.java)
    private var cpuLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    fun update(active: Boolean) {
        val cpu = active && prefs.enabled(AdvancedDownloadFlag.CPU)
        val wireless = active && prefs.enabled(AdvancedDownloadFlag.WIFI) &&
            network?.getNetworkCapabilities(network.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        if (!cpu) releaseCpu()
        else if (cpuLock?.isHeld != true) runCatching {
            cpuLock = power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "${app.packageName}:downloads")
                ?.apply { setReferenceCounted(false); acquire(10 * 60_000L) }
        }
        if (!wireless) releaseWifi()
        else if (wifiLock?.isHeld != true) acquireWifi()
    }
    @Suppress("DEPRECATION")
    private fun acquireWifi() {
        runCatching {
            wifiLock = wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "${app.packageName}:downloads")
                ?.apply { setReferenceCounted(false); acquire() }
        }
    }
    private fun releaseCpu() { runCatching { cpuLock?.takeIf { it.isHeld }?.release() }; cpuLock = null }
    private fun releaseWifi() { runCatching { wifiLock?.takeIf { it.isHeld }?.release() }; wifiLock = null }
    override fun close() { releaseCpu(); releaseWifi() }
}
