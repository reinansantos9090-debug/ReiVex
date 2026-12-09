package com.reivex.browser.proxy

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.reivex.browser.settings.SettingsActionRow
import com.reivex.browser.settings.SettingsHeader
import com.reivex.browser.settings.SettingsSectionLabel
import com.reivex.browser.settings.SettingsToggleRow
import com.reivex.browser.ui.components.VexAlertDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DownloadProxySettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { DownloadProxySettingsStore(context) }
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(false) }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var authenticated by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf("") }
    // Do not save password in saved-instance state, previews, clipboard or logs.
    var password by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var confirmClear by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }

    fun change(operation: suspend () -> Unit) {
        if (loading) return
        loading = true
        scope.launch {
            try {
                operation()
                failed = false
                status = "Configuração aplicada às próximas tentativas."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (invalid: IllegalArgumentException) {
                failed = true
                status = invalid.message ?: "Confira os dados do proxy."
            } catch (_: Exception) {
                failed = true
                status = "Não foi possível salvar a configuração com segurança."
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(store) {
        try {
            val (active, restored) = withContext(Dispatchers.IO) { store.enabled() to store.read() }
            enabled = active
            host = restored?.host.orEmpty()
            port = restored?.port?.toString().orEmpty()
            authenticated = restored?.authenticated == true
            username = restored?.username.orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
            status = "Não foi possível abrir o proxy salvo. Limpe os dados do proxy para configurar de novo."
        } finally {
            loading = false
        }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background, topBar = {
        SettingsHeader("Proxy dos downloads", onBack = onBack)
    }) { insets ->
        Column(Modifier.fillMaxWidth().padding(insets).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
            SettingsSectionLabel(
                "Proxy HTTP",
                "Indisponível no motor restaurado. Downloads compatíveis ficam pausados se havia um proxy ativo. Desative e salve antes de retomar sem proxy.",
            )
            SettingsToggleRow(
                "Usar proxy nos downloads compatíveis",
                "Não pode ser ativado nesta versão. Desative e salve se desejar usar a conexão normal.",
                enabled,
                enabled = !loading && enabled,
                icon = Icons.Rounded.Router,
            ) { enabled = it }
            val field = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            OutlinedTextField(
                host, { host = it.take(253) }, label = { Text("Servidor ou IP") },
                modifier = field, singleLine = true, enabled = !loading,
            )
            OutlinedTextField(
                port, { port = it.take(5) }, label = { Text("Porta") },
                modifier = field, singleLine = true, enabled = !loading,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            SettingsToggleRow(
                "Autenticação do proxy",
                "Basic apenas em túneis HTTPS. O próprio proxy HTTP recebe essas credenciais sem TLS. Use somente um proxy confiável.",
                authenticated,
                enabled = !loading,
                icon = Icons.Rounded.Lock,
            ) {
                authenticated = it
                if (!it) {
                    username = ""
                    password = ""
                }
            }
            if (authenticated) {
                OutlinedTextField(
                    username, { username = it.take(128) }, label = { Text("Usuário do proxy") },
                    modifier = field, singleLine = true, enabled = !loading,
                )
                OutlinedTextField(
                    password, { password = it.take(256) }, label = { Text("Senha do proxy") },
                    supportingText = { Text("Vazio conserva a senha somente se o servidor, a porta e o usuário forem os mesmos.") },
                    modifier = field, singleLine = true, enabled = !loading,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
            }
            SettingsActionRow(
                "Salvar proxy", "Dados cifrados ficam neste aparelho.",
                enabled = !loading, icon = Icons.Rounded.Save,
            ) {
                val enteredHost = host
                val enteredPort = port
                val user = username.takeIf { authenticated }.orEmpty()
                val secret = password.takeIf { authenticated }.orEmpty()
                val needsAuthentication = authenticated
                val active = enabled
                change {
                    require(!active) { "O proxy está indisponível nesta versão. Desative-o antes de salvar." }
                    withContext(Dispatchers.IO) {
                        if (!active && enteredHost.isBlank() && enteredPort.isBlank()) {
                            store.disablePreservingConfig()
                        } else {
                            val address = DownloadProxyPolicy.parse(enteredHost, enteredPort, "", "")
                            val retained = if (needsAuthentication && secret.isEmpty()) {
                                store.read()?.takeIf { saved ->
                                    saved.host == address.host && saved.port == address.port && saved.username == user
                                }?.password
                            } else null
                            val actualSecret = secret.ifEmpty { retained.orEmpty() }
                            require(!needsAuthentication || user.isNotBlank() && actualSecret.isNotEmpty()) {
                                "Informe usuário e senha para autenticar no proxy."
                            }
                            store.save(active, DownloadProxyPolicy.parse(enteredHost, enteredPort, user, actualSecret))
                        }
                    }
                    password = ""
                }
            }
            SettingsActionRow("Limpar dados do proxy", "Desativa o proxy e apaga os dados locais.",
                enabled = !loading, icon = Icons.Rounded.DeleteOutline) { confirmClear = true }
            status?.let {
                Text(it, Modifier.padding(16.dp), color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground)
            }
        }
    }
    if (confirmClear) VexAlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Limpar a configuração do proxy?") },
        text = { Text("As próximas tentativas usarão a rota normal. Transferências em andamento mantêm sua rota.") },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancelar") } },
        confirmButton = {
            TextButton(onClick = {
                confirmClear = false
                change {
                    withContext(Dispatchers.IO) { store.clear() }
                    enabled = false
                    host = ""
                    port = ""
                    authenticated = false
                    username = ""
                    password = ""
                }
            }) { Text("Limpar") }
        },
    )
}
