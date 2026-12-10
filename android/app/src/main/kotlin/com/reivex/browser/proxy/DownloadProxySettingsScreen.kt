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
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.ManageAccounts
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
import com.reivex.browser.settings.SettingsRadioRow
import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.torrent.TorrentProxyScope
import com.reivex.browser.downloads.DownloadHttp
import com.reivex.browser.downloads.DownloadOkHttpConnection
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
    val torrentScope = remember(context) { TorrentProxyScope(context) }
    val profiles = remember(context) { BrowserProfileRepository(context).profiles() }
    var profileId by remember { mutableStateOf<String?>(null) }
    var protocol by remember { mutableStateOf(DownloadProxyProtocol.HTTP) }
    var selectScope by remember { mutableStateOf(false) }
    var selectProtocol by remember { mutableStateOf(false) }
    var torrentRequired by remember { mutableStateOf(false) }
    var testOpen by remember { mutableStateOf(false) }
    var testUrl by remember { mutableStateOf("") }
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
            } catch (error: DownloadProxyFailure) {
                failed = true
                status = error.message
            } catch (_: Exception) {
                failed = true
                status = "Não foi possível aplicar a configuração com segurança."
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(store, profileId) {
        loading = true
        status = null
        password = ""
        try {
            val selected = profileId
            val (active, restored) = withContext(Dispatchers.IO) { store.enabled(selected) to store.read(selected) }
            torrentRequired = withContext(Dispatchers.IO) { torrentScope.required() }
            protocol = restored?.protocol ?: DownloadProxyProtocol.HTTP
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
                "Conexões de transferência",
                "Abrange arquivos HTTP(S), HLS/DASH, Metalink e WebDAV. Uma regra do site pode definir sua própria rota. O perfil sem regra própria usa a configuração geral.",
            )
            SettingsActionRow(
                "Escopo",
                profiles.firstOrNull { it.id == profileId }?.label ?: "Geral",
                enabled = !loading, icon = Icons.Rounded.ManageAccounts,
            ) { selectScope = true }
            SettingsActionRow(
                "Protocolo",
                protocol.label,
                enabled = !loading, icon = Icons.Rounded.Router,
            ) { selectProtocol = true }
            SettingsToggleRow(
                if (profileId == null) "Ativar proxy geral" else "Ativar proxy deste perfil",
                "Salve para ativar. Se o proxy falhar, o ReiVex não tenta direto.",
                enabled,
                enabled = !loading,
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
            if (protocol != DownloadProxyProtocol.SOCKS4) SettingsToggleRow(
                "Autenticação do proxy",
                when (protocol) {
                    DownloadProxyProtocol.HTTP -> "Basic em túnel HTTPS. A senha é entregue sem TLS ao proxy HTTP; use uma rede e um proxy confiáveis."
                    DownloadProxyProtocol.HTTPS -> "Basic em túnel protegido por TLS até o proxy. Certificado válido é obrigatório."
                    DownloadProxyProtocol.SOCKS5 -> "A autenticação SOCKS5 envia usuário e senha sem TLS ao proxy. Use uma rede e um proxy confiáveis."
                    else -> ""
                },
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
            if (protocol == DownloadProxyProtocol.SOCKS4) {
                OutlinedTextField(username, { username = it.take(128) }, label = { Text("Identificador SOCKS4 (opcional)") },
                    modifier = field, singleLine = true, enabled = !loading,
                    supportingText = { Text("SOCKS4 não oferece autenticação com senha.") })
            } else if (authenticated) {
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
                val selected = profileId
                val type = protocol
                val user = username.takeIf { authenticated || type == DownloadProxyProtocol.SOCKS4 }.orEmpty()
                val secret = password.takeIf { authenticated && type != DownloadProxyProtocol.SOCKS4 }.orEmpty()
                val needsAuthentication = authenticated && type != DownloadProxyProtocol.SOCKS4
                val active = enabled
                change {
                    withContext(Dispatchers.IO) {
                        if (!active && enteredHost.isBlank() && enteredPort.isBlank()) {
                            store.disablePreservingConfig(selected)
                        } else {
                            val address = DownloadProxyPolicy.parse(enteredHost, enteredPort, "", "", type)
                            val retained = if (needsAuthentication && secret.isEmpty()) {
                                store.read(selected)?.takeIf { saved ->
                                    saved.host == address.host && saved.port == address.port && saved.username == user && saved.protocol == type
                                }?.password
                            } else null
                            val actualSecret = secret.ifEmpty { retained.orEmpty() }
                            require(!needsAuthentication || user.isNotBlank() && actualSecret.isNotEmpty()) {
                                "Informe usuário e senha para autenticar no proxy."
                            }
                            store.save(active, DownloadProxyPolicy.parse(enteredHost, enteredPort, user, actualSecret, type), selected)
                        }
                    }
                    password = ""
                }
            }
            SettingsActionRow(
                "Testar conexão", "Faz uma única consulta HEAD, sem cookies, sem baixar o arquivo e sem redirecionar.",
                enabled = !loading, icon = Icons.Rounded.Wifi,
            ) { testUrl = ""; testOpen = true }
            SettingsActionRow("Limpar dados deste escopo", "Apaga a configuração. Perfis sem regra própria usam a rota geral.",
                enabled = !loading, icon = Icons.Rounded.DeleteOutline) { confirmClear = true }
            SettingsSectionLabel("Escopos separados", "A exigência de proxy do P2P pode impedir sessões diretas.")
            SettingsSectionLabel(
                "Navegador e sessão privada",
                "O WebView usa a rede própria; a rota de downloads não se aplica às páginas. Checar link, SFTP, FTPS e outros utilitários também ficam fora deste proxy.",
            )
            SettingsToggleRow(
                "Exigir proxy para torrents",
                "O motor não oferece rota P2P sem conexão direta verificada. Pausa a admissão de novas sessões até desativar a exigência.",
                torrentRequired, enabled = !loading,
            ) { required -> change {
                try {
                    withContext(Dispatchers.IO) { torrentScope.save(required) }
                    torrentRequired = required
                } catch (blocked: IllegalStateException) {
                    throw DownloadProxyFailure(true, blocked.message ?: "Pause as sessões P2P existentes antes de configurar.")
                }
            } }
            status?.let {
                Text(it, Modifier.padding(16.dp), color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground)
            }
        }
    }
    if (confirmClear) VexAlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("Limpar a configuração do proxy?") },
        text = { Text("Apenas esta configuração será apagada. Transferências em andamento mantêm sua rota; perfis sem regra própria voltam a usar a configuração geral.") },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancelar") } },
        confirmButton = {
            TextButton(onClick = {
                confirmClear = false
                change {
                    val selected = profileId
                    withContext(Dispatchers.IO) { store.clear(selected) }
                    enabled = false
                    protocol = DownloadProxyProtocol.HTTP
                    host = ""
                    port = ""
                    authenticated = false
                    username = ""
                    password = ""
                }
            }) { Text("Limpar") }
        },
    )
    if (selectScope) VexAlertDialog(
        onDismissRequest = { selectScope = false },
        title = { Text("Escopo da conexão") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SettingsRadioRow("Geral", selected = profileId == null) { profileId = null; selectScope = false }
                profiles.forEach { entry ->
                    SettingsRadioRow(entry.label, selected = profileId == entry.id) { profileId = entry.id; selectScope = false }
                }
            }
        },
        confirmButton = { TextButton(onClick = { selectScope = false }) { Text("Fechar") } },
    )
    if (selectProtocol) VexAlertDialog(
        onDismissRequest = { selectProtocol = false },
        title = { Text("Protocolo do proxy") },
        text = {
            Column {
                DownloadProxyProtocol.entries.forEach { entry ->
                    SettingsRadioRow(entry.label, selected = protocol == entry) {
                        if (protocol != entry) password = ""
                        protocol = entry
                        selectProtocol = false
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { selectProtocol = false }) { Text("Fechar") } },
    )
    if (testOpen) VexAlertDialog(
        onDismissRequest = { testOpen = false },
        title = { Text("Testar a rota de proxy salva") },
        text = {
            OutlinedTextField(
                testUrl, { testUrl = it.take(2048) }, singleLine = true,
                label = { Text("Endereço HTTPS autorizado") },
                supportingText = { Text("Use um endereço de teste sem credenciais. Não testa o WebView ou o P2P.") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
        },
        dismissButton = { TextButton(onClick = { testOpen = false }) { Text("Cancelar") } },
        confirmButton = {
            TextButton(enabled = testUrl.isNotBlank(), onClick = {
                val target = testUrl
                val selected = profileId
                testOpen = false
                loading = true
                scope.launch {
                    try {
                        val code = withContext(Dispatchers.IO) {
                            val origin = DownloadHttp.validateUrl(target)
                            require(origin.scheme.equals("https", true) && origin.rawQuery == null && origin.rawFragment == null)
                            val proxy = store.openAttempt(selected) ?: throw DownloadProxyFailure(true, "Salve e ative uma rota antes do teste.")
                            proxy.use {
                                val connection = DownloadOkHttpConnection(origin.toURL(), proxy)
                                try {
                                    connection.requestMethod = "HEAD"
                                    connection.connectTimeout = 5_000
                                    connection.readTimeout = 5_000
                                    connection.responseCode
                                } finally { connection.disconnect() }
                            }
                        }
                        failed = code !in 200..299
                        status = if (failed) "A rota respondeu HTTP $code. O destino não confirmou sucesso."
                            else "A consulta HTTPS pela rota configurada recebeu resposta HTTP $code."
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: DownloadProxyFailure) {
                        failed = true; status = failure.message
                    } catch (_: IllegalArgumentException) {
                        failed = true; status = "Informe HTTPS sem parâmetros, fragmento ou credenciais."
                    } catch (_: Exception) {
                        failed = true; status = "Falha ao consultar pela rota de proxy. Nenhuma tentativa direta foi feita."
                    } finally {
                        loading = false
                    }
                }
            }) { Text("Testar") }
        },
    )
}
