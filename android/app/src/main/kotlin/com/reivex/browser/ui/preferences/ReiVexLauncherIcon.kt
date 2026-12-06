package com.reivex.browser.ui.preferences

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** The real Android launcher entry point, independent of the in-app icon and URL handlers. */
internal enum class ReiVexLauncherIcon(val alias: String, val label: String, val enabledByDefault: Boolean) {
    OFFICIAL("com.reivex.browser.LauncherOfficial", "Oficial", true),
    BLACK("com.reivex.browser.LauncherBlack", "Fundo preto", false),
}

internal class ReiVexLauncherIcons(context: Context) {
    private val packageName = context.packageName
    private val manager = context.packageManager

    private fun component(icon: ReiVexLauncherIcon) = ComponentName(packageName, icon.alias)

    private fun isEnabled(icon: ReiVexLauncherIcon): Boolean =
        when (manager.getComponentEnabledSetting(component(icon))) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> icon.enabledByDefault
            else -> false
        }

    fun current(): ReiVexLauncherIcon? = ReiVexLauncherIcon.entries.singleOrNull(::isEnabled)

    /** On older Android, enable the replacement first so an interruption cannot hide both. */
    fun select(icon: ReiVexLauncherIcon): Boolean = try {
        if (Build.VERSION.SDK_INT >= 33) {
            manager.setComponentEnabledSettings(ReiVexLauncherIcon.entries.map {
                PackageManager.ComponentEnabledSetting(
                    component(it),
                    if (it == icon) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            })
        } else {
            manager.setComponentEnabledSetting(component(icon), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            for (other in ReiVexLauncherIcon.entries.filter { it != icon }) {
                manager.setComponentEnabledSetting(component(other), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
            }
        }
        current() == icon
    } catch (_: IllegalArgumentException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
