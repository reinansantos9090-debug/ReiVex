package com.reivex.browser.filehub.peer

import com.reivex.browser.ui.components.VexAlertDialog
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.reivex.browser.filehub.ExplicitNearbyClipboard
import com.reivex.browser.nearby.NearbySecurityPolicy
import com.reivex.browser.nearby.NearbyQueueStatus
import com.reivex.browser.nearby.NearbyDeviceIdentityPolicy
import com.reivex.browser.nearby.NearbyDeviceIdentityStore
import com.reivex.browser.nearby.NearbyTransferStore
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.net.ssl.SSLException

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NearbyPeerScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val localIdentity = remember(app) { NearbyDeviceIdentityStore(app).read() }
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var ownText by remember { mutableStateOf("") }
    var active by remember { mutableStateOf<NearbyPeer?>(null) }
    var paired by remember { mutableStateOf(false) }
    var awaitingApproval by remember { mutableStateOf<NearbyPeerAddress?>(null) }
    var reading by remember { mutableStateOf<String?>(null) }
    var offers by remember { mutableStateOf(emptyList<NearbyPeerOffer>()) }
    var queueStatus by remember { mutableStateOf<NearbyQueueStatus?>(null) }
    var chosenFile by remember { mutableStateOf<Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    val selectFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { chosenFile = it }

    fun leave() {
        active?.stop()
        onBack()
    }
    BackHandler(onBack = ::leave)
    // This client only makes outbound requests on deliberate actions. Dispose
    // transport (and its in-memory token) when the connection screen leaves.
    DisposableEffect(active) {
        val instance = active
        onDispose { instance?.stop() }
    }

    fun resetPeer() {
        active?.stop()
        active = null
        paired = false
        offers = emptyList()
        queueStatus = null
        ownText = ""
        link = ""
        pin = ""
        code = ""
        reading = null
        chosenFile = null
    }

    fun runJob(action: suspend () -> String) {
        if (busy) return
        busy = true
        feedback = ""
        scope.launch {
            try {
                feedback = action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: NearbyPeerSessionEnded) {
                resetPeer()
                feedback = "A conexão expirou ou foi encerrada. Solicite um novo QR ou código no outro aparelho."
            } catch (_: NearbyPeerQueueStatusNotAllowed) {
                queueStatus = null
                feedback = "O aparelho anfitrião não autorizou a consulta de status da fila, ou revogou a permissão."
            } catch (_: NearbyPeerQueueStatusThrottled) {
                feedback = "Aguarde alguns segundos antes de consultar o status novamente."
            } catch (_: SSLException) {
                if (paired) resetPeer()
                feedback = "Certificado ou identidade do aparelho não conferem. Confira a impressão no telefone que iniciou a sessão."
            } catch (_: Exception) {
                feedback = "Não foi possível concluir. Confira a sessão, o arquivo e a rede Wi‑Fi."
            } finally {
                busy = false
            }
        }
    }

    val cameraPreview = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) runJob {
            val value = withContext(Dispatchers.Default) { nearbyQrLink(bitmap) }
            if (value != null) {
                link = value
                pin = ""
                code = ""
                "QR lido. Confira a identidade do aparelho."
            } else {
                "Não consegui ler o QR. Aproxime a câmera e tente de novo ou cole o endereço."
            }
        }
    }
    fun openPairingCamera() {
        runCatching { cameraPreview.launch(null) }.onFailure {
            feedback = "Não foi possível abrir a câmera. Cole o link exibido no outro aparelho."
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) openPairingCamera() else feedback = "Câmera não autorizada. Você ainda pode colar o link."
    }

    Column(Modifier.fillMaxSize()) {
        VexScreenHeader("Conectar a outro ReiVex", "Conexão local criptografada", onBack = ::leave)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!paired) item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    VexSectionLabel("Parear aparelho", "Use os dados exibidos no ReiVex que iniciou a sessão.")
                    Text("Confira a impressão digital antes de aprovar. Não use códigos ou links recebidos de pessoas desconhecidas.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(link, { link = it.take(512) }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Link ou endereço HTTPS") }, singleLine = true, enabled = !busy)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            ExplicitNearbyClipboard.text(app, 512)?.let { link = it } ?: run { feedback = "Nenhum link para colar." }
                        }, enabled = !busy) { Text("Colar link") }
                        TextButton(onClick = {
                            if (app.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openPairingCamera()
                            else cameraPermission.launch(Manifest.permission.CAMERA)
                        }, enabled = !busy) { Text("Ler QR") }
                    }
                    OutlinedTextField(pin, { pin = it.take(128) }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Impressão SHA-256 (se não vier no link)") }, singleLine = true, enabled = !busy)
                    OutlinedTextField(code, { code = it.take(128) }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Código de pareamento") }, singleLine = true, enabled = !busy,
                        visualTransformation = PasswordVisualTransformation())
                    Button(onClick = {
                        val parsed = NearbyPeerAddress.parse(link, pin)
                        if (parsed == null) feedback = "Confira o endereço HTTPS e a impressão de 64 dígitos."
                        else if ((code.trim().ifBlank { parsed.code.orEmpty() }).length < 6) feedback = "Informe o código de pareamento."
                        else awaitingApproval = parsed
                    }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(if (busy) "Conectando…" else "Verificar identidade")
                    }
                }
            } else {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    VexSectionLabel("Aparelho pareado", "Transfira apenas itens escolhidos por você nesta sessão.")
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            val instance = active ?: return@TextButton
                            runJob {
                                offers = withContext(Dispatchers.IO) { instance.list() }
                                "Itens atualizados."
                            }
                        }, enabled = !busy) { Text("Atualizar arquivos") }
                        TextButton(onClick = {
                            val instance = active
                            runJob {
                                try { withContext(Dispatchers.IO) { instance?.disconnect() } }
                                finally { resetPeer() }
                                "Sessão encerrada."
                            }
                        }, enabled = !busy) { Text("Desconectar") }
                    }
                    VexSectionLabel("Status da fila", "Consulta manual; só mostra totais agregados e velocidade medida, se o anfitrião autorizar.")
                    TextButton(onClick = {
                        val instance = active ?: return@TextButton
                        runJob {
                            val status = withContext(Dispatchers.IO) { instance.queueStatus() }
                            queueStatus = status
                            "Status atualizado nesta sessão."
                        }
                    }, enabled = !busy) { Text("Consultar status da fila") }
                    queueStatus?.let { status ->
                        Text("Resultado da última consulta manual", style = MaterialTheme.typography.bodySmall)
                        Text("Ativos ${status.active} · aguardando ${status.queued} · finalizando ${status.finishing}")
                        Text("Pausados ${status.paused} · concluídos ${status.completed} · falhas ${status.failed} · cancelados ${status.cancelled}")
                        Text(status.bytesPerSecond?.let { "Velocidade medida $it bytes/s" } ?: "Velocidade medida indisponível",
                            style = MaterialTheme.typography.bodySmall)
                    } ?: Text("Ainda não consultado.", style = MaterialTheme.typography.bodySmall)
                    VexSectionLabel("Enviar arquivo", "O arquivo é enviado somente após sua confirmação.")
                    TextButton(onClick = { selectFile.launch(arrayOf("*/*")) }, enabled = !busy) { Text("Escolher arquivo") }
                    if (chosenFile != null) Button(onClick = {
                        val item = chosenFile ?: return@Button
                        val instance = active ?: return@Button
                        runJob {
                            withContext(Dispatchers.IO) {
                                val resolver = app.contentResolver
                                val info = resolver.query(item,
                                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { row ->
                                    if (!row.moveToFirst()) null else {
                                        val name = row.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                        val size = row.getColumnIndex(OpenableColumns.SIZE)
                                        if (size < 0 || row.isNull(size)) null else
                                            (if (name >= 0) row.getString(name).orEmpty() else "Arquivo") to row.getLong(size)
                                    }
                                } ?: error("Missing file length")
                                instance.upload(info.first, info.second) { resolver.openInputStream(item) }
                            }
                            chosenFile = null
                            "Arquivo enviado."
                        }
                    }, enabled = !busy) { Text("Enviar arquivo selecionado") }
                    OutlinedTextField(ownText, { ownText = it.take(NearbySecurityPolicy.MAX_TEXT_BYTES) },
                        modifier = Modifier.fillMaxWidth(), label = { Text("Texto ou link para enviar") }, minLines = 2, enabled = !busy)
                    Button(onClick = {
                        val instance = active ?: return@Button
                        val message = ownText
                        runJob {
                            withContext(Dispatchers.IO) { instance.sendText(message) }
                            ownText = ""
                            "Texto enviado."
                        }
                    }, enabled = !busy && ownText.isNotBlank()) { Text("Enviar texto") }
                    VexSectionLabel("Conteúdo recebido", "Itens oferecidos pelo aparelho pareado.")
                    if (offers.isEmpty()) Text("Nenhum item oferecido nesta sessão.")
                    }
                }
                items(offers, key = { it.id }) { offer ->
                    ListItem(headlineContent = { Text(offer.name) }, supportingContent = {
                        Text(if (offer.kind == "file") "Arquivo" else "Texto ou link")
                    }, trailingContent = {
                        if (offer.kind != "file") {
                            TextButton(onClick = { reading = offer.text }, enabled = !busy && !offer.text.isNullOrBlank()) { Text("Ler") }
                        } else {
                            TextButton(onClick = {
                                val instance = active ?: return@TextButton
                                val size = offer.bytes ?: return@TextButton
                                runJob {
                                    withContext(Dispatchers.IO) {
                                        val store = NearbyTransferStore(app)
                                        val target = store.reserveUpload(offer.name, size, "ReiVex conectado")
                                            ?: error("File quota")
                                        var complete = false
                                        try {
                                            target.temporaryFile.outputStream().use { out -> instance.fetch(offer, out) }
                                            complete = store.commitUpload(target) != null
                                            if (!complete) error("Could not save file")
                                        } finally {
                                            if (!complete) store.cancelUpload(target)
                                        }
                                    }
                                    "Arquivo recebido. Exporte em Entre dispositivos → Recebidos."
                                }
                            }, enabled = !busy) { Text("Receber") }
                        }
                    }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
                }
            }
            if (feedback.isNotEmpty()) item { Text(feedback, color = if (feedback.startsWith("Não") || feedback.startsWith("Confira")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }

    awaitingApproval?.let { address ->
        var shareCustomName by remember(address) { mutableStateOf(false) }
        VexAlertDialog(onDismissRequest = { awaitingApproval = null },
            title = { Text("A impressão confere?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Compare com a impressão mostrada no aparelho que iniciou a sessão.")
                    SelectionContainer { Text(address.fingerprint.chunked(4).joinToString(" ").uppercase()) }
                    if (localIdentity.name.isNotBlank()) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Checkbox(checked = shareCustomName, onCheckedChange = { shareCustomName = it })
                            Text("Enviar “${localIdentity.name}” a este aparelho ao parear")
                        }
                    }
                    Text(
                        if (shareCustomName) "O nome será enviado somente depois desta confirmação, pela conexão TLS que confere com a impressão acima. O ícone permanece local."
                        else "Sem marcar a opção, será enviado apenas o identificador genérico ReiVex Android. O ícone permanece local.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    awaitingApproval = null
                    val identity = code.trim().ifBlank { address.code.orEmpty() }
                    val currentLocalIdentity = NearbyDeviceIdentityStore(app).read()
                    if (shareCustomName && currentLocalIdentity.name != localIdentity.name) {
                        feedback = "O nome deste aparelho mudou. Revise a identificação e pareie novamente."
                        return@Button
                    }
                    val outgoingDeviceLabel = NearbyDeviceIdentityPolicy.pairingLabel(currentLocalIdentity, shareCustomName)
                    val instance = runCatching { NearbyPeer(address) }.getOrNull()
                    if (instance == null) {
                        feedback = "Não foi possível iniciar o transporte criptografado."
                        return@Button
                    }
                    active = instance
                    runJob {
                        try {
                            offers = withContext(Dispatchers.IO) {
                                instance.pair(identity, outgoingDeviceLabel)
                                instance.list()
                            }
                            paired = true
                            pin = ""
                            code = ""
                            link = ""
                            "Sessão segura iniciada."
                        } catch (error: Exception) {
                            instance.stop()
                            active = null
                            throw error
                        }
                    }
                }) { Text(if (shareCustomName) "Confirmar e enviar nome" else "A impressão é a mesma") }
            },
            dismissButton = { TextButton(onClick = { awaitingApproval = null }) { Text("Cancelar") } },
        )
    }
    reading?.let { value ->
        VexAlertDialog(onDismissRequest = { reading = null }, title = { Text("Texto compartilhado") },
            text = { SelectionContainer { Text(value, Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) } },
            confirmButton = { TextButton(onClick = { ExplicitNearbyClipboard.copy(app, "Texto", value); reading = null }) { Text("Copiar") } },
            dismissButton = { TextButton(onClick = { reading = null }) { Text("Fechar") } },
        )
    }
}
