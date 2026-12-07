package com.reivex.browser.nearby

import androidx.compose.foundation.background
import com.reivex.browser.ui.components.VexAlertDialog
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.reivex.browser.filehub.ExplicitNearbyClipboard
import com.reivex.browser.filehub.NearbyFolderArchiveLimit
import com.reivex.browser.filehub.PreparedNearbyFolder
import com.reivex.browser.filehub.prepareNearbyFolder
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.ui.components.LocalPairingQr
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun LocalTransferScreen(onBack: () -> Unit, onConnectToPeer: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val initialized by produceState<Result<NearbyTransferStore>?>(null, context) {
        value = withContext(Dispatchers.IO) {
            try {
                Result.success(NearbyTransferStore(context))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        }
    }
    val store = initialized?.getOrNull()
    if (store != null) {
        LocalTransferScreenContent(onBack, onConnectToPeer, store)
    } else {
        BackHandler(onBack = onBack)
        Column(Modifier.fillMaxSize()) {
            VexScreenHeader("Entre dispositivos", onBack = onBack)
            Text(
                if (initialized == null) "Carregando transferências…" else "Não foi possível abrir o histórico local.",
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun LocalTransferScreenContent(
    onBack: () -> Unit, onConnectToPeer: () -> Unit, store: NearbyTransferStore,
) {
    val context = LocalContext.current.applicationContext
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val catalog = remember { NearbyShareCatalog() }
    val identityStore = remember(context) { NearbyDeviceIdentityStore(context) }
    var localIdentity by remember(context) { mutableStateOf(identityStore.read()) }
    var identityEditorOpen by remember { mutableStateOf(false) }
    var pendingQueueStatusGrant by remember { mutableStateOf<String?>(null) }
    var editingIdentityName by remember { mutableStateOf("") }
    var editingIdentityIcon by remember { mutableStateOf(NearbyDeviceIdentityPolicy.DEFAULT_ICON_ID) }
    val hostState = remember { mutableStateOf<NearbyNetworkHost?>(null) }
    var preparedTlsIdentity by remember { mutableStateOf<NearbyTlsIdentity?>(null) }
    var preparingTlsIdentity by remember { mutableStateOf(false) }
    var wifiChoices by remember { mutableStateOf<List<NearbyWifiChoice>>(emptyList()) }
    var selectedKey by remember { mutableStateOf<String?>(null) }
    var nearbyDiscoveryEnabled by remember { mutableStateOf(false) }
    var discoveryGeneration by remember { mutableStateOf(0) }
    var discoveredEndpoints by remember { mutableStateOf(emptyList<NearbyDiscoveredEndpoint>()) }
    var offers by remember { mutableStateOf(catalog.all()) }
    var sessions by remember { mutableStateOf(emptyList<NearbyDeviceSession>()) }
    var history by remember(store) { mutableStateOf(emptyList<NearbyHistoryEntry>()) }
    var receivedFiles by remember(store) { mutableStateOf(emptyList<NearbyReceivedFile>()) }
    val storeRefresh = remember(store) { Channel<Unit>(Channel.CONFLATED) }
    val hostStart = remember { NearbyHostStartEpoch() }
    var shareText by remember { mutableStateOf("") }
    val preparedFolders = remember { mutableMapOf<String, PreparedNearbyFolder>() }
    var preparingFolder by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var showStartWarning by remember { mutableStateOf(false) }
    var isStarting by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<NearbyReceivedFile?>(null) }
    var pendingCertificatePem by remember { mutableStateOf<String?>(null) }
    var pairingRefresh by remember { mutableStateOf(0) }
    var pendingDeleteFile by remember { mutableStateOf<NearbyReceivedFile?>(null) }
    var shownMessage by remember { mutableStateOf<String?>(null) }
    var visibleFiles by remember { mutableStateOf(20) }
    var visibleHistory by remember { mutableStateOf(30) }
    var activePanel by rememberSaveable { mutableStateOf("devices") }
    val contentScrollState = rememberScrollState()
    LaunchedEffect(activePanel) { contentScrollState.scrollTo(0) }
    val screenStarted = remember(lifecycleOwner) { AtomicBoolean(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }

    var screenResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }

    val host = hostState.value
    val selectedNetwork = wifiChoices.firstOrNull { it.key == selectedKey }
    val pairingUrl = remember(host, pairingRefresh) { host?.pairingUrl.orEmpty() }
    val pairingCode = remember(host, pairingRefresh) { host?.pairingCode.orEmpty() }
    val pairingToken = remember(host, pairingRefresh) { host?.pairingToken.orEmpty() }

    LaunchedEffect(store, storeRefresh) {
        for (ignored in storeRefresh) {
            if (!screenStarted.get()) continue
            try {
                val snapshot = withContext(Dispatchers.IO) { store.snapshot() }
                if (screenStarted.get()) {
                    history = snapshot.first
                    receivedFiles = snapshot.second
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.w("ReiVexNearby", "Falha ao ler o histórico local: ${failure.javaClass.simpleName}")
                if (screenStarted.get()) message = "O histórico local não pôde ser lido. Os dados foram preservados."
            }
        }
    }

    fun refreshStore() {
        storeRefresh.trySend(Unit)
    }

    fun stopHost() {
        hostStart.invalidate()
        nearbyDiscoveryEnabled = false
        discoveredEndpoints = emptyList()
        hostState.value?.close()
        hostState.value = null
        sessions = emptyList()
        shownMessage = null
        store.clearSessionText()
        refreshStore()
    }

    fun refreshNetworks() {
        wifiChoices = runCatching { NearbyWifiNetworks.current(context) }
            .onFailure { message = "Não foi possível ler as redes Wi‑Fi atuais." }
            .getOrDefault(emptyList())
        if (selectedKey !in wifiChoices.map { it.key }) selectedKey = null
    }

    DisposableEffect(host, nearbyDiscoveryEnabled, selectedNetwork?.key, screenResumed) {
        val generation = discoveryGeneration + 1
        discoveryGeneration = generation
        val discovery = if (nearbyDiscoveryEnabled && screenResumed && selectedNetwork != null) runCatching {
            NearbyNsdSession.start(
                context = context,
                network = selectedNetwork.network,
                localAddress = selectedNetwork.address,
                prefixLength = selectedNetwork.prefixLength,
                localPort = host?.http?.port,
                onEndpointsChanged = { endpoints ->
                    mainHandler.post {
                        if (discoveryGeneration == generation && screenResumed && nearbyDiscoveryEnabled &&
                            hostState.value === host) discoveredEndpoints = endpoints
                    }
                },
                onError = { reason ->
                    mainHandler.post {
                        if (discoveryGeneration == generation && screenResumed && nearbyDiscoveryEnabled &&
                            hostState.value === host) message = reason
                    }
                },
            )
        }.onFailure {
            message = "Não foi possível iniciar a descoberta local nesta rede."
        }.getOrNull() else null
        onDispose {
            if (discoveryGeneration == generation) discoveryGeneration = generation + 1
            discovery?.close()
            discoveredEndpoints = emptyList()
        }
    }
    LaunchedEffect(selectedNetwork?.key, host != null) {
        if (host != null) {
            preparedTlsIdentity = null
            return@LaunchedEffect
        }
        preparedTlsIdentity = null
        val choice = selectedNetwork ?: return@LaunchedEffect
        preparingTlsIdentity = true
        try {
            preparedTlsIdentity = withContext(Dispatchers.IO) { NearbyTlsIdentity.create(choice.address) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            message = error.message ?: "Não foi possível preparar o certificado TLS local."
        } finally {
            preparingTlsIdentity = false
        }
    }

    val openFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        coroutineScope.launch {
            val added = withContext(Dispatchers.IO) { uris.count { uri -> addFileOffer(context, catalog, uri) } }
            offers = catalog.all()
            message = if (added > 0) "$added arquivo(s) autorizado(s) para esta sessão." else "Nenhum arquivo elegível foi adicionado."
        }
    }
    val openFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && !preparingFolder) {
            preparingFolder = true
            coroutineScope.launch {
                try {
                    val archive = prepareNearbyFolder(context, uri)
                    val offer = catalog.addFile(archive.name, archive.bytes, "application/zip") { archive.open() }
                    if (offer == null) {
                        archive.dispose()
                        message = "Não há espaço para mais itens nesta sessão."
                    } else {
                        preparedFolders[offer.id] = archive
                        offers = catalog.all()
                        message = "Pasta preparada como ZIP, com a estrutura original."
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: NearbyFolderArchiveLimit) {
                    message = "Esta pasta excede o limite de tamanho, profundidade ou número de itens."
                } catch (_: Exception) {
                    message = "Não foi possível preparar a pasta. Confira os nomes e as permissões."
                } finally {
                    preparingFolder = false
                }
            }
        }
    }
    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { destination ->
        val source = pendingExport
        pendingExport = null
        if (destination == null || source == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(destination, "wt")?.use { output ->
                        source.file.inputStream().use { input -> input.copyTo(output) }
                    } ?: error("Não foi possível abrir o destino escolhido.")
                }
            }
            message = if (result.isSuccess) "Arquivo exportado para o destino escolhido." else "Falha ao exportar o arquivo privado."
        }
    }
    val exportCertificate = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { destination ->
        val pem = pendingCertificatePem
        pendingCertificatePem = null
        if (destination == null || pem == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(destination, "wt")?.use { output ->
                        output.write(pem.toByteArray(Charsets.US_ASCII))
                    } ?: error("Não foi possível abrir o destino escolhido.")
                }
            }
            message = if (result.isSuccess) "Certificado público exportado. Ele corresponde à rede e à impressão digital exibidas; a chave privada não foi incluída." else "Não foi possível exportar o certificado público."
        }
    }

    LaunchedEffect(Unit) { refreshNetworks(); refreshStore() }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) screenResumed = true
            if (event == Lifecycle.Event.ON_PAUSE) screenResumed = false
            if (event == Lifecycle.Event.ON_START) {
                screenStarted.set(true)
                refreshNetworks()
                refreshStore()
            }
            if (event == Lifecycle.Event.ON_STOP) {
                screenStarted.set(false)
                val wasHosting = hostState.value != null
                stopHost()
                if (wasHosting) message = "Sessão encerrada ao sair do ReiVex."
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            screenStarted.set(false)
            stopHost()
            preparedFolders.values.forEach { it.dispose() }
            preparedFolders.clear()
        }
    }

    BackHandler {
        stopHost()
        onBack()
    }

    pendingDeleteFile?.let { item ->
        VexAlertDialog(
            onDismissRequest = { pendingDeleteFile = null },
            title = { Text("Apagar arquivo recebido?") },
            text = { Text("O ReiVex apagará a cópia privada de ${item.name}. As cópias já exportadas não serão apagadas.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingDeleteFile = null
                    coroutineScope.launch {
                        val removed = withContext(Dispatchers.IO) { store.deleteReceivedFile(item.id) }
                        refreshStore()
                        message = if (removed) "Arquivo removido." else "Não foi possível remover o arquivo."
                    }
                }) { Text("Apagar") }
            },
            dismissButton = { TextButton(onClick = { pendingDeleteFile = null }) { Text("Cancelar") } },
        )
    }
    shownMessage?.let { text ->
        VexAlertDialog(
            onDismissRequest = { shownMessage = null },
            title = { Text("Texto recebido nesta sessão") },
            text = {
                Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                    SelectionContainerText(text, monospace = false)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (ExplicitNearbyClipboard.copy(context, "Texto recebido", text)) message = "Texto copiado."
                    shownMessage = null
                }) { Text("Copiar") }
            },
            dismissButton = { TextButton(onClick = { shownMessage = null }) { Text("Fechar") } },
        )
    }

    if (identityEditorOpen) {
        VexAlertDialog(
            onDismissRequest = { identityEditorOpen = false },
            title = { Text("Identificação local") },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("Nome opcional. Se ficar vazio, aparece “${NearbyDeviceIdentityPolicy.DEFAULT_DISPLAY_NAME}”.")
                    OutlinedTextField(
                        value = editingIdentityName,
                        onValueChange = { editingIdentityName = it.take(128) },
                        label = { Text("Nome deste aparelho") },
                        supportingText = { Text("Até ${NearbyDeviceIdentityPolicy.MAX_NAME_CODE_POINTS} caracteres; controles invisíveis são removidos.") },
                        singleLine = true,
                    )
                    Text("Ícone local", style = MaterialTheme.typography.titleSmall)
                    NearbyDeviceIdentityPolicy.availableIcons.forEach { option ->
                        Row(
                            Modifier.fillMaxWidth().selectable(
                                selected = editingIdentityIcon == option.id,
                                onClick = { editingIdentityIcon = option.id },
                            ).padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = editingIdentityIcon == option.id,
                                onClick = { editingIdentityIcon = option.id },
                            )
                            Icon(nearbyIdentityIcon(option.id), contentDescription = null)
                            Text(option.label, Modifier.padding(start = 8.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    localIdentity = identityStore.write(editingIdentityName, editingIdentityIcon)
                    identityEditorOpen = false
                }) { Text("Salvar") }
            },
            dismissButton = { TextButton(onClick = { identityEditorOpen = false }) { Text("Cancelar") } },
        )
    }

    if (showStartWarning) {
        VexAlertDialog(
            onDismissRequest = { showStartWarning = false },
            title = { Text("Conexão TLS na rede local") },
            text = {
                Text("Os dados serão protegidos por TLS com um certificado próprio desta sessão. O ReiVex não usa HTTP como alternativa. Confira a impressão digital por QR ou por outro canal confiável; não ignore avisos de certificado no navegador. O servidor escuta no endereço IPv4 privado escolhido e restringe clientes à sub-rede quando disponível. Encerre ao sair ou se a rede mudar.")
            },
            confirmButton = {
                Button(onClick = {
                    showStartWarning = false
                    val choice = selectedNetwork ?: return@Button
                    val tlsIdentity = preparedTlsIdentity ?: run {
                        message = "A identidade TLS ainda está sendo preparada."
                        return@Button
                    }
                    isStarting = true
                    message = null
                    val attempt = hostStart.begin()
                    val textEpoch = store.sessionTextEpoch()
                    coroutineScope.launch {
                        val createdRef = AtomicReference<NearbyNetworkHost?>(null)
                        val stoppedReason = AtomicReference<String?>(null)
                        try {
                            val result = withContext(NonCancellable + Dispatchers.IO) {
                                runCatching {
                                    NearbyNetworkHost.start(
                                        context = context,
                                        choice = choice,
                                        catalog = catalog,
                                        store = store,
                                        tlsIdentity = tlsIdentity,
                                        textEpoch = textEpoch,
                                        onSessionsChanged = { snapshot -> mainHandler.post {
                                            if (hostState.value === createdRef.get()) {
                                                sessions = snapshot
                                                pairingRefresh++
                                            }
                                        } },
                                        onTransferChanged = { mainHandler.post { if (hostState.value === createdRef.get()) refreshStore() } },
                                        onStopped = { reason ->
                                            stoppedReason.set(reason)
                                            mainHandler.post {
                                                val expected = createdRef.get()
                                                if (expected != null && hostState.value === expected) {
                                                    stopHost()
                                                    message = reason
                                                }
                                            }
                                        },
                                        queueStatusSnapshot = { NearbyQueueStatusPolicy.snapshot(DownloadSnapshots.items.value) },
                                    ).also(createdRef::set)
                                }
                            }
                            isStarting = false
                            result.onSuccess { created ->
                                val canInstall = hostStart.isCurrent(attempt) && screenStarted.get() &&
                                    lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                                    created.isRunning && stoppedReason.get() == null
                                if (canInstall) {
                                    hostState.value = created
                                    preparedTlsIdentity = null
                                    sessions = created.sessions()
                                    refreshStore()
                                    if (!created.isRunning) {
                                        stopHost()
                                        message = stoppedReason.get() ?: "A rede Wi‑Fi selecionada foi encerrada."
                                    }
                                } else {
                                    created.close()
                                    message = stoppedReason.get() ?: "A tela saiu do primeiro plano ou a rede mudou antes de iniciar."
                                }
                            }.onFailure { error ->
                                message = error.message ?: "Não foi possível iniciar o servidor local."
                            }
                        } finally {
                            createdRef.get()?.let { created -> if (hostState.value !== created) created.close() }
                            isStarting = false
                        }
                    }
                }) { Text("Entendi, iniciar") }
            },
            dismissButton = { TextButton(onClick = { showStartWarning = false }) { Text("Cancelar") } },
        )
    }

    Column(Modifier.fillMaxSize()) {
        VexScreenHeader(
            title = "Entre dispositivos",
            subtitle = if (host == null) "Sessão local desligada" else "Sessão segura ativa nesta rede",
            onBack = { stopHost(); onBack() },
            actions = {
                IconButton(onClick = { refreshNetworks(); refreshStore() }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Atualizar")
                }
            },
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf("send" to "Enviar", "receive" to "Receber", "devices" to "Dispositivos", "history" to "Histórico")
                .forEach { (key, label) ->
                    FilterChip(
                        selected = activePanel == key,
                        onClick = { activePanel = key },
                        label = { Text(label) },
                    )
                }
        }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(contentScrollState).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (activePanel == "devices") {
            Text(
                "Transferências protegidas por TLS local. Confirme a impressão digital antes de parear; não ignore alertas de certificado.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SectionBlock(title = "Identificação deste aparelho") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(nearbyIdentityIcon(localIdentity.iconId), contentDescription = null)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(localIdentity.displayName, style = MaterialTheme.typography.titleMedium)
                        Text("O nome só é enviado se você autorizar no pareamento. O ícone nunca é compartilhado.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = {
                        editingIdentityName = localIdentity.name
                        editingIdentityIcon = localIdentity.iconId
                        identityEditorOpen = true
                    }) { Text("Personalizar") }
                }
            }

            OutlinedButton(onClick = onConnectToPeer, modifier = Modifier.fillMaxWidth()) {
                Text("Conectar a outro ReiVex")
            }

            SectionBlock(title = "Rede Wi‑Fi") {
                Text("A lista vem das conexões Wi‑Fi já reconhecidas pelo Android; o ReiVex não procura outras redes.", style = MaterialTheme.typography.bodySmall)
                if (wifiChoices.isEmpty()) {
                    Text("Nenhum endereço IPv4 privado de Wi‑Fi está disponível. Conecte-se a uma rede e atualize.", Modifier.padding(top = 8.dp))
                } else {
                    wifiChoices.forEach { choice ->
                        Row(
                            Modifier.fillMaxWidth().selectable(
                                selected = selectedKey == choice.key,
                                onClick = { if (host == null) selectedKey = choice.key },
                            ).padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selectedKey == choice.key, onClick = { if (host == null) selectedKey = choice.key })
                            Text(choice.label, Modifier.padding(start = 6.dp))
                        }
                    }
                }
                if (host == null) {
                    OutlinedButton(onClick = { refreshNetworks() }, modifier = Modifier.padding(top = 4.dp)) {
                        Icon(Icons.Default.Refresh, contentDescription = null); Spacer(Modifier.width(8.dp)); Text("Atualizar redes")
                    }
                }
                if (host == null && selectedNetwork != null) {
                    Text("Impressão digital SHA-256 do certificado TLS", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    when {
                        preparingTlsIdentity -> Text("Preparando identidade segura…")
                        preparedTlsIdentity != null -> {
                            SelectionContainerText(preparedTlsIdentity!!.fingerprint.chunked(4).joinToString(" "), monospace = true, size = 12)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(onClick = {
                                    copyToClipboard(context, "Impressão digital TLS ReiVex", preparedTlsIdentity?.fingerprint)
                                    message = "Impressão digital copiada por sua ação."
                                }) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null); Spacer(Modifier.width(8.dp)); Text("Copiar impressão")
                                }
                                OutlinedButton(onClick = {
                                    pendingCertificatePem = preparedTlsIdentity?.certificatePem
                                    exportCertificate.launch("reivex-local-transfer.pem")
                                }, enabled = preparedTlsIdentity != null) {
                                    Icon(Icons.Default.FolderOpen, contentDescription = null); Spacer(Modifier.width(8.dp)); Text("Exportar PEM público")
                                }
                            }
                            Text("Exporte antes de iniciar se o computador precisar do certificado. O listener permanece desligado durante a exportação e usará esta mesma identidade ao iniciar. O PEM contém somente a parte pública; outra rede ou endereço gera outra impressão digital.", style = MaterialTheme.typography.bodySmall)
                        }
                        else -> Text("O certificado ainda não está pronto.")
                    }
                }
            }

            }

            if (activePanel == "send") {
            if (host == null) TextButton(onClick = { activePanel = "devices" }) {
                Text("Configurar conexão local")
            }
            SectionBlock(title = "Itens para compartilhar") {
                Text("Arquivos e pastas só entram nesta sessão depois da sua escolha pelo seletor do Android. Uma pasta é oferecida como um ZIP com a estrutura original.", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedButton(onClick = { openFiles.launch(arrayOf("*/*")) }, enabled = offers.size < NearbySecurityPolicy.MAX_ITEMS) {
                        Icon(Icons.Default.UploadFile, contentDescription = null); Spacer(Modifier.width(6.dp)); Text("Arquivos")
                    }
                    OutlinedButton(onClick = { openFolder.launch(null) }, enabled = host == null && !preparingFolder && preparedFolders.isEmpty() && offers.size < NearbySecurityPolicy.MAX_ITEMS) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null); Spacer(Modifier.width(6.dp)); Text(if (preparingFolder) "Preparando…" else "Pasta")
                    }
                }
                OutlinedTextField(
                    value = shareText,
                    onValueChange = { if (it.toByteArray(Charsets.UTF_8).size <= NearbySecurityPolicy.MAX_TEXT_BYTES) shareText = it },
                    label = { Text("Link ou texto para enviar") },
                    supportingText = { Text("Só será enviado após tocar em Adicionar.") },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    minLines = 2,
                )
                TextButton(onClick = {
                    val pasted = ExplicitNearbyClipboard.text(context, NearbySecurityPolicy.MAX_TEXT_BYTES)
                    if (pasted != null) shareText = pasted
                    else message = "Não há texto elegível para colar."
                }) { Text("Colar texto") }
                Button(
                    onClick = {
                        val text = shareText
                        val item = catalog.addText("Texto compartilhado", text)
                        if (item != null) {
                            val epoch = store.sessionTextEpoch()
                            shareText = ""
                            offers = catalog.all()
                            coroutineScope.launch {
                                withContext(Dispatchers.IO) { store.recordOutgoingText(text, "Compartilhamento local", epoch) }
                                refreshStore()
                            }
                            message = "Texto adicionado à sessão local."
                        } else message = "Digite um texto de até 16 KiB."
                    },
                    enabled = shareText.isNotBlank() && offers.size < NearbySecurityPolicy.MAX_ITEMS,
                    modifier = Modifier.padding(top = 4.dp),
                ) { Icon(Icons.Default.Link, contentDescription = null); Spacer(Modifier.width(8.dp)); Text("Adicionar") }

                if (offers.isNotEmpty()) {
                    VexSectionLabel("Itens autorizados", "${offers.size} itens escolhidos para esta sessão")
                    offers.forEach { offer ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(offer.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (offer is NearbyOffer.File) formatBytes(offer.bytes) else "Texto", style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { catalog.remove(offer.id); preparedFolders.remove(offer.id)?.dispose(); offers = catalog.all() }) { Text("Remover") }
                        }
                    }
                }
            }

            }

            if (activePanel == "devices") {
            SectionBlock(title = "Descoberta na rede Wi-Fi") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Encontrar dispositivos ReiVex", Modifier.weight(1f))
                    Switch(checked = nearbyDiscoveryEnabled, enabled = selectedNetwork != null,
                        onCheckedChange = { nearbyDiscoveryEnabled = it })
                }
                Text(
                    if (host == null) "Procura sessões anunciadas sem abrir uma sessão neste aparelho."
                    else "Procura sessões e anuncia este aparelho sem expor código, token ou impressão digital.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (nearbyDiscoveryEnabled && discoveredEndpoints.isEmpty()) {
                    Text("Nenhuma sessão anunciada foi encontrada nesta rede.", style = MaterialTheme.typography.bodySmall)
                }
                if (nearbyDiscoveryEnabled && discoveredEndpoints.isNotEmpty()) {
                    Text("Descoberta não confirma identidade. Confira a impressão TLS e o código no outro aparelho.",
                        style = MaterialTheme.typography.bodySmall)
                    discoveredEndpoints.forEach { endpoint ->
                        Text(endpoint.serviceName, style = MaterialTheme.typography.titleSmall)
                        SelectionContainerText(endpoint.httpsAddress, monospace = true, size = 12)
                        TextButton(onClick = {
                            copyToClipboard(context, "Endereço local descoberto", endpoint.httpsAddress)
                            onConnectToPeer()
                        }) { Text("Copiar endereço e abrir pareamento") }
                    }
                }
            }

            if (host == null) {
                Button(
                    onClick = { showStartWarning = true },
                    enabled = selectedNetwork != null && preparedTlsIdentity != null && !preparingTlsIdentity && !isStarting && !preparingFolder,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Send, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (isStarting) "Iniciando…" else "Iniciar sessão local")
                }
            } else {
                SectionBlock(title = "Sessão ativa nesta rede") {
                    Text("Use o QR com um cliente ReiVex que valide a impressão digital por TLS. Um navegador só pode continuar quando o certificado já é confiável no sistema; nunca ignore avisos.")
                    SelectionContainerText(host.baseUrl, monospace = true)
                    OutlinedButton(onClick = { copyToClipboard(context, "Link de pareamento ReiVex", host.pairingUrl); message = "Link seguro de pareamento copiado por sua ação." }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null); Spacer(Modifier.width(8.dp)); Text("Copiar link de pareamento")
                    }
                    LocalPairingQr(value = pairingUrl, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp))
                    Text("Impressão digital SHA-256 do certificado", style = MaterialTheme.typography.titleSmall)
                    SelectionContainerText(host.fingerprint.chunked(4).joinToString(" "), monospace = true, size = 12)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { copyToClipboard(context, "Impressão digital do certificado ReiVex", host.fingerprint); message = "Impressão digital copiada por sua ação." }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null); Spacer(Modifier.width(8.dp)); Text("Copiar impressão")
                        }
                    }
                    TextButton(onClick = { copyToClipboard(context, "Certificado público PEM ReiVex", host.certificatePem); message = "Certificado PEM público copiado por sua ação." }) { Text("Copiar PEM público") }
                    Text("O certificado PEM contém somente a parte pública. Para obter um arquivo, exporte-o antes de iniciar a sessão; o cliente de desktop também pode conferir o pin visível sem instalar uma CA.", style = MaterialTheme.typography.bodySmall)
                    Text("Código manual de pareamento", style = MaterialTheme.typography.titleSmall)
                    SelectionContainerText(pairingCode, monospace = true, size = 24)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { copyToClipboard(context, "Código de pareamento", pairingCode); message = "Código copiado por sua ação." }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null); Spacer(Modifier.width(8.dp)); Text("Copiar código")
                        }
                        Button(onClick = { stopHost(); message = "Sessão local encerrada." }) {
                            Icon(Icons.Default.StopCircle, contentDescription = null); Spacer(Modifier.width(8.dp)); Text("Encerrar")
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(onClick = { copyToClipboard(context, "Segredo de pareamento ReiVex", pairingToken); message = "Segredo de pareamento copiado por sua ação." }) { Text("Copiar segredo do QR") }
                        TextButton(onClick = {
                            if (host.rotatePairingCredentials()) {
                                pairingRefresh++
                                message = "QR e código renovados; os anteriores foram invalidados."
                            }
                        }) { Text("Renovar QR e código") }
                    }
                    Text("O segredo aleatório do QR e o código manual expiram em 5 minutos e são renovados após um pareamento. Cada sessão usa um token forte que expira após 45 minutos sem atividade; tokens não são salvos no histórico. Encerrar a sessão revoga os dispositivos e tíquetes ativos.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                }
                SectionBlock(title = "Dispositivos desta sessão") {
                    if (sessions.isEmpty()) Text("Nenhum dispositivo pareado.")
                    sessions.forEach { session ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(session.deviceName)
                                Text("Pareado ${formatTime(session.connectedAt)}", style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { host.revoke(session.id); sessions = host.sessions(); message = "Sessão do dispositivo revogada." }) {
                                Text("Revogar")
                            }
                          }
                          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Permitir totais e velocidade da fila", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            Switch(
                                checked = session.queueStatusAllowed,
                                enabled = pendingQueueStatusGrant == null || session.queueStatusAllowed,
                                onCheckedChange = { allowed ->
                                    if (!allowed) {
                                        val changed = host.setQueueStatusAllowed(session.id, false)
                                        sessions = host.sessions()
                                        message = if (changed) "Novas consultas de status revogadas."
                                            else "A sessão já terminou."
                                    } else if (pendingQueueStatusGrant == null) {
                                        pendingQueueStatusGrant = session.id
                                        coroutineScope.launch {
                                            try {
                                                val ready = withContext(Dispatchers.IO) { DownloadSnapshots.tryRefresh(context) }
                                                if (hostState.value !== host) return@launch
                                                val enabled = ready && host.setQueueStatusAllowed(session.id, true)
                                                sessions = host.sessions()
                                                message = if (enabled) "Consulta autorizada nesta sessão."
                                                    else "Não foi possível disponibilizar o status da fila."
                                            } finally {
                                                pendingQueueStatusGrant = null
                                            }
                                        }
                                    }
                                },
                            )
                          }
                          Text("Compartilha totais atuais e do histórico, além da velocidade disponível. Não inclui nomes nem arquivos. O acesso começa desativado em cada sessão.",
                              style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            }

            if (activePanel == "receive") {
            if (host == null) TextButton(onClick = { activePanel = "devices" }) {
                Text("Configurar conexão local")
            }
            if (receivedFiles.isNotEmpty()) {
                SectionBlock(title = "Recebidos · armazenamento privado") {
                    Text("Os arquivos ficam no espaço privado do ReiVex. Use Exportar para escolher quando e onde salvá-los.", style = MaterialTheme.typography.bodySmall)
                    receivedFiles.take(visibleFiles).forEach { item ->
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${formatBytes(item.bytes)} · ${item.device}", style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { pendingExport = item; createDocument.launch(item.name) }) { Text("Exportar") }
                            TextButton(onClick = { pendingDeleteFile = item }) { Text("Apagar") }
                        }
                    }
                    if (receivedFiles.size > visibleFiles) TextButton(onClick = { visibleFiles += 20 }) { Text("Mostrar mais arquivos") }
                }
            }

            if (receivedFiles.isEmpty()) {
                SectionBlock(title = "Recebidos · armazenamento privado") {
                    Text("Os arquivos aceitos nesta sessão aparecerão aqui. Você escolhe quando e onde exportá-los.")
                }
            }
            }

            if (activePanel == "history") {
            SectionBlock(title = "Histórico local") {
                TextButton(onClick = {
                    coroutineScope.launch {
                        val count = withContext(Dispatchers.IO) { store.purgeAbandonedUploads() }
                        message = if (count == 0) "Nenhuma transferência antiga incompleta." else "$count temporário(s) removido(s)."
                    }
                }) { Text("Limpar temporários antigos") }
                if (history.isEmpty()) Text("As transferências feitas nesta instalação aparecerão aqui.")
                history.take(visibleHistory).forEach { entry ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text(
                            (if (entry.direction == "incoming") "Recebido" else "Enviado") + " · " + entry.name,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text("${entry.device} · ${formatTime(entry.timeMillis)} · ${formatBytes(entry.bytes)}", style = MaterialTheme.typography.bodySmall)
                        if (entry.direction == "incoming" && entry.kind in setOf("link", "text") && store.hasSessionText(entry.id)) {
                            TextButton(onClick = { shownMessage = store.textForExplicitUserAction(entry.id) }) { Text("Revelar conteúdo") }
                        }
                    }
                }
                if (history.size > visibleHistory) TextButton(onClick = { visibleHistory += 30 }) { Text("Mostrar mais atividades") }
            }
            }

            message?.let { Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 8.dp)) }
        }
    }
}

@Composable
private fun SectionBlock(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        VexSectionLabel(title)
        content()
    }
}

@Composable
private fun SelectionContainerText(value: String, monospace: Boolean, size: Int = 16) {
    androidx.compose.foundation.text.selection.SelectionContainer {
        Text(value, fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default, fontSize = size.sp)
    }
}

private fun nearbyIdentityIcon(iconId: String): ImageVector = when (NearbyDeviceIdentityPolicy.normalizeIcon(iconId)) {
    "phone" -> Icons.Filled.Smartphone
    "computer" -> Icons.Filled.Computer
    "tablet" -> Icons.Filled.TabletAndroid
    else -> Icons.Filled.Devices
}

private fun copyToClipboard(context: Context, label: String, value: String?) {
    if (value.isNullOrEmpty()) return
    ExplicitNearbyClipboard.copy(context, label, value)
}

private fun addFileOffer(context: Context, catalog: NearbyShareCatalog, uri: Uri): Boolean {
    val resolver = context.contentResolver
    var name = "Arquivo"
    var size = -1L
    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIndex >= 0) name = cursor.getString(nameIndex) ?: name
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
            }
        }
    }
    if (size < 0 || size > NearbySecurityPolicy.MAX_FILE_BYTES) return false
    val mime = resolver.getType(uri) ?: "application/octet-stream"
    return catalog.addFile(name, size, mime) { resolver.openInputStream(uri) } != null
}

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KiB".format(bytes / 1024.0)
    else -> "%.1f MiB".format(bytes / (1024.0 * 1024.0))
}

private fun formatTime(timeMillis: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(timeMillis))


/** Only the most recent foreground consent may install a local server. Main-thread owned. */
internal class NearbyHostStartEpoch {
    private var generation = 0L

    fun begin(): Long = ++generation
    fun invalidate() { generation++ }
    fun isCurrent(attempt: Long): Boolean = attempt == generation
}
