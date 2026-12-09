package com.reivex.browser.downloads

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.reivex.browser.proxy.DownloadProxyPolicy
import com.reivex.browser.proxy.DownloadProxyProtocol
import com.reivex.browser.ui.components.VexAlertDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BrowserSiteDownloadRulesEditor(
    profileId: String, origin: String, canEdit: () -> Boolean, onSaved: () -> Unit, onClose: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { BrowserSiteDownloadRulesStore(context) }
    val scope = rememberCoroutineScope()
    var loaded by remember(origin, profileId) { mutableStateOf<BrowserSiteDownloadRule?>(null) }
    var loadFailed by remember(origin, profileId) { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(origin, profileId) {
        try { loaded = withContext(Dispatchers.IO) { store.read(profileId, origin) } ?: BrowserSiteDownloadRule() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { loadFailed = true }
    }
    val base = loaded
    if (base == null) {
        VexAlertDialog(onDismissRequest = onClose, title = { Text("Downloads deste site") },
            text = { Text(if (loadFailed) "A regra salva não pôde ser lida. Remova-a somente se quiser desativá-la."
                else "Carregando…") },
            confirmButton = {
                if (loadFailed) TextButton(enabled = !busy, onClick = {
                    if (!canEdit()) return@TextButton
                    busy = true
                    scope.launch {
                        try { withContext(Dispatchers.IO) { store.write(profileId, origin, BrowserSiteDownloadRule()) }; onSaved() }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { error = "Não foi possível remover a regra." }
                        finally { busy = false }
                    }
                }) { Text(if (error.isBlank()) "Remover regra" else error) }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Voltar") } })
        return
    }
    var connections by remember(base) { mutableStateOf(base.connections?.toString().orEmpty()) }
    var rate by remember(base) { mutableStateOf(base.rateKiB?.toString().orEmpty()) }
    var userAgent by remember(base) { mutableStateOf(base.downloadUserAgent.orEmpty()) }
    var destination by remember(base) { mutableStateOf(base.destination) }
    var folderName by remember(base) { mutableStateOf<String?>(null) }
    var magnet by remember(base) { mutableStateOf(base.blockMagnetHandoff) }
    var omitCookies by remember(base) { mutableStateOf(base.omitProfileCookies) }
    var proxyEnabled by remember(base) { mutableStateOf(base.proxy != null) }
    var protocol by remember(base) { mutableStateOf(base.proxy?.protocol ?: DownloadProxyProtocol.HTTP) }
    var proxyMenu by remember { mutableStateOf(false) }
    var address by remember(base) { mutableStateOf(base.proxy?.host.orEmpty()) }
    var port by remember(base) { mutableStateOf(base.proxy?.port?.toString().orEmpty()) }
    var username by remember(base) { mutableStateOf(base.proxy?.username.orEmpty()) }
    var password by remember(base) { mutableStateOf(base.proxy?.password.orEmpty()) }
    LaunchedEffect(destination) {
        folderName = withContext(Dispatchers.IO) { destination?.let { downloadTreeName(context, it) } }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && canEdit()) {
            busy = true
            scope.launch {
                try {
                    require(DownloadCustomCategoryPolicy.safeTreeText(uri.toString()))
                    withContext(Dispatchers.IO) { persistDownloadTree(context, uri) }
                    destination = uri.toString(); error = ""
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = "Escolha uma pasta local com acesso persistente de leitura e gravação." }
                finally { busy = false }
            }
        }
    }
    VexAlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("Downloads deste site") },
        text = {
            Column(Modifier.heightIn(max = 470.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(origin, style = MaterialTheme.typography.titleSmall)
                Text("Vale para novos downloads iniciados neste perfil e nesta origem HTTPS. Não configura o WebView, outros perfis, a sessão privada ou o motor de torrents.")
                OutlinedTextField(connections, { connections = it.filter(Char::isDigit).take(2) },
                    label = { Text("Conexões para este servidor") }, supportingText = {
                        Text("1, 2, 4, 8 ou 16. Vazio herda os limites gerais.")
                    }, singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                OutlinedTextField(rate, { rate = it.filter(Char::isDigit).take(4) },
                    label = { Text("Limite compartilhado (KiB/s)") }, supportingText = {
                        Text("64, 128, 256, 512, 1024 ou 2048. Vazio herda os limites gerais.")
                    }, singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                OutlinedTextField(userAgent, { userAgent = it.take(BrowserCustomUserAgent.MAX_LENGTH) },
                    label = { Text("User-Agent dos downloads desta origem") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                RuleCheckbox("Não enviar os cookies do perfil para esta origem no download", omitCookies, !busy) { omitCookies = it }
                RuleCheckbox("Bloquear abertura de links magnet desta página", magnet, !busy) { magnet = it }
                Text(folderName ?: if (destination == null) "Sem pasta própria" else "Pasta sem acesso confirmado.")
                Row {
                    TextButton(enabled = !busy, onClick = {
                        runCatching { picker.launch(null) }.onFailure { error = "Não foi possível abrir o seletor de pastas." }
                    }) { Text("Escolher pasta") }
                    if (destination != null) TextButton(enabled = !busy, onClick = {
                        destination = null
                    }) { Text("Usar padrão") }
                }
                RuleCheckbox("Usar proxy próprio para arquivos HTTP(S) deste site", proxyEnabled, !busy) { proxyEnabled = it }
                if (proxyEnabled) {
                    Text("O proxy vale para arquivos diretos e não é aplicado a torrents ou ao navegador. Transmissões que não puderem usar essa rota não serão baixadas diretamente.")
                    Column {
                        TextButton(enabled = !busy, onClick = { proxyMenu = true }) { Text("Protocolo: ${protocol.label}") }
                        DropdownMenu(proxyMenu, { proxyMenu = false }) {
                            DownloadProxyProtocol.entries.forEach { item ->
                                DropdownMenuItem(text = { Text(item.label) }, onClick = {
                                    protocol = item; proxyMenu = false
                                    if (item == DownloadProxyProtocol.SOCKS4) password = ""
                                })
                            }
                        }
                    }
                    OutlinedTextField(address, { address = it.take(253) }, label = { Text("Servidor do proxy") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                    OutlinedTextField(port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Porta") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                    OutlinedTextField(username, { username = it.take(128) }, label = { Text("Usuário (opcional)") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                    if (protocol != DownloadProxyProtocol.SOCKS4)
                        OutlinedTextField(password, { password = it.take(256) }, label = { Text("Senha do proxy (opcional)") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                }
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                if (!canEdit()) return@TextButton
                val rule = try {
                    val cap = connections.takeIf(String::isNotBlank)?.toIntOrNull()
                    val speed = rate.takeIf(String::isNotBlank)?.toIntOrNull()
                    require(connections.isBlank() || cap != null && cap > 0 && cap in downloadHostConnectionChoices) {
                        "Escolha um limite de conexões disponível."
                    }
                    require(rate.isBlank() || speed != null && speed in downloadDomainRateChoicesKiB) {
                        "Escolha um limite de velocidade disponível."
                    }
                    val ua = BrowserCustomUserAgent.validate(userAgent)
                    require(userAgent.isBlank() || ua != null) { "Informe um User-Agent válido." }
                    BrowserSiteDownloadRule(cap, speed, ua, destination, magnet,
                        if (proxyEnabled) DownloadProxyPolicy.parse(address, port, username, password, protocol) else null,
                        omitCookies)
                } catch (invalid: IllegalArgumentException) {
                    error = invalid.message ?: "Confira os campos da regra."
                    return@TextButton
                }
                busy = true
                scope.launch {
                    try { withContext(Dispatchers.IO) { store.write(profileId, origin, rule) }; onSaved() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { error = "Não foi possível salvar a regra. Confira a pasta e o perfil." }
                    finally { busy = false }
                }
            }) { Text("Salvar") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Voltar") } },
    )
}

@Composable
private fun RuleCheckbox(label: String, value: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(value, onCheckedChange = onChange, enabled = enabled)
        TextButton(enabled = enabled, onClick = { onChange(!value) }) { Text(label) }
    }
}
