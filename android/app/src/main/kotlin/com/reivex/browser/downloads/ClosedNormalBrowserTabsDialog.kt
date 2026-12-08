package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Optional chooser for the Activity-owned ClosedNormalBrowserTabs list.
 * Keep the existing quick-reopen action wired to `reopen(privateSession, open)`.
 * For a row, call `reopen(entry.id, privateSession) { newTab(it.address, it.desktop, it.desktopOverride) }`;
 * return true only when newTab succeeds. The chooser then closes only on actual success.
 * The Activity recreates on profile selection, so this in-memory owner starts empty for each profile.
 */
@Composable
internal fun ClosedNormalBrowserTabsDialog(
    entries: List<ClosedNormalBrowserTabEntry>,
    privateSession: Boolean,
    onReopen: (entryId: Long) -> Boolean,
    onDismiss: () -> Unit,
) {
    VexAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Guias fechadas recentemente") },
        text = {
            when {
                privateSession -> Text("Guias fechadas não ficam disponíveis na navegação privada.")
                entries.isEmpty() -> Text("Nenhuma guia recente para reabrir.")
                else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    items(entries, key = ClosedNormalBrowserTabEntry::id) { entry ->
                        Surface(
                            modifier = Modifier.fillMaxWidth()
                                .clickable {
                                    if (onReopen(entry.id)) onDismiss()
                                }
                                .semantics { role = Role.Button },
                            color = MaterialTheme.colorScheme.surface,
                        ) {
                            Column(
                                Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    entry.state.address,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Guia fechada", style = MaterialTheme.typography.labelSmall)
                                    if (entry.state.desktop) Text(
                                        "Versão para computador",
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
        shape = RoundedCornerShape(24.dp),
    )
}
