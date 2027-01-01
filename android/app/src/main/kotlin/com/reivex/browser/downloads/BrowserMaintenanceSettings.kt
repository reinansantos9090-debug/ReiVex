package com.reivex.browser.downloads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.StayCurrentLandscape
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.reivex.browser.R
import com.reivex.browser.settings.SettingsSectionLabel
import com.reivex.browser.settings.SettingsSwitch
import com.reivex.browser.ui.components.VexAlertDialog
import com.reivex.browser.ui.theme.LocalReiVexLegacyBrowserChrome
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BrowserMaintenanceAppearanceSettings() {
    val app = LocalContext.current.applicationContext
    val prefs = remember(app) { BrowserMaintenancePreferences(app) }
    var landscape by remember(prefs) { mutableStateOf(prefs.landscapeFullscreen()) }
    var folders by remember(prefs) { mutableStateOf(prefs.favoriteFoldersFirst()) }
    val legacy = false
    val colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    SettingsSectionLabel(stringResource(R.string.browser35_behavior))
    ListItem(
        headlineContent = { Text(stringResource(R.string.browser35_landscape)) },
        supportingContent = { Text(stringResource(R.string.browser35_landscape_scope)) },
        leadingContent = if (legacy) null else ({ Icon(Icons.Outlined.StayCurrentLandscape, null) }),
        trailingContent = { SettingsSwitch(checked = landscape, onCheckedChange = null) },
        colors = colors,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).toggleable(value = landscape, role = Role.Switch) {
            prefs.setLandscapeFullscreen(it)
            landscape = it
        },
    )
    ListItem(
        headlineContent = { Text(stringResource(R.string.browser35_folders_first)) },
        supportingContent = { Text(stringResource(R.string.browser35_folders_first_scope)) },
        leadingContent = if (legacy) null else ({ Icon(Icons.Outlined.Folder, null) }),
        trailingContent = { SettingsSwitch(checked = folders, onCheckedChange = null) },
        colors = colors,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).toggleable(value = folders, role = Role.Switch) {
            prefs.setFavoriteFoldersFirst(it)
            folders = it
        },
    )
}

@Composable
private fun updateIntervalLabel(days: Int): String = when (days) {
    0 -> stringResource(R.string.browser35_update_disabled)
    else -> pluralStringResource(R.plurals.browser35_update_interval_days, days, days)
}

@Composable
internal fun BrowserFilterAutoUpdateSettings(manualBusy: Boolean) {
    val app = LocalContext.current.applicationContext
    val prefs = remember(app) { BrowserMaintenancePreferences(app) }
    val scope = rememberCoroutineScope()
    val report by BrowserFilterLists.updates.collectAsState()
    var interval by remember(prefs) { mutableIntStateOf(prefs.updateInterval()) }
    var choosing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val legacy = false
    val colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    val time = System.currentTimeMillis()
    val newest = report.sourceStamps.filter { it in 1..time }.maxOrNull()
    val date = remember(newest) {
        newest?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) }
    }
    val stale = report.sourceCount != 0 && BrowserFilterUpdatePolicy.isStale(
        report.sourceStamps, time, interval.takeIf { it > 0 } ?: 1,
    )
    ListItem(
        headlineContent = { Text(stringResource(R.string.browser35_update_scheduling)) },
        supportingContent = {
            Text(stringResource(R.string.browser35_update_schedule_summary, updateIntervalLabel(interval)))
        },
        leadingContent = if (legacy) null else ({ Icon(Icons.Outlined.Update, null) }),
        colors = colors,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(enabled = !manualBusy && !saving) { choosing = true },
    )
    val recentAttempt = report.lastAttempt
    if (report.sourceCount > 0) {
        Text(
            when {
                report.compatibleOnly -> stringResource(R.string.browser35_update_compatible_only)
                date == null -> stringResource(R.string.browser35_update_no_success)
                else -> stringResource(R.string.browser35_update_last, date)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (stale && !report.compatibleOnly) Text(
            stringResource(R.string.browser35_update_stale),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
        if (recentAttempt != null && report.failedSources > 0) Text(
            pluralStringResource(R.plurals.browser35_update_error_count, report.failedSources, report.failedSources),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (error) Text(stringResource(R.string.browser35_update_schedule_error), color = MaterialTheme.colorScheme.error)
    if (choosing) VexAlertDialog(
        onDismissRequest = { if (!saving) choosing = false },
        title = { Text(stringResource(R.string.browser35_update_scheduling)) },
        text = {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                BrowserFilterUpdatePolicy.intervals.forEach { days ->
                    val selected = interval == days
                    ListItem(
                        headlineContent = { Text(updateIntervalLabel(days)) },
                        leadingContent = { RadioButton(selected, onClick = null, enabled = !saving) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).selectable(selected, enabled = !saving, role = Role.RadioButton) {
                            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                saving = true
                                error = false
                                try {
                                    withContext(NonCancellable) { prefs.setUpdateInterval(days) }
                                    choosing = false
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    error = true
                                    choosing = false
                                } finally {
                                    interval = prefs.updateInterval()
                                    saving = false
                                }
                            }
                        },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { choosing = false }, enabled = !saving) {
                Text(stringResource(android.R.string.cancel))
            }
        },
    )
}
