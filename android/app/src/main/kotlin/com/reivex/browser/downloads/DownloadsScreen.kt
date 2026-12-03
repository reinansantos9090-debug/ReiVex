package com.reivex.browser.downloads

import android.Manifest
import android.content.*
import android.net.Uri
import android.os.*
import android.text.format.Formatter
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.R
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject

data class DownloadSummary(val active: Int, val queued: Int, val completed: Int, val bytesPerSecond: Long)

fun summarizeDownloads(rows: List<DownloadItem>): DownloadSummary {
    var active = 0
    var queued = 0
    var completed = 0
    var speed = 0L
    rows.forEach { item ->
        when (item.state) {
            "COMPLETE" -> completed++
            "QUEUED", "WAITING" -> queued++
            "DOWNLOADING", "VERIFYING", "SAVING" -> active++
        }
        if (item.state == "DOWNLOADING") speed += item.json.optLong("speed").coerceAtLeast(0L)
    }
    return DownloadSummary(active, queued, completed, speed)
}

object DownloadSnapshots {
    val items=MutableStateFlow<List<DownloadItem>>(emptyList())
    fun refresh(context: Context) { runCatching { items.value=DownloadStore(context).all() } }
}

class DownloadsActivity: ComponentActivity() {
    private var incoming by mutableStateOf("")
    private var incomingTitle by mutableStateOf("")
    private var incomingCapture by mutableStateOf<String?>(null)
    private var incomingHlsHint by mutableStateOf(false)
    private var incomingName by mutableStateOf("")
    private var incomingHeaders by mutableStateOf<Map<String,String>>(emptyMap())
    private var incomingSizeHint by mutableStateOf<Long?>(null)
    private var incomingChoices by mutableStateOf<List<DownloadSourceSelection.Candidate>>(emptyList())
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); accept(intent)
        setContent { ReiVexComposeTheme {
            Surface(Modifier.fillMaxSize()) {
                Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                    DownloadsScreen(incoming,incomingHeaders,incomingTitle,incomingName,
                        playerCapture=incomingCapture,hlsHint=incomingHlsHint,
                        initialEstimatedSize=incomingSizeHint,
                        initialCandidates=incomingChoices)
                }
            }
        } }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); accept(intent) }
    private fun accept(intent: Intent) {
        val raw=if(intent.action==Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty() else intent.dataString.orEmpty()
        val directFields=listOfNotNull(intent.dataString) +
            listOf("url","downloadUrl","mediaUrl","videoUrl","streamUrl",
                "fileUrl","sourceUrl","download_url","media_url").mapNotNull { key ->
                intent.getStringExtra(key)
            }
        val copiedItems=buildList {
            intent.clipData?.let { clip ->
                for(i in 0 until minOf(clip.itemCount,16)) {
                    clip.getItemAt(i).uri?.toString()?.let(::add)
                    clip.getItemAt(i).text?.toString()?.let(::add)
                }
            }
        }
        incomingChoices=DownloadSourceSelection.choose(
            texts=listOfNotNull(
                raw,
                intent.getStringExtra(Intent.EXTRA_TEXT),
                intent.getStringExtra(Intent.EXTRA_SUBJECT)
            )+copiedItems,
            explicitUrls=directFields
        )
        incoming=incomingChoices.firstOrNull()?.url.orEmpty()
        // Some sharing apps put the episode label next to the link in EXTRA_TEXT,
        // not EXTRA_TITLE. Keep only the text; do not treat the CDN path as a title.
        val sharedText=if(intent.action==Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty() else ""
        val textLabel=DownloadSizeIntelligence.stripSizeAnnotations(
            sharedText.replace(Regex("""https?://[^\s]+""",RegexOption.IGNORE_CASE),"")
        ).trim().trim('-','–',':',' ').take(200)
        incomingTitle=sequenceOf(Intent.EXTRA_TITLE,Intent.EXTRA_SUBJECT,"title","name")
            .mapNotNull { intent.getStringExtra(it) }
            .firstOrNull { it.isNotBlank() }
            .orEmpty().ifBlank { textLabel }
        incomingName=intent.getStringExtra("downloadName").orEmpty()
        // An external app can share "Tamanho 141 MB" as text or title.
        // UI text visible only in that other app is NOT accessible to ReiVex.
        val declaredSize=sequenceOf("contentLength","downloadSize","fileSize","size")
            .mapNotNull {key ->
                when(val candidate=runCatching {intent.extras?.get(key)}.getOrNull()) {
                    is Number -> candidate.toLong()
                    is String -> candidate.toLongOrNull()
                    else -> null
                }?.takeIf{it in 1024L..(2L*1024*1024*1024*1024)}
            }.firstOrNull()
        incomingSizeHint=DownloadSizeIntelligence.fromSharedMetadata(
            sharedText,
            incomingTitle,
            intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty(),
            intent.getStringExtra("description").orEmpty()
        )?.bytes ?: declaredSize
        incomingCapture=intent.getStringExtra("playerCapture")?.takeIf {it.length<=32768}
        incomingHlsHint=intent.getBooleanExtra("hlsHint",false)
        intent.removeExtra("playerCapture")
        intent.removeExtra("hlsHint")
        // Nuvio and several external players send Array<String> headers, not
        // a Bundle. Parse both contracts without exposing values to logs.
        incomingHeaders=DownloadIncomingHeaders.parse(intent)
        intent.data=null; intent.removeExtra(Intent.EXTRA_TEXT); intent.removeExtra("headers"); intent.removeExtra("com.android.browser.headers")
    }
}

@Composable
fun DownloadsScreen(initialUrl: String = "", suppliedHeaders: Map<String,String> = emptyMap(),initialTitle: String = "",initialName: String = "",playerCapture: String? = null,hlsHint: Boolean = false,
initialEstimatedSize:Long?=null,
initialCandidates:List<DownloadSourceSelection.Candidate> = emptyList()) {
    val context=LocalContext.current
    val store=remember(context) { DownloadStore(context) }
    val scope=rememberCoroutineScope()
    val items by DownloadSnapshots.items.collectAsStateWithLifecycle()
    var queueMenu by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var newestFirst by remember { mutableStateOf(false) }
    var categoryName by rememberSaveable { mutableStateOf("") }
    val category = DownloadCategory.entries.firstOrNull { it.name == categoryName }
    var showCategoryMenu by remember { mutableStateOf(false) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var nameQuery by rememberSaveable { mutableStateOf("") }
    var includeCancelled by rememberSaveable { mutableStateOf(false) }
    var initialized by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var add by remember { mutableStateOf(false) }
    var selectedSource by remember(initialUrl,initialCandidates) {mutableStateOf(initialUrl)}
    var sourcePicker by remember(initialUrl,initialCandidates) {
        mutableStateOf(initialCandidates.size>1)
    }
    var edit by remember { mutableStateOf<DownloadItem?>(null) }
    var removeRecord by remember { mutableStateOf<DownloadItem?>(null) }
    var rateTarget by remember { mutableStateOf<DownloadItem?>(null) }
    var parallel by remember { mutableIntStateOf(2) }
    var busy by remember { mutableStateOf(false) }
    val notificationPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(initialUrl) { if(initialUrl.isNotBlank()) add=true }
    LaunchedEffect(store) {
        try {
            withContext(Dispatchers.IO) { store.ready() }
            parallel=(ReiVexPreferences(context).getPreference("downloads.parallel","2").toIntOrNull() ?: 2).coerceIn(1,4)
            initialized=true
            while(isActive) { withContext(Dispatchers.IO) { DownloadSnapshots.refresh(context) }; delay(1000) }
        } catch(cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error="Não foi possível acessar os downloads. Abra o app normalmente e tente novamente." }
    }
    fun action(item: DownloadItem,command: String) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { when(command) {
                    "forget" -> store.forget(item.id).also { DownloadScheduling.clear(context,item.id) }
                    "priority_high", "priority_normal" -> store.setQueuePriority(item.id, command == "priority_high")
                    else -> store.control(item.id,command)
                }; DownloadSnapshots.refresh(context) }
                if(command in setOf("resume","restart")) DownloadScheduling.schedule(context)
            } catch(_: Exception) { error="Não foi possível executar esta ação. Aguarde o salvamento ou tente novamente." }
        }
    }
    val summary = remember(items) { summarizeDownloads(items) }
    if (removeRecord != null) AlertDialog(
        onDismissRequest = { removeRecord = null },
        title = { Text("Remover do histórico?") },
        text = { Text("O arquivo concluído não será apagado.") },
        confirmButton = { TextButton(onClick = {
            removeRecord?.let { action(it, "forget") }
            removeRecord = null
        }) { Text("Remover") } },
        dismissButton = { TextButton(onClick = { removeRecord = null }) { Text("Cancelar") } },
    )
    rateTarget?.let { item ->
        var rate by remember(item.id) { mutableIntStateOf(item.json.optInt(DOWNLOAD_ITEM_RATE)) }
        AlertDialog(
            onDismissRequest = { rateTarget = null },
            title = { Text("Limite deste download") },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    Text("Vale a partir da próxima transferência HTTP ou HLS. O limite global continua valendo. Não se aplica a DASH.")
                    downloadableItemRates.forEach { value ->
                        Row(verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { rate = value }) {
                            RadioButton(selected = rate == value, onClick = null)
                            Text(if (value == 0) "Sem limite individual" else "$value KiB/s")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    rateTarget = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                store.setIndividualRate(item.id, rate)
                                DownloadSnapshots.refresh(context)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            error = "Não foi possível alterar o limite. Pause o download e tente novamente."
                        }
                    }
                }) { Text("Salvar") }
            },
            dismissButton = { TextButton(onClick = { rateTarget = null }) { Text("Cancelar") } },
        )
    }
    fun updateEarliest(item: DownloadItem, at: Long) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    store.setQueueEarliestStart(item.id, at)
                    DownloadSnapshots.refresh(context)
                }
                DownloadScheduling.schedule(context, userInitiated = false, ensureSuccessor = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Não foi possível agendar este download."
            }
        }
    }
    fun pickEarliest(item: DownloadItem) {
        val calendar = java.util.Calendar.getInstance()
        item.json.optLong("earliestStart").takeIf { it > System.currentTimeMillis() }?.let { calendar.timeInMillis = it }
        android.app.DatePickerDialog(context, { _, year, month, day ->
            android.app.TimePickerDialog(context, { _, hour, minute ->
                calendar.set(year, month, day, hour, minute, 0)
                calendar.set(java.util.Calendar.MILLISECOND, 0)
                if (calendar.timeInMillis <= System.currentTimeMillis()) error = "Escolha um horário futuro."
                else updateEarliest(item, calendar.timeInMillis)
            }, calendar.get(java.util.Calendar.HOUR_OF_DAY), calendar.get(java.util.Calendar.MINUTE),
                android.text.format.DateFormat.is24HourFormat(context)).show()
        }, calendar.get(java.util.Calendar.YEAR), calendar.get(java.util.Calendar.MONTH),
            calendar.get(java.util.Calendar.DAY_OF_MONTH)).apply {
            datePicker.minDate = System.currentTimeMillis()
        }.show()
    }
    fun useCompletedFile(item: DownloadItem, share: Boolean) {
        scope.launch {
            try {
                val uri = withContext(Dispatchers.IO) { completedFileUri(context, item) }
                    ?: throw IllegalStateException("Arquivo indisponível")
                val mime = item.mime.substringBefore(';').ifBlank { "application/octet-stream" }
                val target = Intent(if (share) Intent.ACTION_SEND else Intent.ACTION_VIEW).apply {
                    if (share) { type = mime; putExtra(Intent.EXTRA_STREAM, uri) }
                    else setDataAndType(uri, mime)
                    clipData = ClipData.newRawUri(item.name, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(target, if (share) "Compartilhar arquivo" else "Abrir arquivo"))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Arquivo indisponível ou sem permissão. Confira se ainda está na pasta escolhida."
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("ReiVex",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f))
            IconButton(onClick={
                context.startActivity(Intent(context,DownloadBrowserActivity::class.java))
            }) { Icon(Icons.Filled.Public,"Abrir navegador") }
            Box {
                IconButton(onClick={queueMenu=true},enabled=initialized && !busy) {
                    Icon(Icons.Filled.MoreVert,"Mais opções")
                }
                DropdownMenu(expanded=queueMenu,onDismissRequest={queueMenu=false}) {
                    DropdownMenuItem(text={Text("Adicionar download")},leadingIcon={Icon(Icons.Filled.Add,null)},onClick={queueMenu=false;add=true})
                    DropdownMenuItem(text={Text(if (showSearch) "Fechar busca" else "Buscar por nome")},
                        onClick={ queueMenu=false; showSearch=!showSearch; if (!showSearch) nameQuery="" })
                    DropdownMenuItem(text={Text(if (includeCancelled) "Ocultar cancelados" else "Mostrar cancelados no histórico")},
                        onClick={ queueMenu=false; includeCancelled=!includeCancelled; if (includeCancelled) selectedTab=0 })
                    DropdownMenuItem(text={Text(if(newestFirst)"Mais antigos primeiro" else "Mais recentes primeiro")},leadingIcon={Icon(Icons.Filled.SwapVert,null)},onClick={newestFirst=!newestFirst;queueMenu=false})
                }
            }
        }
        if (summary.bytesPerSecond > 0) Text(
            "Velocidade total: ${Formatter.formatFileSize(context, summary.bytesPerSecond)}/s",
            modifier = Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.bodySmall,
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                TextButton(onClick = { showCategoryMenu = true }) {
                    Text(category?.label ?: "Todas as categorias")
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = "Filtrar por categoria")
                }
                DropdownMenu(expanded = showCategoryMenu, onDismissRequest = { showCategoryMenu = false }) {
                    DropdownMenuItem(text = { Text("Todas as categorias") }, onClick = {
                        categoryName = ""; showCategoryMenu = false
                    })
                    DownloadCategory.entries.forEach { entry ->
                        DropdownMenuItem(text = { Text(entry.label) }, onClick = {
                            categoryName = entry.name; showCategoryMenu = false
                        })
                    }
                }
            }
            if (includeCancelled) Text("Inclui cancelados",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (showSearch) OutlinedTextField(
            value = nameQuery,
            onValueChange = { nameQuery = it.take(200) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            label = { Text("Buscar pelo nome do arquivo") },
            singleLine = true,
            trailingIcon = {
                if (nameQuery.isNotBlank()) IconButton(onClick = { nameQuery = "" }) {
                    Icon(Icons.Filled.Close, "Limpar busca")
                }
            },
        )
        val allDownloads = remember(items, category, nameQuery, includeCancelled) {
            items.filter { item ->
                if (category == null && nameQuery.isBlank()) includeCancelled || item.state != "CANCELLED"
                else downloadLibraryMatches(item.state, item.mime, item.name, category, nameQuery, includeCancelled)
            }
        }
        val activeDownloads=allDownloads.filter {it.state !in setOf("COMPLETE","CANCELLED")}
        val completedDownloads=allDownloads.filter {it.state=="COMPLETE"}
        TabRow(selectedTabIndex=selectedTab) {
            listOf(
                "Todos" to allDownloads.size,
                "Baixando" to activeDownloads.size,
                "Completos" to completedDownloads.size,
            ).forEachIndexed { index, (label,count) ->
                Tab(
                    selected=selectedTab==index,
                    onClick={selectedTab=index},
                    text={Text("$label ($count)",maxLines=1,overflow=TextOverflow.Ellipsis)},
                )
            }
        }
        if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error,modifier=Modifier.padding(20.dp))
        if(!initialized && error.isBlank()) LinearProgressIndicator(Modifier.fillMaxWidth())
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize().padding(bottom=88.dp),contentPadding=PaddingValues(horizontal=20.dp,vertical=12.dp)) {
                val visibleDownloads=when(selectedTab) {
                    1 -> activeDownloads
                    2 -> completedDownloads
                    else -> allDownloads
                }.let { rows -> if(newestFirst)rows else rows.reversed() }
                if (initialized && visibleDownloads.isEmpty()) item {
                    Text(if (category != null || nameQuery.isNotBlank()) "Nenhum download corresponde aos filtros."
                        else "Nenhum download nesta lista.",
                        modifier = Modifier.padding(vertical = 24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(visibleDownloads,key={it.id}) { item ->
                var menu by remember(item.id) {mutableStateOf(false)}
                Row(Modifier.fillMaxWidth().heightIn(min=64.dp).clickable {menu=true}.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                        // This is a general-purpose download manager, not an
                        // episode-only list. Show the same exact filename as
                        // the notification, including its real extension.
                        Text(item.name,style=MaterialTheme.typography.bodyMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
                        val received=Formatter.formatFileSize(context,item.bytes)
                        val displayTotal=downloadDisplaySize(item)
                        val hlsCount=item.json.optInt("hlsCount")
                        val total=if(displayTotal!=null) {
                            (if(displayTotal.exact)"" else "≈ ")+
                                Formatter.formatFileSize(context,if(displayTotal.exact)displayTotal.bytes
                                    else DownloadSizeIntelligence.roundedForDisplay(displayTotal.bytes))
                        } else "tamanho a confirmar"
                        val parts=if(item.total<=0 && hlsCount>0)
                            " • ${item.json.optInt("hlsIndex")} / $hlsCount partes"
                        else ""
                        val subtitle=when {
                            item.state=="QUEUED" && item.bytes==0L -> "Na fila • $total"
                            item.state=="WAITING" && item.bytes==0L -> "0 B • $total"
                            else -> "$received / $total$parts"
                        }
                        val rate = item.json.optLong("speed").takeIf { item.state == "DOWNLOADING" && it > 0 }
                        val eta = rate?.takeIf { item.total > item.bytes }?.let { speed ->
                            val seconds = (item.total - item.bytes) / speed
                            android.text.format.DateUtils.formatElapsedTime(seconds)
                        }
                        val progressLabel = if (rate == null) subtitle else "$subtitle • ${Formatter.formatFileSize(context, rate)}/s"
                        Text(progressLabel,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                        val earliest = item.json.optLong("earliestStart")
                        if (earliest > System.currentTimeMillis() && item.state in setOf("QUEUED", "WAITING", "PAUSED")) {
                            val date = java.util.Date(earliest)
                            Text("Não antes de ${android.text.format.DateFormat.getMediumDateFormat(context).format(date)} às ${android.text.format.DateFormat.getTimeFormat(context).format(date)}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        if (item.json.optInt("priority") > 0 && item.state in setOf("QUEUED", "WAITING", "PAUSED"))
                            Text("Prioridade alta", style = MaterialTheme.typography.bodySmall)
                        if (eta != null) Text("Tempo restante: ≈ $eta", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if(item.state in setOf("ERROR","CORRUPT","PAUSED","WAITING","CANCELLED")) Text(item.json.optString("message").ifBlank {DownloadState.labels[item.state].orEmpty()},style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2)
                    }
                    Box(Modifier.padding(start=16.dp)) {
                        val percent=downloadPercent(item)
                        when {
                            // User-selected look: a bright, outlined circular
                            // checkmark, separate from the notification's icon.
                            // Shared by the Todos and Completos lists.
                            item.state=="COMPLETE" -> Icon(
                                painter=painterResource(R.drawable.ic_reivex_download_complete_circle),
                                contentDescription="Download concluído",
                                modifier=Modifier.size(28.dp),
                                tint=Color.Unspecified
                            )
                            // 100% received still requires verification and
                            // publishing before the download is complete.
                            item.state in setOf("VERIFYING","SAVING") ||
                                (item.state=="DOWNLOADING" && (percent==null || percent>=100)) ->
                                CircularProgressIndicator(Modifier.size(28.dp),color=Color.White,strokeWidth=2.dp)
                            else -> Canvas(Modifier.size(28.dp)) {
                                drawCircle(Color.White,style=Stroke(1.8.dp.toPx()))
                                if(percent!=null && percent>0)drawArc(Color.White,-90f,360f*percent/100f,true)
                            }
                        }
                        DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                            if (item.state in setOf("QUEUED", "WAITING", "PAUSED")) {
                                DropdownMenuItem(text = { Text("Definir início mais cedo") },
                                    onClick = { menu = false; pickEarliest(item) })
                                if (item.json.optLong("earliestStart") > System.currentTimeMillis())
                                    DropdownMenuItem(text = { Text("Remover agendamento") },
                                        onClick = { menu = false; updateEarliest(item, 0L) })
                                val high = item.json.optInt("priority") > 0
                                DropdownMenuItem(
                                    text = { Text(if (high) "Voltar à prioridade normal" else "Dar prioridade alta") },
                                    onClick = { menu = false; action(item, if (high) "priority_normal" else "priority_high") },
                                )
                            }
                            if (item.state in editableItemRateStates && !item.json.optBoolean("adaptiveDash")) {
                                DropdownMenuItem(text = { Text("Limite de velocidade deste download") },
                                    onClick = { menu = false; rateTarget = item })
                            }
                            if(item.state in DownloadState.pending && item.state!="SAVING") DropdownMenuItem(text={Text("Pausar")},leadingIcon={Icon(Icons.Filled.Pause,null)},onClick={menu=false;action(item,"pause")})
                            if(item.state in setOf("PAUSED","ERROR")) DropdownMenuItem(text={Text("Retomar")},leadingIcon={Icon(Icons.Filled.PlayArrow,null)},onClick={menu=false;action(item,"resume")})
                            if(item.state=="CORRUPT") DropdownMenuItem(text={Text("Baixar novamente")},onClick={menu=false;action(item,"restart")})
                            if(item.state !in setOf("SAVING", "COMPLETE", "CANCELLED")) DropdownMenuItem(text={Text("Cancelar")},leadingIcon={Icon(Icons.Filled.Close,null)},onClick={menu=false;action(item,"cancel")})
                            if (item.state == "COMPLETE") {
                                DropdownMenuItem(text = { Text("Abrir arquivo") }, onClick = { menu = false; useCompletedFile(item, false) })
                                DropdownMenuItem(text = { Text("Compartilhar arquivo") }, onClick = { menu = false; useCompletedFile(item, true) })
                                DropdownMenuItem(text = { Text("Remover do histórico") }, onClick = { menu = false; removeRecord = item })
                            }
                            if(item.state in setOf("ERROR","WAITING")) DropdownMenuItem(
                                text={Text("Copiar diagnóstico")},
                                leadingIcon={Icon(Icons.Filled.ContentCopy,null)},
                                onClick={
                                    menu=false
                                    // No URL, signatures, authorization or cookies are ever copied.
                                    val snapshot=listOf(
                                        "Estado: "+item.state,
                                        "Fonte: "+item.json.optString("sourceHost","não registrada"),
                                        "Servidor final: "+item.json.optString("effectiveHost","não confirmado"),
                                        "Etapa: "+item.json.optString("lastFailurePhase","unknown"),
                                        "Falha: "+item.json.optString("lastFailureKind","unknown"),
                                        "HTTP: "+item.json.optInt("lastHttpStatus",-1),
                                        "Cabeçalhos enviados: "+item.json.optString("requestHeaderNames","não registrados"),
                                        "Tentativas: "+item.json.optInt("attempts"),
                                        "Bytes: "+item.bytes
                                    ).joinToString("\n")
                                    val clipboard=context.getSystemService(Context.CLIPBOARD_SERVICE)
                                        as? android.content.ClipboardManager
                                    clipboard?.setPrimaryClip(android.content.ClipData.newPlainText(
                                        "Diagnóstico ReiVex",snapshot))
                                }
                            )
                            if(item.state in setOf("ERROR","PAUSED")) DropdownMenuItem(text={Text("Atualizar link")},onClick={menu=false;edit=item;add=true})
                        }
                    }
                }
            }
        }
        FloatingActionButton(
            onClick={
                selectedSource=""
                sourcePicker=false
                edit=null
                error=""
                add=true
            },
            modifier=Modifier.align(Alignment.BottomEnd).padding(end=20.dp,bottom=20.dp).size(64.dp),
            shape=CircleShape,
            containerColor=MaterialTheme.colorScheme.primary,
            contentColor=MaterialTheme.colorScheme.onPrimary,
        ) {
            Icon(Icons.Filled.Add,"Adicionar download",Modifier.size(32.dp))
        }
        }
    }
    if(add && sourcePicker && edit==null) AlertDialog(
        onDismissRequest={sourcePicker=false},
        title={Text("Escolher endereço do vídeo")},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("O compartilhamento contém vários links. Escolha o arquivo direto quando disponível. Endereços intermediários podem não baixar.")
                LazyColumn(modifier=Modifier.heightIn(max=280.dp)) {
                    items(initialCandidates,key={it.url}) { candidate ->
                        TextButton(onClick={
                            selectedSource=candidate.url
                            sourcePicker=false
                        },modifier=Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(candidate.label)
                                Text(candidate.host,
                                    style=MaterialTheme.typography.bodySmall,
                                    color=MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton={TextButton(onClick={sourcePicker=false}){Text("Manter sugerido")}}
    )
    if(add && !sourcePicker) key(selectedSource,initialTitle,initialName,edit?.id) {
        val sameOrigin=runCatching {
            DownloadHttp.sameOrigin(java.net.URL(initialUrl),java.net.URL(selectedSource))
        }.getOrDefault(false)
        val chosenHeaders=if(sameOrigin) suppliedHeaders else suppliedHeaders.filterKeys {
            it.lowercase() !in setOf("authorization","cookie","referer","origin","proxy-authorization")
        }
        DownloadDialog(selectedSource,chosenHeaders,initialTitle,initialName,edit,busy,error,
            onDismiss={ if(!busy) { add=false; edit=null } },onSubmit={ url,name,dest,hash,type,headers,autoName,detected ->
        busy=true; error=""
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val editing=edit
                    val profile=store.profile(url)
                    val combined=downloadProfileHeaders(profile).toMutableMap()
                    headers.forEach { (key,value) -> combined.keys.filter {it.equals(key,true)}.toList().forEach(combined::remove); combined[key]=value }
                    val expected=hash
                    val algorithm=type
                    if(editing==null) store.enqueue(url,name,dest,expected,algorithm,combined,automaticName=autoName,
                        playerCapture?.let {JSONObject(it)}?.takeIf {it.optString("url")==url},
                        hlsHint=hlsHint && url==initialUrl,
                        detectedSize=detected?.bytes,detectedExact=detected?.exact==true)
                    else store.updateSource(editing.id,url,combined,expected,algorithm,dest)
                    DownloadSnapshots.refresh(context)
                }
                add=false; edit=null
                if(Build.VERSION.SDK_INT>=33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                DownloadScheduling.schedule(context)
            } catch(e: IllegalArgumentException) { error=e.message ?: "Confira os dados do download" }
            catch(_: Exception) { error="Não foi possível adicionar o download. Confira o link, a pasta e o nome do arquivo." }
            finally { busy=false }
        }
    },hlsHint=hlsHint && initialUrl.isNotBlank() && selectedSource==initialUrl,
        initialEstimatedSize=initialEstimatedSize?.takeIf {selectedSource==initialUrl}) }
}

@Composable
internal fun DownloadDialog(initialUrl: String,initialHeaders: Map<String,String>,initialTitle: String,initialName: String,editing: DownloadItem?,busy: Boolean,submissionError: String,onDismiss: ()->Unit,
    onSubmit: (String,String,String,String,String,Map<String,String>,Boolean,DownloadSizeProbe.Result?)->Unit,
    hlsHint: Boolean = false,initialKnownSize:Long? = null,
    initialEstimatedSize:Long? = null) {
    val context=LocalContext.current
    var url by remember { mutableStateOf(initialUrl) }
    val initialReferer=initialHeaders.entries.firstOrNull { it.key.equals("referer",true) }?.value.orEmpty()
    var name by remember { mutableStateOf(editing?.name ?: DownloadIdentity.suggestedName(
        initialTitle,initialUrl,initialName,initialReferer)) }
    // Names passed by the ReiVex browser are deliberate; a CDN header must not replace them.
    // A fallback CDN name is not a deliberate user choice. Allow a meaningful
    // Content-Disposition to correct it when the server responds.
    var nameTouched by remember {
        mutableStateOf(editing!=null || (initialName.isNotBlank() && !DownloadIdentity.isGenericMediaName(initialName)))
    }
    var destination by remember { mutableStateOf(editing?.json?.optString("destination").orEmpty()) }
    val pickerScope = rememberCoroutineScope()
    var destinationChecking by remember { mutableStateOf(editing == null) }
    var destinationError by remember { mutableStateOf("") }
    var destinationName by remember { mutableStateOf("") }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) pickerScope.launch {
            destinationChecking = true
            try {
                withContext(Dispatchers.IO) { persistDownloadTree(context, uri) }
                destination = uri.toString()
                destinationError = ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                destinationError = "Não foi possível usar esta pasta. Escolha uma pasta gravável no armazenamento local."
            } finally {
                destinationChecking = false
            }
        }
    }
    LaunchedEffect(editing?.id) {
        if (editing == null) {
            try {
                destination = ReiVexPreferences(context).getPreference(DOWNLOAD_DEFAULT_DESTINATION, "").orEmpty()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                destinationError = "Não foi possível carregar a pasta padrão."
            } finally {
                destinationChecking = false
            }
        }
    }
    LaunchedEffect(destination) {
        val selected = destination
        val label = withContext(Dispatchers.IO) { downloadTreeName(context, selected) }
        destinationName = label.orEmpty()
    }
    var hash by remember { mutableStateOf(editing?.json?.optString("expectedHash").orEmpty()) }
    var hashType by remember { mutableStateOf(editing?.json?.optString("hashType","SHA-256") ?: "SHA-256") }
    var cookie by remember { mutableStateOf(initialHeaders.entries.firstOrNull { it.key.equals("cookie",true) }?.value.orEmpty()) }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var referer by remember { mutableStateOf(initialReferer) }
    var login by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var originalHeaders by remember { mutableStateOf(initialHeaders) }
    var sourceLoading by remember { mutableStateOf(editing!=null) }
    var sessionOrigin by remember { mutableStateOf(runCatching { java.net.URL(initialUrl) }.getOrNull()) }
    val providedSize=remember(initialUrl,initialKnownSize,initialEstimatedSize) {
        initialKnownSize?.takeIf{it>0}?.let {
            DownloadSizeProbe.Result(it,true,"webview-content-length")
        } ?: initialEstimatedSize?.takeIf{it>0}?.let {
            DownloadSizeProbe.Result(it,false,"shared-metadata")
        } ?: DownloadSizeIntelligence.fromUrlMetadata(initialUrl)?.let {
            DownloadSizeProbe.Result(it.bytes,false,it.source)
        }
    }
    var sizeResult by remember(initialUrl,initialKnownSize,initialEstimatedSize) {
        mutableStateOf<DownloadSizeProbe.Result?>(providedSize)
    }
    var sizeProbeUrl by remember(initialUrl,initialKnownSize,initialEstimatedSize) {
        mutableStateOf(if(providedSize!=null)initialUrl.trim() else "")
    }
    var resolvedMediaUrl by remember(initialUrl) {mutableStateOf<String?>(null)}
    var sizeLoading by remember { mutableStateOf(true) }
    var sizeRetry by remember { mutableIntStateOf(0) }
    var storageBytes by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) {
        storageBytes=withContext(Dispatchers.IO) {
            DownloadSizeProbe.internalAvailableBytes(context)
        }
    }
    // Debounce edits; finish metadata inspection before enabling the new transfer.
    // The exact same authenticated redirect policy applies as in downloads.
    LaunchedEffect(url,originalHeaders,cookie,referer,user,password,hlsHint,initialKnownSize,initialEstimatedSize,sizeRetry) {
        sizeLoading=true
        try {
            if(initialKnownSize!=null && initialKnownSize>0 && url.trim()==initialUrl.trim() &&
                !hlsHint && editing==null) {
                sizeResult=DownloadSizeProbe.Result(initialKnownSize,true,"webview-content-length")
                sizeProbeUrl=url.trim()
                return@LaunchedEffect
            }
            sizeResult=providedSize?.takeIf {url.trim()==initialUrl.trim()}
            sizeProbeUrl=if(sizeResult!=null)url.trim() else ""
            // The browser already saw this VOD's master bitrate and duration.
            // Keep the estimate explicitly approximate, without another fragment
            // sampling round merely to open the confirmation dialog.
            if(hlsHint && sizeRetry==0 && sizeResult?.bytes?.let {it>0L}==true &&
                initialEstimatedSize!=null && url.trim()==initialUrl.trim())return@LaunchedEffect
            resolvedMediaUrl=null
            delay(200)
            val target=url.trim()
            if(runCatching { DownloadHttp.validateUrl(target) }.isFailure) {
                sizeResult=DownloadSizeProbe.Result.Unknown
                return@LaunchedEffect
            }
            val probeHeaders=originalHeaders.filterKeys {
                it.lowercase() !in setOf("cookie","referer","authorization")
            }.toMutableMap()
            if(cookie.isNotBlank())probeHeaders["Cookie"]=cookie.trim()
            if(referer.isNotBlank())probeHeaders["Referer"]=referer.trim()
            if(user.isNotBlank())probeHeaders["Authorization"]="Basic "+
                android.util.Base64.encodeToString("$user:$password".toByteArray(),android.util.Base64.NO_WRAP)
            // Direct and segmented media probes may need a metadata fallback
            // after a CDN rejects HEAD or Range. Keep the UI alive long enough
            // to use those cross-provider strategies instead of prematurely
            // converting a slow response into an unavailable-size result.
            val inspected=withTimeoutOrNull(20_000) {
                val sessionHeaders=DownloadSessionHeaders.resolve(context,target,probeHeaders)
                if(DownloadSignedLinkPolicy.avoidPrefetch(target) &&
                    !hlsHint && !target.substringBefore('?').endsWith(".m3u8",true))
                    DownloadSizeProbe.inspectSignedHeaders(target,sessionHeaders)
                else DownloadSizeProbe.inspect(target,sessionHeaders,hlsHint && target==initialUrl)
            } ?: DownloadSizeProbe.Result.Unknown
            // The probe may fail even though the source app supplied an estimated
            // size. Keep useful evidence; never turn an estimate into Content-Length.
            val fallback=providedSize?.takeIf{target==initialUrl.trim()}
                ?: DownloadSizeIntelligence.fromUrlMetadata(target)?.let {
                    DownloadSizeProbe.Result(it.bytes,it.exact,it.source)
                }
            val combined=DownloadSizeIntelligence.reconcile(
                fallback?.bytes?.takeIf{it>0L}?.let{
                    DownloadSizeIntelligence.Evidence(it,fallback.exact,fallback.source)
                },
                inspected.bytes?.takeIf{it>0L}?.let {
                    DownloadSizeIntelligence.Evidence(it,inspected.exact,inspected.source)
                }
            )
            sizeResult=combined?.let {
                DownloadSizeProbe.Result(it.bytes,it.exact,it.source,
                    inspected.name ?: fallback?.name,inspected.mime ?: fallback?.mime,
                    inspected.resolvedUrl)
            } ?: inspected
            sizeProbeUrl=target
            resolvedMediaUrl=inspected.resolvedUrl?.takeIf {
                it!=target && runCatching{DownloadHttp.validateUrl(it)}.isSuccess
            }
            if(!nameTouched && editing==null) {
                val suggested=sizeResult?.name
                if(!suggested.isNullOrBlank() && !DownloadIdentity.isGenericMediaName(suggested)) {
                    val currentStem=name.substringBeforeLast('.',name)
                    val suggestedStem=suggested.substringBeforeLast('.',suggested)
                    val episodeContext=Regex("""(?i)(?:epis[oó]dio|episode|ep)[\s._-]*\d+""")
                        .containsMatchIn(name)
                    if(!episodeContext && (DownloadIdentity.isGenericMediaName(name) ||
                        currentStem.equals(suggestedStem,true))) name=suggested
                }
            }
        } finally { sizeLoading=false }
    }
    LaunchedEffect(editing?.id) {
        if(editing!=null) try {
            val secret=withContext(Dispatchers.IO) { DownloadStore(context).secret(editing) }
            url=secret.getString("url"); name=editing.name; destination=editing.json.optString("destination"); sessionOrigin=runCatching { java.net.URL(url) }.getOrNull()
            hash=editing.json.optString("expectedHash"); hashType=editing.json.optString("hashType","SHA-256")
            val h=secret.optJSONObject("headers") ?: JSONObject(); originalHeaders=h.keys().asSequence().associateWith { h.getString(it) }
            cookie=originalHeaders.entries.firstOrNull { it.key.equals("cookie",true) }?.value.orEmpty()
            referer=originalHeaders.entries.firstOrNull { it.key.equals("referer",true) }?.value.orEmpty()
        } catch(_: Exception) { originalHeaders=emptyMap(); cookie=""; user=""; password=""; error="Não foi possível recuperar a sessão. Informe novamente o link e as credenciais." }
        finally { sourceLoading=false }
    }
    var menuExpanded by remember { mutableStateOf(false) }
    var showSession by remember { mutableStateOf(false) }
    val canEdit=!busy && !sourceLoading && !destinationChecking
    val ink=Color.White
    val lines=TextFieldDefaults.colors(
        focusedContainerColor=Color.Transparent,
        unfocusedContainerColor=Color.Transparent,
        disabledContainerColor=Color.Transparent,
        focusedTextColor=ink,
        unfocusedTextColor=ink,
        disabledTextColor=Color.Gray,
        focusedIndicatorColor=Color.LightGray,
        unfocusedIndicatorColor=Color.Gray,
        focusedPlaceholderColor=Color.Gray,
        unfocusedPlaceholderColor=Color.Gray,
    )
    fun begin() {
        try {
            DownloadHttp.validateUrl(url)
            require(name.isNotBlank()) { "Informe o nome do arquivo" }
            val headers=originalHeaders.filterKeys { it.lowercase() !in setOf("cookie","referer") }.toMutableMap()
            if(cookie.isNotBlank()) headers["Cookie"]=cookie.trim()
            if(referer.isNotBlank()) headers["Referer"]=referer.trim()
            if(user.isNotBlank()) {
                headers.keys.filter { it.equals("authorization",true) }.forEach(headers::remove)
                headers["Authorization"]="Basic "+android.util.Base64.encodeToString(
                    "$user:$password".toByteArray(),android.util.Base64.NO_WRAP,
                )
            }
            require(destination.isBlank() || selectedDownloadTree(context, destination) != null) {
                "A pasta não está mais autorizada. Escolha-a de novo ou use a pasta padrão."
            }
            val measured=sizeResult?.takeIf { sizeProbeUrl==url.trim() && (it.bytes ?: 0L)>0L }
            onSubmit(url.trim(),name.trim(),destination,hash.trim(),hashType,headers,!nameTouched,measured)
        } catch(e: Exception) { error=e.message ?: "Confira o link e os dados informados" }
    }
    Dialog(
        onDismissRequest={ if(!busy) onDismiss() },
        properties=DialogProperties(usePlatformDefaultWidth=false),
    ) {
        Surface(
            // Compact central editor like the reference image, not a
            // full-screen or oversized download manager sheet.
            modifier=Modifier.fillMaxWidth(0.62f).widthIn(min=225.dp,max=340.dp)
                .fillMaxHeight(0.42f).heightIn(min=305.dp,max=445.dp),
            shape=RoundedCornerShape(24.dp),
            color=Color.Black,
            tonalElevation=0.dp,
            shadowElevation=12.dp,
        ) {
            Column(Modifier.fillMaxSize().padding(horizontal=20.dp,vertical=12.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("Download",style=MaterialTheme.typography.titleMedium,color=ink,
                        modifier=Modifier.weight(1f))
                    Box {
                        IconButton(onClick={menuExpanded=true}) {
                            Icon(Icons.Filled.MoreVert,"Opções do download",tint=Color.LightGray)
                        }
                        DropdownMenu(expanded=menuExpanded,onDismissRequest={menuExpanded=false}) {
                            DropdownMenuItem(text={Text("Sessão e autenticação")},
                                onClick={menuExpanded=false;showSession=!showSession})
                            DropdownMenuItem(text={Text("Copiar link")},
                                onClick={
                                    menuExpanded=false
                                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
                                        ?.setPrimaryClip(android.content.ClipData.newPlainText("Link",url))
                                })
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text("Link",color=ink,style=MaterialTheme.typography.bodyMedium)
                    TextField(
                        value=url,
                        onValueChange={ next ->
                            val nextOrigin=runCatching {
                                java.net.URL(DownloadHttp.validateUrl(next).toASCIIString())
                            }.getOrNull()
                            if(nextOrigin!=null) {
                                if(sessionOrigin?.let { !DownloadHttp.sameOrigin(it,nextOrigin) }==true) {
                                    originalHeaders=originalHeaders.filterKeys {
                                        it.lowercase() !in setOf("authorization","cookie","referer")
                                    }
                                    cookie="";user="";password="";referer=""
                                }
                                sessionOrigin=nextOrigin
                            }
                            url=next
                            if(!nameTouched && editing==null)
                                name=DownloadIdentity.suggestedName(initialTitle,next.trim(),"",referer)
                        },
                        modifier=Modifier.fillMaxWidth(),
                        enabled=canEdit,
                        maxLines=6,
                        minLines=3,
                        colors=lines,
                        textStyle=MaterialTheme.typography.bodyMedium,
                        placeholder={Text("https://…")},
                    )
                    resolvedMediaUrl?.let {resolved ->
                        val confirmedHost=runCatching {java.net.URL(resolved).host}
                            .getOrDefault("")
                        if(confirmedHost.isNotBlank()) {
                            Text("Arquivo encontrado após redirecionamento: "+confirmedHost,
                                color=Color.LightGray,
                                style=MaterialTheme.typography.bodySmall)
                            TextButton(onClick={
                                (context.getSystemService(Context.CLIPBOARD_SERVICE)
                                    as? android.content.ClipboardManager)?.setPrimaryClip(
                                    android.content.ClipData.newPlainText("Link do vídeo",resolved))
                            }) {Text("Copiar endereço final")}
                        }
                    }
                    if(url.isNotBlank() &&
                        DownloadSourceSelection.kind(url)==DownloadSourceSelection.Kind.PAGE_OR_GATEWAY) {
                        Text(
                            "Este endereço parece uma página ou intermediário. " +
                                "O link real do vídeo pode ser diferente.",
                            color=Color.LightGray,
                            style=MaterialTheme.typography.bodySmall
                        )
                        TextButton(
                            onClick={
                                context.startActivity(
                                    Intent(context,DownloadBrowserActivity::class.java)
                                        .setData(Uri.parse(url))
                                )
                            },
                            enabled=canEdit
                        ) {Text("Encontrar vídeo no navegador")}
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text("Nome",color=Color.LightGray,
                            style=MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.width(5.dp))
                        val confirmed=sizeResult?.takeIf { (it.bytes ?: 0L)>0L }
                        if(!sizeLoading && confirmed!=null && storageBytes!=null) {
                            Text(
                                (if(confirmed.exact)"" else "≈ ")+"${Formatter.formatFileSize(context,confirmed.bytes!!)} / " +
                                    Formatter.formatFileSize(context,storageBytes!!),
                                color=Color.LightGray,fontSize=9.sp,maxLines=1,
                                overflow=TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        if(sizeLoading) {
                            CircularProgressIndicator(Modifier.size(16.dp),
                                color=Color.LightGray,strokeWidth=2.dp)
                            Spacer(Modifier.width(12.dp))
                        } else if(confirmed==null) {
                            IconButton(onClick={sizeRetry++},modifier=Modifier.size(32.dp)) {
                                Icon(Icons.Filled.Refresh,"Consultar tamanho novamente",
                                    tint=Color.LightGray,modifier=Modifier.size(20.dp))
                            }
                        }
                        IconButton(
                            modifier=Modifier.size(32.dp),
                            onClick={
                                (context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
                                    ?.setPrimaryClip(android.content.ClipData.newPlainText("Nome",name))
                            },
                        ) {
                            Icon(Icons.Filled.ContentCopy,"Copiar nome",tint=Color.LightGray,
                                modifier=Modifier.size(20.dp))
                        }
                    }
                    if(!sizeLoading && (sizeResult?.bytes ?: 0L)<=0L && url.isNotBlank()) {
                        val sizeMessage=when(sizeResult?.source) {
                            "signed-http-401" -> "O servidor exige autenticação. Abra novamente o vídeo e capture o link."
                            "signed-http-403" -> "O servidor recusou o link; ele pode ter expirado. Gere um link novo na página."
                            else -> "O servidor não informou o tamanho antes do download. Toque em atualizar para consultar novamente."
                        }
                        Text(sizeMessage,
                            color=Color.LightGray,style=MaterialTheme.typography.bodySmall)
                    }
                    TextField(
                        value=name,
                        onValueChange={name=it;nameTouched=true},
                        modifier=Modifier.fillMaxWidth(),
                        enabled=canEdit && editing==null,
                        singleLine=true,
                        textStyle=MaterialTheme.typography.bodyMedium,
                        colors=lines,
                    )
                    Text(
                        if (destination.isBlank()) "Destino: Downloads/ReiVex"
                        else "Destino: ${destinationName.ifBlank { "Pasta selecionada" }}",
                        style = MaterialTheme.typography.bodySmall, color = Color.LightGray,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(enabled = canEdit, onClick = {
                            try { folderPicker.launch(selectedDownloadTree(context, destination)) }
                            catch (_: ActivityNotFoundException) { destinationError = "O seletor de pastas do Android não está disponível." }
                        }) { Text("Escolher pasta") }
                        if (destination.isNotBlank()) TextButton(enabled = canEdit, onClick = {
                            destination = ""; destinationError = ""
                        }) { Text("Usar padrão") }
                    }
                    if (editing != null && destination != editing.json.optString("destination")) Text(
                        "Ao mudar de pasta, esta transferência começa do zero.",
                        color = Color.LightGray, style = MaterialTheme.typography.bodySmall,
                    )
                    if (destinationError.isNotBlank()) Text(destinationError, color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                    if(showSession) {
                        OutlinedTextField(hash, { hash = it }, label = { Text("Hash de referência (opcional)") },
                            modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = canEdit)
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            listOf("SHA-256", "SHA-1", "MD5").forEach { algorithm ->
                                TextButton(enabled = canEdit, onClick = { hashType = algorithm }) {
                                    Text(if (hashType == algorithm) "✓ $algorithm" else algorithm)
                                }
                            }
                        }
                        TextField(referer,{referer=it},label={Text("Referer")},
                            modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=canEdit,colors=lines)
                        TextField(cookie,{cookie=it},label={Text("Cookie")},
                            modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=canEdit,colors=lines)
                        TextField(user,{user=it},label={Text("Usuário (opcional)")},
                            modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=canEdit,colors=lines)
                        TextField(password,{password=it},label={Text("Senha (opcional)")},
                            modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=canEdit,
                            visualTransformation=PasswordVisualTransformation(),colors=lines)
                    }
                    if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error,
                        style=MaterialTheme.typography.bodySmall)
                    if(submissionError.isNotBlank()) Text(submissionError,
                        color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                }
                Row(Modifier.fillMaxWidth().padding(top=12.dp),
                    horizontalArrangement=Arrangement.End,verticalAlignment=Alignment.CenterVertically) {
                    TextButton(onClick=onDismiss,enabled=canEdit) {
                        Text("Cancelar",color=Color.LightGray)
                    }
                    TextButton(onClick=::begin,enabled=canEdit && !sizeLoading) {
                        Text(if(busy) "Iniciando…" else if(editing==null)"Iniciar" else "Retomar",
                            color=if(canEdit)Color.White else Color.Gray)
                    }
                }
            }
        }
    }

}
