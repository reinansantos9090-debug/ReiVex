package com.reivex.browser.profiles

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun BrowserProfileDialog(
    profiles: List<BrowserProfile>,
    selectedId: String,
    supported: Boolean,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    onCreate: (String) -> Boolean,
    onDelete: (String) -> Unit,
) {
    val actionColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
    var label by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<BrowserProfile?>(null) }

    VexAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Perfis de navegação") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!supported) {
                    Text(
                        "Este Android System WebView não oferece MULTI_PROFILE. O ReiVex mantém apenas o perfil padrão; não usa sessões simuladas.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    items(profiles, key = { it.id }) { profile ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                .selectable(
                                    selected = selectedId == profile.id,
                                    enabled = supported || profile.isDefault,
                                    role = Role.RadioButton,
                                    onClick = { onSelect(profile.id) },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selectedId == profile.id,
                                enabled = supported || profile.isDefault,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = MaterialTheme.colorScheme.onSurface,
                                    unselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                            )
                            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                Text(profile.label, maxLines = 1, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    buildString {
                                        if (selectedId == profile.id) append("Perfil atual · ")
                                        append(if (profile.isDefault) "Dados atuais do navegador" else "Sessão isolada")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!profile.isDefault) IconButton(
                                enabled = supported,
                                onClick = { pendingDelete = profile },
                            ) { Icon(Icons.Outlined.Delete, "Excluir ${profile.label}") }
                        }
                    }
                }
                if (supported) {
                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it.take(64); error = "" },
                        label = { Text("Novo perfil") },
                        supportingText = { Text("Até 48 caracteres; no máximo 8 perfis.") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
                        colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                            focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            cursorColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            if (supported) TextButton(
                onClick = {
                if (onCreate(label)) onDismiss() else error = "Nome inválido, repetido ou limite de perfis atingido."
                },
                colors = actionColors,
            ) { Text("Criar e abrir") }
        },
        dismissButton = { TextButton(onClick = onDismiss, colors = actionColors) { Text("Fechar") } },
    )

    pendingDelete?.let { profile ->
        VexAlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Excluir ${profile.label}?") },
            text = {
                Text("O perfil deixará de aparecer agora. O WebView só pode apagar um perfil que já foi carregado depois que o processo do ReiVex terminar. A remoção ficará pendente e será solicitada na próxima inicialização.")
            },
            confirmButton = { TextButton(onClick = {
                pendingDelete = null
                onDelete(profile.id)
                onDismiss()
            }, colors = actionColors) { Text("Solicitar exclusão") } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }, colors = actionColors) { Text("Cancelar") } },
        )
    }
}

@Composable
internal fun BrowserProfileUnavailableScreen(
    profileLabel: String,
    reason: String,
    onUseDefault: () -> Unit,
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().padding(28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Perfil indisponível", style = MaterialTheme.typography.headlineSmall)
            Text(
                "$profileLabel: $reason Os dados do perfil padrão não serão usados como alternativa.",
                Modifier.padding(vertical = 16.dp),
                textAlign = TextAlign.Center,
            )
            Button(
                onClick = onUseDefault,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
            ) { Text("Usar perfil padrão") }
        }
    }
}
