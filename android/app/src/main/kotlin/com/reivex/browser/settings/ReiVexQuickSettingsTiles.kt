package com.reivex.browser.settings

import android.app.PendingIntent
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.reivex.browser.dashboard.ReiVexHomeActivity
import com.reivex.browser.downloads.DownloadBrowserActivity
import com.reivex.browser.downloads.DownloadsActivity
import com.reivex.browser.torrent.TorrentActivity

/**
 * Optional, user-added Android Quick Settings shortcuts. They only open a ReiVex
 * screen; they never inspect the clipboard, start a transfer, or change a setting.
 * Android requires each shortcut to be a separate exported TileService protected
 * by BIND_QUICK_SETTINGS_TILE, so this base class shares the launch behavior.
 */
abstract class ReiVexQuickSettingsTile : TileService() {
    protected abstract val slot: Int

    private val availableActions: Map<String, Pair<String, Class<out Activity>>> = mapOf(
        "home" to ("Início" to ReiVexHomeActivity::class.java),
        "downloads" to ("Downloads" to DownloadsActivity::class.java),
        "browser" to ("Navegador" to DownloadBrowserActivity::class.java),
        "torrents" to ("Torrents" to TorrentActivity::class.java),
    )

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let { tile ->
            tile.label = QuickSettingsTilePreferences.actionLabel(this, slot)
            tile.contentDescription = tile.label
            tile.state = Tile.STATE_INACTIVE
            tile.updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        // Resolve only a closed allow-list of internal ReiVex activities. Tile
        // preferences can never supply arbitrary components or URLs.
        val action = availableActions[QuickSettingsTilePreferences.actionId(this, slot)]
            ?: availableActions.getValue(QuickSettingsTilePreferences.defaultActionFor(slot))
        val intent = Intent(this, action.second).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val launch = Runnable {
            if (Build.VERSION.SDK_INT >= 34) {
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    slot,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                startActivityAndCollapse(pendingIntent)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        }
        // A tile can be shown over the lock screen. Download and browser screens
        // may contain private names or URLs, so require unlock before opening them.
        if (isSecure && isLocked) unlockAndRun(launch) else launch.run()
    }
}

class ReiVexDownloadsTile : ReiVexQuickSettingsTile() {
    override val slot: Int = 0
}

class ReiVexBrowserTile : ReiVexQuickSettingsTile() {
    override val slot: Int = 1
}

class ReiVexTorrentsTile : ReiVexQuickSettingsTile() {
    override val slot: Int = 2
}

class ReiVexHomeTile : ReiVexQuickSettingsTile() {
    override val slot: Int = 3
}

internal object QuickSettingsTilePreferences {
    private const val FILE = "quick_settings_tiles"
    private const val PREFIX = "slot_action_"
    private val labels = QuickSettingsTilePolicy.labels

    fun defaultActionFor(slot: Int): String = QuickSettingsTilePolicy.defaultActionFor(slot)

    fun actionId(context: Context, slot: Int): String = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        .getString(PREFIX + slot, defaultActionFor(slot))
        .orEmpty()
        .let { QuickSettingsTilePolicy.sanitize(slot, it) }

    fun actionLabel(context: Context, slot: Int): String = labels[actionId(context, slot)] ?: "ReiVex"

    fun setActionId(context: Context, slot: Int, actionId: String) {
        require(slot in 0..3 && labels.containsKey(actionId))
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(PREFIX + slot, actionId).apply()
    }

    fun actionLabels(): Map<String, String> = labels
}

internal object QuickSettingsTilePolicy {
    val labels = linkedMapOf("home" to "Início", "downloads" to "Downloads", "browser" to "Navegador", "torrents" to "Torrents")

    fun defaultActionFor(slot: Int): String = when (slot) {
        0 -> "downloads"
        1 -> "browser"
        2 -> "torrents"
        else -> "home"
    }

    /** Unknown or corrupted stored values always fall back to an in-app destination. */
    fun sanitize(slot: Int, value: String): String = value.takeIf(labels::containsKey) ?: defaultActionFor(slot)
}
