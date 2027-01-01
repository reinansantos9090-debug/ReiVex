package com.reivex.browser.downloads

import com.reivex.browser.proxy.DownloadProxySettingsStore

import com.reivex.browser.ui.components.VexAlertDialog
import com.reivex.browser.profiles.BrowserProfileRepository
import android.Manifest
import android.content.*
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.text.format.Formatter
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.material.icons.automirrored.rounded.ArrowBack as RoundedArrowBack
import androidx.compose.material.icons.outlined.FileDownload as OutlinedFileDownload
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.EventBusy
import androidx.compose.material.icons.rounded.FilePresent
import androidx.compose.material.icons.rounded.HistoryToggleOff
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Segment
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.ShowChart
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.TableView
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import com.reivex.browser.archives.ArchivePreviewDialog
import com.reivex.browser.archives.canPreviewArchive
import com.reivex.browser.subtitles.SubtitleSidecarDialog
import com.reivex.browser.R
import com.reivex.browser.filehub.LocalFolderFavoritesSection
import com.reivex.browser.dashboard.downloadHubTotals
import com.reivex.browser.torrent.TorrentActivity
import com.reivex.browser.torrent.torrentIncomingIntent
import com.reivex.browser.torrent.TorrentQueue
import com.reivex.browser.torrent.ProgressiveTorrentRegistry
import com.reivex.browser.medialibrary.video.VideoBookmarkStore
import com.reivex.browser.medialibrary.video.VideoPlaybackHistory
import com.reivex.browser.medialibrary.video.VideoPlayerPreferences
import com.reivex.browser.medialibrary.video.LocalVideoCatalog
import com.reivex.browser.medialibrary.video.LocalVideoPreview
import com.reivex.browser.medialibrary.video.VideoLibraryPreferences
import com.reivex.browser.medialibrary.video.VideoLibrarySortOrder
import com.reivex.browser.medialibrary.video.formatPlayerTime
import com.reivex.browser.medialibrary.video.WithVideoPip
import com.reivex.browser.ui.motion.ReiVexPaneMotion
import com.reivex.browser.ui.motion.startReiVexPane
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexHistoryEmpty
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONObject
import java.util.Locale

data class DownloadSummary(
    val active: Int,
    val queued: Int,
    val completed: Int,
    val bytesPerSecond: Long,
    val needsReview: Int = 0,
)

fun summarizeDownloads(rows: List<DownloadItem>): DownloadSummary {
    val totals = downloadHubTotals(rows)
    return DownloadSummary(totals.active + totals.finishing, totals.queued - totals.finishing,
        totals.completed, totals.bytesPerSecond, totals.needsReview)
}

internal fun formatBitsPerSecond(bytesPerSecond: Long): String {
    val bits = (bytesPerSecond.coerceAtLeast(0L).toDouble() * 8.0)
    var value = bits
    var unit = 0
    while (value >= 1000.0 && unit < BIT_RATE_UNITS.lastIndex) {
        value /= 1000.0
        unit++
    }
    return String.format(Locale.ROOT, "%.1f %s", value, BIT_RATE_UNITS[unit])
}
private val BIT_RATE_UNITS = arrayOf("bit/s", "kbit/s", "Mbit/s", "Gbit/s", "Tbit/s")

object DownloadSnapshots {
    val items=MutableStateFlow<List<DownloadItem>>(emptyList())
    /** Publishes queue rows with in-memory live progress applied to active items. */
    fun publish(rows: List<DownloadItem>) { items.value = DownloadLiveProgress.overlay(rows) }
    internal val unreadableRows = MutableStateFlow(0)
    fun refresh(context: Context) { tryRefresh(context) }
    internal fun tryRefresh(context: Context): Boolean = runCatching {
        val snapshot = DownloadStore(context).queueRead()
        publish(snapshot.items)
        unreadableRows.value = snapshot.unreadableRows
    }.isSuccess
}

class DownloadsActivity: ComponentActivity() {
    private val paneMotion = ReiVexPaneMotion(this)
    companion object {
        internal const val EXTRA_OPEN_QUEUE = "com.reivex.browser.extra.OPEN_QUEUE"
        private val EXPLICIT_SOURCE_KEYS = listOf("url", "downloadUrl", "mediaUrl", "videoUrl",
            "streamUrl", "fileUrl", "sourceUrl", "download_url", "media_url")
        const val EXTRA_FILES_ONLY = "com.reivex.browser.extra.FILES_ONLY"
    }

    private var filesOnly by mutableStateOf(false)
    private var workspaceRequest by mutableIntStateOf(0)
    private var workspaceRequestVersion = 0
    private var incoming by mutableStateOf("")
    private var incomingTitle by mutableStateOf("")
    private var incomingCapture by mutableStateOf<String?>(null)
    private var incomingHlsHint by mutableStateOf(false)
    private var incomingName by mutableStateOf("")
    private var incomingHeaders by mutableStateOf<Map<String,String>>(emptyMap())
    private var incomingSizeHint by mutableStateOf<Long?>(null)
    private var incomingExternalSession by mutableStateOf(false)
    private var incomingExternalView by mutableStateOf(false)
    private var incomingChoices by mutableStateOf<List<DownloadSourceSelection.Candidate>>(emptyList())
    private var drainClosable = false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        paneMotion.onCreate(intent, savedInstanceState)
        if (!DownloadAdvancedPreferences(this).accepts(intent, browser = false)) { finish(); return }
        if (routeSharedMagnet(intent)) { finish(); return }
        showIntent(intent)
        setContent { ReiVexComposeTheme {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                    if (filesOnly) {
                        WithVideoPip(this@DownloadsActivity) { CompletedFilesScreen(onBack = ::finish) }
                    } else {
                        DownloadsScreen(incoming,incomingHeaders,incomingTitle,incomingName,
                            playerCapture=incomingCapture,hlsHint=incomingHlsHint,
                            initialEstimatedSize=incomingSizeHint,
                            initialCandidates=incomingChoices, workspaceRequest = workspaceRequest, onBack = ::finish,
                            initialExternalSession = incomingExternalSession,
                            initialExternalView = incomingExternalView,
                            onQueueDrainCloseEligible = { drainClosable = it })
                    }
                }
            }
        } }
    }
    override fun onResume() {
        super.onResume()
        DownloadQueueDrainActions.started(this)
    }

    override fun onPause() {
        DownloadQueueDrainActions.stopped(this)
        super.onPause()
    }

    internal fun finishDownloadsAfterDrain() {
        if (!filesOnly && drainClosable && !isFinishing && hasWindowFocus() &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        paneMotion.onSaveInstanceState(outState)
    }

    override fun finish() {
        paneMotion.beforeFinish()
        super.finish()
        paneMotion.afterFinish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!DownloadAdvancedPreferences(this).accepts(intent, browser = false)) return
        if (routeSharedMagnet(intent)) return
        setIntent(intent); showIntent(intent)
    }

    private fun routeSharedMagnet(intent: Intent): Boolean = runCatching {
        if (intent.action != Intent.ACTION_SEND || intent.type != "text/plain") return@runCatching false
        val magnet = torrentIncomingIntent(intent)?.takeIf { it.scheme == "magnet" } ?: return@runCatching false
        if (DownloadSourceSelection.choose(
                texts = listOfNotNull(intent.getStringExtra(Intent.EXTRA_SUBJECT)),
                explicitUrls = EXPLICIT_SOURCE_KEYS.mapNotNull { intent.getStringExtra(it) },
            ).isNotEmpty()
        ) return@runCatching false
        startReiVexPane(this, Intent(this, TorrentActivity::class.java)
            .setAction(Intent.ACTION_VIEW).setData(magnet))
        true
    }.getOrDefault(false)

    private fun showIntent(intent: Intent) {
        // This activity is exported for SEND/VIEW download links, so the
        // internal navigation extras additionally require the per-install
        // token only in-app senders can attach (InternalIntentGuard). An
        // explicit intent from another app gets the normal flow instead.
        val internal = InternalIntentGuard.consume(this, intent)
        // Only the plain explicit navigation intent opts into Arquivos. An
        // ACTION_VIEW/SEND or URI delivered to the exported activity still
        // enters the normal, user-confirmed download flow.
        filesOnly = internal && intent.action == null && intent.data == null &&
            intent.getBooleanExtra(EXTRA_FILES_ONLY, false)
        if (filesOnly) {
            incoming = ""
            incomingTitle = ""
            incomingName = ""
            incomingCapture = null
            incomingHlsHint = false
            incomingHeaders = emptyMap()
            incomingSizeHint = null
            incomingExternalSession = false
            incomingExternalView = false
            incomingChoices = emptyList()
            return
        }
        val explicitWorkspace = internal && intent.action == null && intent.data == null && intent.hasExtra(EXTRA_OPEN_QUEUE)
        val openQueue = explicitWorkspace && intent.getBooleanExtra(EXTRA_OPEN_QUEUE, false)
        intent.removeExtra(EXTRA_OPEN_QUEUE)
        accept(intent)
        // Links always go to the existing review flow, even when the same URL arrives again.
        if (explicitWorkspace || incoming.isNotBlank()) {
            val request = ++workspaceRequestVersion
            workspaceRequest = if (openQueue && incoming.isBlank()) request else -request
        }
    }

    private fun accept(intent: Intent) {
        val suppliedText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        val raw = if (intent.action == Intent.ACTION_SEND) suppliedText.orEmpty() else intent.dataString.orEmpty()
        val directFields=listOfNotNull(intent.dataString) +
            EXPLICIT_SOURCE_KEYS.mapNotNull { key ->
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
        val external = ExternalDownloadOfferInput.read(intent.action, intent.dataString, suppliedText)
        incomingChoices=DownloadSourceSelection.incoming(
            texts=(listOfNotNull(raw, suppliedText, intent.getStringExtra(Intent.EXTRA_SUBJECT)) + copiedItems)
                .filterNot { it.trim() == external.exactUrl },
            explicitUrls=directFields, viewData=external.exactUrl
        )
        incoming=incomingChoices.firstOrNull()?.url.orEmpty()
        incomingExternalSession = external.isolated && incoming.isNotBlank()
        incomingExternalView = intent.action == Intent.ACTION_VIEW && incomingExternalSession
        // Some sharing apps put the episode label next to the link in EXTRA_TEXT,
        // not EXTRA_TITLE. Keep only the text; do not treat the CDN path as a title.
        val sharedText=if(intent.action==Intent.ACTION_SEND) suppliedText.orEmpty() else ""
        val textLabel=DownloadSizeIntelligence.stripSizeAnnotations(
            sharedText.replace(Regex("""https?://[^\s]+""",RegexOption.IGNORE_CASE),"")
        ).trim().trim('-','–',':',' ').take(200)
        incomingTitle=sequenceOf(Intent.EXTRA_TITLE,Intent.EXTRA_SUBJECT,"title","name","forcename")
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
        val headerSource = intent.dataString?.takeIf { rawUrl ->
            runCatching { DownloadHttp.validateUrl(rawUrl) }.isSuccess
        } ?: incomingChoices.singleOrNull()?.url
        incomingHeaders = DownloadSourceSelection.scopedIncomingHeaders(
            DownloadIncomingHeaders.parse(intent), headerSource, incoming,
        )
        intent.data=null; intent.removeExtra(Intent.EXTRA_TEXT); intent.removeExtra("headers"); intent.removeExtra("com.android.browser.headers")
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(initialUrl: String = "", suppliedHeaders: Map<String,String> = emptyMap(),initialTitle: String = "",initialName: String = "",playerCapture: String? = null,hlsHint: Boolean = false,
initialEstimatedSize:Long?=null,
initialCandidates:List<DownloadSourceSelection.Candidate> = emptyList(),
workspaceRequest: Int = 0,
onWorkspaceRequestConsumed: (() -> Unit)? = null,
isActive: Boolean = true,
onImportLinks: (() -> Unit)? = null,
onOpenSettings: (() -> Unit)? = null,
onBack: (() -> Unit)? = null,
initialExternalSession: Boolean = false,
initialExternalView: Boolean = false,
onQueueDrainCloseEligible: ((Boolean) -> Unit)? = null) {
    val context=LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val store=remember(context) { DownloadStore(context) }
    val scope=rememberCoroutineScope()
    val items by DownloadSnapshots.items.collectAsStateWithLifecycle()
    val unreadableRows by DownloadSnapshots.unreadableRows.collectAsStateWithLifecycle()
    var snapshotReadFailed by remember { mutableStateOf(false) }
    var queueMenu by remember { mutableStateOf(false) }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showScheduleCenter by rememberSaveable { mutableStateOf(false) }
    var showQueueCenter by rememberSaveable { mutableStateOf(false) }
    val downloadListState = rememberLazyListState()
    val workspaceState = rememberSaveableStateHolder()
    androidx.activity.compose.BackHandler(enabled = isActive && (showScheduleCenter || showQueueCenter)) {
        showScheduleCenter = false
        showQueueCenter = false
    }
    var showStatusMenu by remember { mutableStateOf(false) }
    var newestFirst by rememberSaveable { mutableStateOf(false) }
    var categoryName by rememberSaveable { mutableStateOf("") }
    val category = DownloadCategory.entries.firstOrNull { it.name == categoryName }
    val categoryStore = remember(context) { DownloadCustomCategoryStore(context) }
    var customCategories by remember { mutableStateOf<List<DownloadCustomCategory>>(emptyList()) }
    val selectedCustomCategory = customCategories.firstOrNull { "custom:" + it.id == categoryName }
    val chosenCategoryLabel = selectedCustomCategory?.title ?: category?.label
    var showCategoryMenu by remember { mutableStateOf(false) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var nameQuery by rememberSaveable { mutableStateOf("") }
    var includeCancelled by rememberSaveable { mutableStateOf(false) }
    var selectedAgeName by rememberSaveable { mutableStateOf(DownloadAgeFilter.ANY.name) }
    var showAgeMenu by remember { mutableStateOf(false) }
    var showCustomHistoryPeriod by remember { mutableStateOf(false) }
    var customHistoryFrom by rememberSaveable { mutableIntStateOf(0) }
    var customHistoryTo by rememberSaveable { mutableIntStateOf(0) }
    var preferenceRevision by remember { mutableIntStateOf(0) }
    LaunchedEffect(categoryStore, preferenceRevision, isActive) {
        if (isActive) customCategories = withContext(Dispatchers.IO) { categoryStore.read().orEmpty() }
    }
    var initialized by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var add by remember { mutableStateOf(false) }
    var usingIncoming by remember(initialUrl, initialCandidates) { mutableStateOf(initialUrl.isNotBlank()) }
    var selectedSource by remember(initialUrl,initialCandidates) {mutableStateOf(initialUrl)}
    var sourcePicker by remember(initialUrl,initialCandidates) {
        mutableStateOf(initialCandidates.size>1)
    }
    var edit by remember { mutableStateOf<DownloadItem?>(null) }
    var duplicateRecord by remember(isActive) { mutableStateOf<DownloadItem?>(null) }
    var duplicating by remember { mutableStateOf(false) }
    var removeRecord by remember { mutableStateOf<DownloadItem?>(null) }
    var recordUndo by remember { mutableStateOf<CompletedDownloadRecordUndo?>(null) }
    var recordUndoBusy by remember { mutableStateOf(false) }
    var subtitleTarget by remember { mutableStateOf<DownloadItem?>(null) }
    var archiveTarget by remember { mutableStateOf<DownloadItem?>(null) }
    var speedChartTarget by remember(isActive) { mutableStateOf<String?>(null) }
    var segmentDetailsTarget by remember(isActive) { mutableStateOf<String?>(null) }
    var rateTarget by remember { mutableStateOf<DownloadItem?>(null) }
    var priorityTarget by remember { mutableStateOf<DownloadItem?>(null) }
    var connectionTarget by remember { mutableStateOf<DownloadItem?>(null) }
    var busy by remember { mutableStateOf(false) }
    var exportSelection by remember(isActive) { mutableStateOf<List<DownloadRecordExportCandidate>?>(null) }
    var exportPending by remember(isActive) { mutableStateOf<DownloadRecordExportPreview?>(null) }
    var exportingHistory by remember { mutableStateOf(false) }
    SideEffect {
        onQueueDrainCloseEligible?.invoke(isActive && initialized && initialUrl.isBlank() && initialCandidates.isEmpty() &&
            !add && !busy && !sourcePicker && !queueMenu && !showSearch && !showScheduleCenter && !showQueueCenter &&
            !showCustomHistoryPeriod && !showStatusMenu && !showCategoryMenu && !showAgeMenu && !exportingHistory &&
            exportSelection == null && edit == null && removeRecord == null && duplicateRecord == null && !recordUndoBusy &&
            subtitleTarget == null && archiveTarget == null && speedChartTarget == null && segmentDetailsTarget == null &&
            rateTarget == null && priorityTarget == null && connectionTarget == null)
    }
    val historyDestination = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val pending = exportPending
        exportPending = null
        if (uri?.scheme != "content" || pending == null || !isActive) {
            exportingHistory = false
        } else scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri, "w")
                        ?: throw java.io.IOException("CSV destination unavailable")
                    output.use { it.write(DownloadRecordExport.csvUtf8(pending)) }
                }
                android.widget.Toast.makeText(context, "CSV salvo no local escolhido.", android.widget.Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Não foi possível salvar o CSV."
            } finally {
                exportingHistory = false
            }
        }
    }
    var diagnosticPending by remember(isActive) { mutableStateOf<String?>(null) }
    var exportingDiagnostic by remember { mutableStateOf(false) }
    val diagnosticDestination = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val report = diagnosticPending
        diagnosticPending = null
        if (uri?.scheme != "content" || report == null || !isActive) {
            exportingDiagnostic = false
        } else scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri, "w") ?: throw java.io.IOException()
                    output.use { it.write(report.toByteArray(Charsets.UTF_8)) }
                }
                android.widget.Toast.makeText(context, "Diagnóstico salvo.", android.widget.Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Não foi possível salvar o diagnóstico."
            } finally {
                exportingDiagnostic = false
            }
        }
    }
    val notificationPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                preferenceRevision++
                scope.launch {
                    loadCompletedHistoryOnResume(
                        readScope = {
                            withContext(Dispatchers.IO) {
                                BrowserProfileRepository(context.applicationContext).selectedId()
                            }
                        },
                        readCurrentUndo = { recordUndo },
                        readLatestUndo = { profileId ->
                            withContext(Dispatchers.IO) { store.latestCompletedRecordUndo(profileId) }
                        },
                        showUndo = { recordUndo = it },
                        reportFailure = { error = it },
                    )
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(initialUrl, initialCandidates, workspaceRequest, isActive) {
        if (!isActive) return@LaunchedEffect
        if (initialUrl.isNotBlank()) {
            showScheduleCenter = false
            showQueueCenter = false
            add = true
        } else if (workspaceRequest != 0) {
            showScheduleCenter = false
            showQueueCenter = workspaceRequest > 0
        }
        if (workspaceRequest != 0) onWorkspaceRequestConsumed?.invoke()
    }
    LaunchedEffect(store, showScheduleCenter, showQueueCenter, isActive, lifecycleOwner) {
        if (!isActive || showScheduleCenter || showQueueCenter) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                withContext(Dispatchers.IO) { store.ready() }
                initialized=true
                // StateFlow emits once at startup, then after committed writes. A
                // conflated collector bounds active updates without scanning an
                // unchanged history every second while Downloads is open.
                store.queueChanges.collect {
                    val published = withContext(Dispatchers.IO) { DownloadSnapshots.tryRefresh(context) }
                    snapshotReadFailed = !published
                    if (!published) {
                        delay(2_000)
                        snapshotReadFailed = !withContext(Dispatchers.IO) { DownloadSnapshots.tryRefresh(context) }
                    }
                    delay(1_000)
                }
            } catch(cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error="Não foi possível acessar os downloads. Abra o app normalmente e tente novamente." }
        }
    }
    LaunchedEffect(recordUndo?.token) {
        val undo = recordUndo ?: return@LaunchedEffect
        delay((undo.expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(0L))
        if (recordUndo?.token == undo.token) recordUndo = null
    }
    fun action(item: DownloadItem,command: String) {
        val app = context.applicationContext
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                var undo: CompletedDownloadRecordUndo? = null
                // The bottom bar stays visible: complete a confirmed change and its
                // scheduler update even if the user switches destinations immediately.
                withContext(NonCancellable + Dispatchers.IO) {
                    when (command) {
                        "forget" -> if (item.state == "COMPLETE") {
                            undo = store.hideCompletedRecord(item, BrowserProfileRepository(app).selectedId())
                        } else store.forget(item.id).also { DownloadScheduling.clear(app,item.id) }
                        "prefer_next" -> store.preferNextEligibleDownload(item.id)
                        else -> if (command.startsWith("priority:")) {
                            store.setQueuePriority(item.id, DownloadQueuePriority.fromRank(command.substringAfter(':').toInt()))
                        } else store.control(item.id,command)
                    }
                    if (command in setOf("resume", "restart", "prefer_next")) DownloadScheduling.schedule(app)
                    DownloadSnapshots.refresh(app)
                }
                if (command == "forget") recordUndo = undo
            } catch (wait: DownloadRetryWait) {
                error = wait.message.orEmpty()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { error="Não foi possível executar esta ação. Aguarde o salvamento ou tente novamente." }
        }
    }
    fun restoreRemovedRecord() {
        val ticket = recordUndo ?: return
        if (recordUndoBusy) return
        recordUndoBusy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val currentScope = BrowserProfileRepository(context.applicationContext).selectedId()
                    store.undoCompletedRecord(ticket, currentScope)
                    DownloadSnapshots.refresh(context)
                }
                recordUndo = null
                error = "Registro restaurado. O arquivo permaneceu na pasta original."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                recordUndo = null
                error = "Não foi possível desfazer. O prazo expirou, o perfil mudou ou o registro já foi alterado."
            } finally {
                recordUndoBusy = false
            }
        }
    }
    val summary = remember(items) { summarizeDownloads(items) }
    if (removeRecord != null) VexAlertDialog(
        onDismissRequest = { removeRecord = null },
        title = { Text("Remover do histórico?") },
        text = { Text("O arquivo concluído será mantido. O registro poderá ser restaurado por 30 segundos neste mesmo perfil.") },
        confirmButton = { TextButton(onClick = {
            removeRecord?.let { action(it, "forget") }
            removeRecord = null
        }) { Text("Remover") } },
        dismissButton = { TextButton(onClick = { removeRecord = null }) { Text("Cancelar") } },
    )
    duplicateRecord?.let { item ->
        VexAlertDialog(
            onDismissRequest = { if (!duplicating) duplicateRecord = null },
            title = { Text("Duplicar download?") },
            text = { Text("A cópia de ${item.name} será criada pausada, com outro nome. Senhas, cookies, arquivos parciais e agendamentos não serão copiados.") },
            confirmButton = {
                TextButton(enabled = !duplicating, onClick = {
                    duplicating = true
                    error = ""
                    scope.launch {
                        try {
                            store.duplicatePaused(item)
                            withContext(Dispatchers.IO) { DownloadSnapshots.refresh(context) }
                            android.widget.Toast.makeText(context, "Cópia criada e pausada.", android.widget.Toast.LENGTH_SHORT).show()
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (invalid: IllegalArgumentException) { error = invalid.message ?: "Não foi possível duplicar a tarefa." }
                        catch (_: Exception) { error = "Não foi possível duplicar a tarefa." }
                        finally {
                            duplicating = false
                            duplicateRecord = null
                        }
                    }
                }) { Text(if (duplicating) "Criando…" else "Criar cópia pausada") }
            },
            dismissButton = {
                TextButton(enabled = !duplicating, onClick = { duplicateRecord = null }) { Text("Cancelar") }
            },
        )
    }
    priorityTarget?.let { item ->
        val current = DownloadQueuePriority.fromRank(item.json.optInt("priority"))
        VexAlertDialog(
            onDismissRequest = { priorityTarget = null },
            title = { Text("Prioridade na fila") },
            text = {
                Column {
                    DownloadQueuePriority.entries.forEach { priority ->
                        TextButton(onClick = {
                            priorityTarget = null
                            action(item, "priority:${priority.rank}")
                        }) { Text(if (priority == current) "${priority.label} · atual" else priority.label) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { priorityTarget = null }) { Text("Fechar") } },
        )
    }
    rateTarget?.let { item ->
        var rate by remember(item.id) { mutableIntStateOf(item.json.optInt(DOWNLOAD_ITEM_RATE)) }
        VexAlertDialog(
            onDismissRequest = { rateTarget = null },
            title = { Text("Limite deste download") },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    Text("Aplica à transferência HTTP, HLS ou DASH, inclusive em andamento. O limite global continua valendo.")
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
    connectionTarget?.let { item ->
        var choice by remember(item.id) { mutableIntStateOf(item.json.optInt(DOWNLOAD_ITEM_CONNECTIONS)) }
        VexAlertDialog(
            onDismissRequest = { connectionTarget = null },
            title = { Text("Conexões deste download") },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    Text("Em HTTP direto já segmentado, Clássico, Inteligente e Turbo aplicam a mudança nas novas partes compatíveis. Reprodução progressiva ou sem divisão usa a escolha na próxima retomada.")
                    (listOf(0) + downloadConnectionChoices).forEach { value ->
                        Row(verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { choice = value }) {
                            RadioButton(selected = choice == value, onClick = null)
                            Text(when (value) {
                                0 -> "Usar a configuração geral"
                                1 -> "1 conexão"
                                else -> "Até $value conexões"
                            })
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    connectionTarget = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                store.setIndividualConnections(item.id, choice)
                                DownloadSnapshots.refresh(context)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            error = "Não foi possível alterar as conexões. Pause o download e tente novamente."
                        }
                    }
                }) { Text("Salvar") }
            },
            dismissButton = { TextButton(onClick = { connectionTarget = null }) { Text("Cancelar") } },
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
                launchCompletedFile(context, item, share)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = COMPLETED_FILE_UNAVAILABLE
            }
        }
    }
    val presentation = remember(context) { DownloadPresentationPreferences(context) }
    DisposableEffect(presentation) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> preferenceRevision++ }
        presentation.store.registerOnSharedPreferenceChangeListener(listener)
        onDispose { presentation.store.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val showCategoryFilter = remember(presentation, preferenceRevision) { presentation.showCategoryFilter }
    val showAgeFilter = remember(presentation, preferenceRevision) { presentation.showAgeFilter }
    val speedInBits = remember(presentation, preferenceRevision) { presentation.speedInBits }
    segmentDetailsTarget?.takeIf { isActive }?.let { id ->
        val selected = items.firstOrNull { it.id == id }
        if (selected != null) DownloadSegmentDetailsDialog(selected, onDismiss = { segmentDetailsTarget = null })
    }
    speedChartTarget?.takeIf { isActive }?.let { id ->
        val live = items.firstOrNull { it.id == id }
        VexAlertDialog(
            onDismissRequest = { speedChartTarget = null },
            title = { Text(live?.name ?: "Download indisponível", maxLines = 2) },
            text = {
                if (live != null) TransferSpeedChart(
                    transferId = id,
                    generation = live.generation,
                    // The queue also writes zero when claiming a job, before measuring traffic.
                    measuredBytesPerSecond = (live.json.opt("speed") as? Number)?.toLong()
                        ?.takeIf { live.state == "DOWNLOADING" && it > 0L },
                    downloadedBytes = live.bytes,
                    paused = live.state == "PAUSED",
                    bitsPerSecond = speedInBits,
                ) else Text("O registro não está mais disponível.")
            },
            confirmButton = { TextButton(onClick = { speedChartTarget = null }) { Text("Fechar") } },
        )
    }
    val rowDensity = remember(presentation, preferenceRevision) { presentation.rowDensity }
    val rowTones = remember(presentation, preferenceRevision) {
        DownloadRowColorTarget.entries.associateWith(presentation::rowTone)
    }
    val colorScheme = MaterialTheme.colorScheme
    val rowPalette = remember(colorScheme, rowTones) { downloadRowPalette(colorScheme, rowTones) }
    val showSize = remember(presentation, preferenceRevision) { presentation.showSize }
    val showSpeed = remember(presentation, preferenceRevision) { presentation.showSpeed }
    val speedDisplay = remember(presentation, preferenceRevision) { presentation.speedDisplay }
    val groupMenu = remember(presentation, preferenceRevision) { presentation.groupMenu }
    val combineQueueAndCompleted = remember(presentation, preferenceRevision) { presentation.combineQueueAndCompleted }
    val showEta = remember(presentation, preferenceRevision) { presentation.showEstimatedTime }
    val showParts = remember(presentation, preferenceRevision) { presentation.showPlaylistPartProgress }
    val showProgressAtBottom = remember(presentation, preferenceRevision) { presentation.showProgressAtBottom }
    val progressHeightDp = remember(presentation, preferenceRevision) { presentation.progressHeightDp }
    val progressDisplay = remember(presentation, preferenceRevision) { presentation.progressDisplay }
    val showFullFilename = remember(presentation, preferenceRevision) { presentation.showFullFilename }
    val showQueueFromFile = remember(presentation, preferenceRevision) { presentation.showQueueFromFileIcon }
    val pullToRefreshEnabled = remember(presentation, preferenceRevision) { presentation.pullToRefresh }
    val showFloatingBrowser = remember(presentation, preferenceRevision) { presentation.showFloatingBrowser }
    val swapFloatingButtons = remember(presentation, preferenceRevision) { presentation.swapFloatingButtons }
    val floatingActions = remember(showFloatingBrowser, swapFloatingButtons) {
        downloadFloatingActions(showFloatingBrowser, swapFloatingButtons)
    }
    var refreshing by remember { mutableStateOf(false) }
    val customFrom = remember(customHistoryFrom) { DownloadHistoryDay.unpack(customHistoryFrom) }
    val customTo = remember(customHistoryTo) { DownloadHistoryDay.unpack(customHistoryTo) }
    val selectedAgeFilter = DownloadAgeFilter.entries.firstOrNull { it.name == selectedAgeName }
        ?.takeUnless { it == DownloadAgeFilter.CUSTOM && (customFrom == null || customTo == null ||
            customFrom.packed > customTo.packed) } ?: DownloadAgeFilter.ANY
    var historyClock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(isActive, showAgeFilter, selectedAgeFilter) {
        if (!isActive || !showAgeFilter || selectedAgeFilter == DownloadAgeFilter.ANY) return@LaunchedEffect
        while (true) {
            historyClock = System.currentTimeMillis()
            // This does not reread SQLite. Visible tabs refresh time/date after
            // a date rollover, time adjustment, or a resume from background.
            kotlinx.coroutines.delay(60_000L - Math.floorMod(historyClock, 60_000L))
        }
    }
    val zone = java.util.TimeZone.getDefault()
    val locale = context.resources.configuration.locales[0] ?: java.util.Locale.getDefault()
    val historyBounds = remember(selectedAgeFilter, historyClock, zone, locale, customFrom, customTo) {
        if (selectedAgeFilter.isCalendar) downloadHistoryRange(selectedAgeFilter, historyClock, zone, locale,
            customFrom, customTo)
        else null
    }
    if (showCustomHistoryPeriod && isActive && showAgeFilter) {
        val today = downloadHistoryDayAt(System.currentTimeMillis(), zone)
        DownloadHistoryPeriodDialog(customFrom ?: today, customTo ?: today, onApply = { from, to ->
            customHistoryFrom = from.packed
            customHistoryTo = to.packed
            selectedAgeName = DownloadAgeFilter.CUSTOM.name
            showCustomHistoryPeriod = false
        }, onClose = { showCustomHistoryPeriod = false })
    }
    val rollingClock = if (showAgeFilter && !selectedAgeFilter.isCalendar) historyClock else 0L
    val allDownloads = remember(items, category, selectedCustomCategory, nameQuery, includeCancelled, showCategoryFilter, showAgeFilter,
        selectedAgeFilter, historyBounds, rollingClock) {
        val now = System.currentTimeMillis()
        items.filter { item ->
            val categoryMatch = when {
                !showCategoryFilter -> true
                selectedCustomCategory != null -> DownloadFileKind.extension(item.name.trim()) in selectedCustomCategory.extensions
                category == null -> true
                else -> downloadLibraryMatches(item.state, item.mime, item.name, category, "", includeCancelled)
            }
            val queryMatch = nameQuery.isBlank() || item.name.contains(nameQuery, ignoreCase = true)
            val cancellationMatch = includeCancelled || item.state != "CANCELLED"
            val ageMatch = !showAgeFilter || if (selectedAgeFilter.isCalendar) {
                historyBounds?.matches(downloadHistoryDate(selectedAgeFilter, item.state == "COMPLETE",
                    item.completedAtEpochMillis, item.json.optLong("created"))) == true
            } else downloadAgeMatches(item.json.optLong("created"), selectedAgeFilter, now)
            categoryMatch && queryMatch && cancellationMatch && ageMatch
        }
    }
    val (completed, inProgress) = remember(allDownloads) {
        allDownloads.filter { it.state != "CANCELLED" }.partition { it.state == "COMPLETE" }
    }
    val advanced = remember(context) { DownloadAdvancedPreferences(context) }
    // Inline settings can write while this Activity remains resumed.
    DisposableEffect(advanced) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "visible_filters" || key == AdvancedDownloadFlag.SHOW_COUNT.key) {
                preferenceRevision++
            }
        }
        advanced.store.registerOnSharedPreferenceChangeListener(listener)
        onDispose { advanced.store.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val availableFilters = remember(advanced, preferenceRevision, isActive, combineQueueAndCompleted) {
        (advanced.filters + if (combineQueueAndCompleted) setOf(AdvancedDownloadFilter.ALL) else emptySet())
            .sortedBy { it.ordinal }
    }
    val showCounts = remember(advanced, preferenceRevision, isActive) { advanced.enabled(AdvancedDownloadFlag.SHOW_COUNT) }
    val selectedFilter = AdvancedDownloadFilter.entries.getOrNull(selectedTab)?.takeIf { it in availableFilters }
        ?: availableFilters.first()
    val failed = remember(allDownloads) { allDownloads.filter { it.state in setOf("ERROR", "CORRUPT") } }
    val scheduled = remember(allDownloads) {
        val now = System.currentTimeMillis()
        allDownloads.filter { scheduledTransferStart(it.state, it.json.optLong("earliestStart"), now) != null }
    }
    val byFilter = mapOf(AdvancedDownloadFilter.ALL to allDownloads, AdvancedDownloadFilter.PENDING to inProgress,
        AdvancedDownloadFilter.COMPLETE to completed, AdvancedDownloadFilter.FAILED to failed, AdvancedDownloadFilter.SCHEDULED to scheduled)
    val matching = byFilter.getValue(selectedFilter)
    val visible = if (newestFirst) matching else matching.asReversed()
    val combinedSections = remember(visible, combineQueueAndCompleted, selectedFilter) {
        if (combineQueueAndCompleted && selectedFilter == AdvancedDownloadFilter.ALL)
            downloadCombinedSections(visible) { it.state == "COMPLETE" } else null
    }
    fun label(filter: AdvancedDownloadFilter): String {
        val name = if (combineQueueAndCompleted && filter == AdvancedDownloadFilter.ALL) "Fila e concluídos"
            else filter.label
        return if (showCounts) "$name (${byFilter.getValue(filter).size})" else name
    }
    fun newDownload() {
        usingIncoming = false; selectedSource = ""; sourcePicker = false; edit = null; error = ""; add = true
    }
    if (showScheduleCenter || showQueueCenter) {
        val sections: (@Composable (Boolean) -> Unit)? = if (showScheduleCenter) null else { enabled ->
            DownloadsWorkspaceSelector(inQueue = true, enabled = enabled, queueCount = summary.queued.takeIf { showCounts }, onSelect = { showQueueCenter = it })
        }
        workspaceState.SaveableStateProvider(if (showScheduleCenter) "scheduled" else "queue") {
            TransferCenterScreen(onBack = { showScheduleCenter = false; showQueueCenter = false },
                scheduledOnly = showScheduleCenter, workspaceSelector = sections, isActive = isActive,
                onAddDownload = if (showScheduleCenter) null else ({
                    showQueueCenter = false
                    newDownload()
                }))
        }
        return
    }
    exportSelection?.takeIf { isActive }?.let { candidates ->
        val choices = remember(candidates) { candidates.mapIndexed { index, item ->
            DownloadExportChoice(index.toString(), item.filename, item.status.label, canIncludeLink = false)
        } }
        DownloadExportSelectionDialog(choices, DownloadRecordExport.MAX_ROWS,
            onReview = { selected, _ ->
                // History cannot prove normal/no-auth provenance. Never read the sealed source,
                // cookies or headers just to prepare this metadata-only export.
                val preview = DownloadRecordExport.preview(candidates,
                    selected.mapNotNull(String::toIntOrNull).toSet(), includeLinks = false)
                if (preview.canExport && preview.omittedCount == 0 && !exportingHistory) {
                    exportSelection = null
                    exportPending = preview
                    exportingHistory = true
                    runCatching { historyDestination.launch("reivex-downloads.csv") }.onFailure {
                        exportPending = null
                        exportingHistory = false
                        error = "Não foi possível abrir o local de salvamento do CSV."
                    }
                } else {
                    exportSelection = null
                    error = "A seleção não pôde ser exportada inteira. Escolha menos downloads."
                }
            },
            onDismiss = { exportSelection = null },
        )
    }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    val useExpandedHeader = maxHeight >= 480.dp
    Column(Modifier.widthIn(max = 520.dp).fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection)) {
        val title: @Composable () -> Unit = { Text("Downloads", modifier = Modifier.semantics { heading() }) }
        val back: @Composable () -> Unit = {
            if (onBack != null) IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.RoundedArrowBack, "Voltar")
            }
        }
        val actions: @Composable RowScope.() -> Unit = {
            IconButton(onClick = { startReiVexPane(context, Intent(context, DownloadBrowserActivity::class.java)) }) {
                Icon(Icons.Filled.Public, "Abrir navegador")
            }
            Box {
                IconButton(onClick = { queueMenu = true }, enabled = !busy) {
                    Icon(Icons.Filled.MoreVert, "Opções de downloads")
                }
                DropdownMenu(expanded = queueMenu, onDismissRequest = { queueMenu = false }) {
                    if (groupMenu) DownloadListMenuHeading("Ferramentas")
                    onImportLinks?.let { open ->
                        DropdownMenuItem(text = { Text("Importar links") }, leadingIcon = { Icon(Icons.Rounded.PlaylistAdd, contentDescription = null) }, onClick = { queueMenu = false; open() })
                    }
                    if (!groupMenu) onOpenSettings?.let { open ->
                        DropdownMenuItem(text = { Text("Configurações") }, leadingIcon = { Icon(Icons.Rounded.Settings, contentDescription = null) }, onClick = { queueMenu = false; open() })
                    }
                    DropdownMenuItem(
                        text = { Text("Torrents") }, leadingIcon = { Icon(Icons.Rounded.Hub, contentDescription = null) },
                        onClick = { queueMenu = false; context.startActivity(Intent(context, TorrentActivity::class.java)) },
                    )
                    DropdownMenuItem(
                        text = { Text("Agendador") }, leadingIcon = { Icon(Icons.Rounded.EventAvailable, contentDescription = null) },
                        onClick = { queueMenu = false; showScheduleCenter = true },
                    )
                    if (groupMenu) DownloadListMenuHeading("Lista")
                    DropdownMenuItem(
                        text = { Text(if (showSearch) "Fechar busca" else "Buscar por nome") },
                        leadingIcon = { Icon(Icons.Filled.Search, null) },
                        onClick = { queueMenu = false; showSearch = !showSearch; if (!showSearch) nameQuery = "" },
                    )
                    DropdownMenuItem(
                        text = { Text(if (includeCancelled) "Ocultar cancelados" else "Mostrar cancelados") },
                        onClick = { queueMenu = false; includeCancelled = !includeCancelled; if (includeCancelled) selectedTab = 0 },
                    )
                    if (showCategoryFilter) DropdownMenuItem(
                        text = { Text(chosenCategoryLabel?.let { "Categorias: $it" } ?: "Categorias") },
                        leadingIcon = { Icon(Icons.Filled.Folder, null) },
                        trailingIcon = { Icon(Icons.Filled.ArrowDropDown, null) },
                        onClick = { queueMenu = false; showCategoryMenu = true },
                    )
                    if (groupMenu) onOpenSettings?.let { open ->
                        DownloadListMenuHeading("Preferências")
                        DropdownMenuItem(text = { Text("Configurações") }, leadingIcon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                            onClick = { queueMenu = false; open() })
                    }
                    if (initialized) {
                        HorizontalDivider()
                        Text(
                            "${summary.active} ativos · ${summary.queued} na fila · ${summary.completed} concluídos" +
                                if (summary.needsReview > 0) "\n${summary.needsReview} para revisar" else "",
                            modifier = Modifier.widthIn(max = 280.dp).padding(12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                DropdownMenu(expanded = showCategoryMenu && showCategoryFilter, onDismissRequest = { showCategoryMenu = false }) {
                    DropdownMenuItem(text = { Text("Todas as categorias") }, leadingIcon = { Icon(Icons.Rounded.Category, contentDescription = null) },
                        trailingIcon = { if (chosenCategoryLabel == null) Icon(Icons.Filled.Check, "Selecionada") },
                        onClick = { categoryName = ""; showCategoryMenu = false })
                    DownloadCategory.entries.forEach { entry ->
                        DropdownMenuItem(text = { Text(entry.label) },
                            trailingIcon = { if (category == entry) Icon(Icons.Filled.Check, "Selecionada") },
                            onClick = { categoryName = entry.name; showCategoryMenu = false })
                    }
                    if (customCategories.isNotEmpty()) {
                        HorizontalDivider()
                        customCategories.forEach { entry ->
                            DropdownMenuItem(text = { Text(entry.title) },
                                leadingIcon = { Icon(entry.icon.glyph, contentDescription = null) },
                                trailingIcon = { if (selectedCustomCategory?.id == entry.id) Icon(Icons.Filled.Check, "Selecionada") },
                                onClick = { categoryName = "custom:" + entry.id; showCategoryMenu = false })
                        }
                    }
                }
            }
        }
        if (useExpandedHeader) {
            LargeTopAppBar(title = title, navigationIcon = back, actions = actions,
                windowInsets = WindowInsets(0, 0, 0, 0), scrollBehavior = scrollBehavior)
        } else {
            TopAppBar(title = title, navigationIcon = back, actions = actions,
                windowInsets = WindowInsets(0, 0, 0, 0))
        }
        DownloadsWorkspaceSelector(inQueue = false, enabled = !busy, queueCount = summary.queued.takeIf { showCounts }, onSelect = { showQueueCenter = it })
        if (initialized) DownloadsSummaryStrip(summary, speedInBits)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box {
                    FilledTonalButton(
                        onClick = { showStatusMenu = true },
                        shape = MaterialTheme.shapes.small,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(label(selectedFilter))
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = showStatusMenu, onDismissRequest = { showStatusMenu = false }) {
                        availableFilters.forEach { filter ->
                            DropdownMenuItem(text = { Text(label(filter)) }, onClick = {
                                selectedTab = filter.ordinal; showStatusMenu = false
                            })
                        }
                    }
                }
                if (showAgeFilter) Box {
                    TextButton(onClick = { showAgeMenu = true }) {
                        Text(if (selectedAgeFilter == DownloadAgeFilter.CUSTOM && customFrom != null && customTo != null)
                            "${customFrom.label()} a ${customTo.label()}" else selectedAgeFilter.label)
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = showAgeMenu, onDismissRequest = { showAgeMenu = false }) {
                        DownloadAgeFilter.entries.forEach { filter ->
                            DropdownMenuItem(text = { Text(filter.label) }, onClick = {
                                showAgeMenu = false
                                if (filter == DownloadAgeFilter.CUSTOM) showCustomHistoryPeriod = true
                                else selectedAgeName = filter.name
                            })
                        }
                    }
                }
            }
            IconButton(onClick = { newestFirst = !newestFirst }, enabled = !busy) {
                Icon(Icons.Filled.SwapVert, if (newestFirst) "Ordenar: mais antigos primeiro" else "Ordenar: mais recentes primeiro")
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        if (includeCancelled) Text(
            "Cancelados aparecem em Todos.",
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (showSearch) OutlinedTextField(
            value = nameQuery, onValueChange = { nameQuery = it.take(200) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            label = { Text("Buscar pelo nome") }, singleLine = true,
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = {
                if (nameQuery.isNotBlank()) IconButton(onClick = { nameQuery = "" }) {
                    Icon(Icons.Filled.Close, "Limpar busca")
                }
            },
        )
        if (!remember(context, preferenceRevision, isActive) { DownloadManualService.admits(context) })
            Text("Serviço de downloads HTTP parado. Use Iniciar serviço em Fila e transferências.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        if (snapshotReadFailed) Text("Não foi possível atualizar a lista. Mostrando a última leitura disponível.",
            color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
        if (unreadableRows > 0) Text("Alguns registros não puderam ser lidos e foram preservados.",
            color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
        recordUndo?.let { undo ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Registro removido. O arquivo foi mantido.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = !recordUndoBusy && undo.expiresAtMillis > System.currentTimeMillis(),
                    onClick = ::restoreRemovedRecord) { Text("Desfazer") }
            }
        }
        if (!initialized && error.isBlank()) LinearProgressIndicator(Modifier.fillMaxWidth())
        Box(Modifier.weight(1f).fillMaxWidth()) {
            OptionalDownloadRefresh(
                isRefreshing = refreshing,
                enabled = pullToRefreshEnabled,
                onRefresh = {
                    if (!refreshing) {
                        refreshing = true
                        scope.launch {
                            try {
                                val fresh = withContext(Dispatchers.IO) { DownloadStore(context).all() }
                                DownloadSnapshots.items.value = fresh
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                error = "Não foi possível atualizar a lista de downloads."
                            } finally {
                                refreshing = false
                            }
                        }
                    }
                },
                modifier = Modifier.fillMaxSize(),
            ) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = downloadListState,
                    contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 112.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                if (initialized && visible.isEmpty()) item {
                    val filtered = (showCategoryFilter && chosenCategoryLabel != null) || nameQuery.isNotBlank() ||
                        (showAgeFilter && selectedAgeFilter != DownloadAgeFilter.ANY) ||
                        selectedFilter != AdvancedDownloadFilter.ALL
                    VexHistoryEmpty(
                        text = if (filtered) "Nada encontrado. Ajuste os filtros ou a busca."
                            else "Nenhum download. Seus downloads aparecerão aqui.",
                        icon = Icons.Outlined.OutlinedFileDownload,
                        modifier = Modifier.fillParentMaxHeight().fillMaxWidth(),
                    )
                }
                fun LazyListScope.renderCards(records: List<DownloadItem>) {
                items(records, key = { "download:${it.id}" }) { item ->
                    var menu by remember(item.id) { mutableStateOf(false) }
                    val name = item.name
                    val state = item.state
                    val mime = item.mime
                    val fileCategory = remember(mime, name) { DownloadCategory.from(mime, name) }
                    val httpStatus = item.json.optInt("lastHttpStatus", -1)
                    val webDavSource = item.json.optBoolean(DOWNLOAD_WEBDAV_SOURCE)
                    val primary = downloadCardAction(state, httpStatus)
                        .takeUnless { webDavSource && it == DownloadCardAction.RENEW_LINK }
                    val retryDeadline = protectedDownloadRetryUntil(state,item.json.optLong("nextAttempt"),
                        httpStatus,item.json.optLong(DOWNLOAD_SERVER_RETRY_UNTIL))
                    val retryAllowed = retryDeadline <= System.currentTimeMillis()
                    val percent = downloadPercent(item)
                    val progress = remember(state, percent) { downloadCardProgress(state, percent) }
                    DownloadFileCard(
                        name = name,
                        category = fileCategory,
                        progress = progress,
                        onOpenQueue = if (showQueueFromFile && progress != DownloadCardProgress.Hidden)
                            ({ showQueueCenter = true }) else null,
                        fullFilename = showFullFilename,
                        progressAtBottom = showProgressAtBottom,
                        progressHeightDp = progressHeightDp,
                        rowDensity = rowDensity,
                        rowPalette = rowPalette,
                        primaryAction = if (primary == null) null else ({
                            when (primary) {
                                DownloadCardAction.OPEN -> DownloadCardPrimaryAction(onClick = { useCompletedFile(item, false) }) {
                                    Icon(painterResource(R.drawable.ic_reivex_download_complete_circle),
                                        contentDescription = "Abrir arquivo concluído", modifier = Modifier.size(24.dp))
                                }
                                DownloadCardAction.PAUSE -> DownloadCardPrimaryAction(onClick = { action(item, "pause") }) {
                                    Icon(Icons.Filled.Pause, "Pausar download")
                                }
                                DownloadCardAction.RESUME -> DownloadCardPrimaryAction(onClick = { action(item, "resume") }, enabled = retryAllowed) {
                                    Icon(Icons.Filled.PlayArrow, "Retomar download")
                                }
                                DownloadCardAction.RENEW_LINK -> DownloadCardPrimaryAction(onClick = { edit=item; add=true }) {
                                    Icon(Icons.Filled.Link, "Atualizar link")
                                }
                                DownloadCardAction.RESTART -> DownloadCardPrimaryAction(onClick = { action(item, "restart") }, enabled = retryAllowed) {
                                    Icon(Icons.Filled.Refresh, "Baixar novamente")
                                }
                            }
                        }),
                        menu = if (state == "SAVING" || state == "CANCELLED") null else ({
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Opções de $name") }
                                DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                                    if (groupMenu) DownloadListMenuHeading(
                                        when (state) {
                                            "COMPLETE" -> "Arquivo concluído"
                                            "ERROR", "CORRUPT", "WAITING" -> "Ações"
                                            else -> "Gerenciar transferência"
                                        },
                                    )
                                    if (downloadCopyEligibleState(item.json)) DropdownMenuItem(
                                        text = { Text("Duplicar tarefa") }, leadingIcon = { Icon(Icons.Rounded.LibraryAdd, contentDescription = null) },
                                        onClick = { menu = false; duplicateRecord = item },
                                    )
                                    if (item.state in setOf("DOWNLOADING", "PAUSED", "QUEUED", "WAITING")) {
                                        DropdownMenuItem(text = { Text("Gráfico de velocidade") }, leadingIcon = { Icon(Icons.Rounded.ShowChart, contentDescription = null) },
                                            onClick = { menu = false; speedChartTarget = item.id })
                                    }
                                    if (item.state in setOf("QUEUED", "WAITING", "PAUSED")) {
                                        DropdownMenuItem(text = { Text("Agendar início") }, leadingIcon = { Icon(Icons.Rounded.Schedule, contentDescription = null) },
                                            onClick = { menu = false; pickEarliest(item) })
                                        if (item.json.optLong("earliestStart") > System.currentTimeMillis())
                                            DropdownMenuItem(text = { Text("Remover agendamento") }, leadingIcon = { Icon(Icons.Rounded.EventBusy, contentDescription = null) },
                                                onClick = { menu = false; updateEarliest(item, 0L) })
                                    }
                                    if (item.state in editableItemRateStates || item.state == "DOWNLOADING") {
                                        DropdownMenuItem(text = { Text("Prioridade na fila") },
                                            leadingIcon = { Icon(Icons.Rounded.Flag, contentDescription = null) },
                                            onClick = { menu = false; priorityTarget = item })
                                    }
                                    if (item.state in setOf("QUEUED", "WAITING")) {
                                        DropdownMenuItem(text = { Text("Forçar download quando permitido") },
                                            leadingIcon = { Icon(Icons.Rounded.FastForward, contentDescription = null) },
                                            onClick = { menu = false; action(item, "prefer_next") })
                                    }
                                    if ((item.state in editableItemRateStates || item.state == "DOWNLOADING") && !item.json.optBoolean("adaptiveDash") &&
                                        !item.json.optBoolean("hls")) {
                                        DropdownMenuItem(text = { Text("Conexões deste download") }, leadingIcon = { Icon(Icons.Rounded.Cable, contentDescription = null) },
                                            onClick = { menu = false; connectionTarget = item })
                                    }
                                    if (item.state in editableItemRateStates || item.state == "DOWNLOADING") {
                                        DropdownMenuItem(text = { Text("Limite de velocidade deste download") }, leadingIcon = { Icon(Icons.Rounded.Speed, contentDescription = null) },
                                            onClick = { menu = false; rateTarget = item })
                                    }
                                    if(item.state !in setOf("SAVING", "COMPLETE", "CANCELLED")) DropdownMenuItem(text={Text("Cancelar")},leadingIcon={Icon(Icons.Filled.Close,null)},onClick={menu=false;action(item,"cancel")})
                                    if (item.state == "COMPLETE") {
                                        DropdownMenuItem(text = { Text("Compartilhar arquivo") }, leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) }, onClick = { menu = false; useCompletedFile(item, true) })
                                        if (canPreviewArchive(item)) DropdownMenuItem(
                                            text = { Text("Ver conteúdo do arquivo") }, leadingIcon = { Icon(Icons.Rounded.Inventory2, contentDescription = null) },
                                            onClick = { menu = false; archiveTarget = item },
                                        )
                                        if (fileCategory == DownloadCategory.VIDEO) DropdownMenuItem(
                                            text = { Text("Adicionar legenda por link") }, leadingIcon = { Icon(Icons.Rounded.Subtitles, contentDescription = null) },
                                            onClick = { menu = false; subtitleTarget = item },
                                        )
                                        DropdownMenuItem(text = { Text("Remover do histórico") }, leadingIcon = { Icon(Icons.Rounded.HistoryToggleOff, contentDescription = null) }, onClick = { menu = false; removeRecord = item })
                                    }
                                    if(false) DropdownMenuItem(
                                        text={Text("Copiar diagnóstico")},
                                        leadingIcon={Icon(Icons.Filled.ContentCopy,null)},
                                        onClick={
                                            menu=false
                                            // No URL, signatures, authorization or cookies are ever copied.
                                            val snapshot=listOf(
                                                "Estado: "+item.state,
                                                "Fonte: "+item.json.optString("sourceHost","não registrada"),
                                                "Último servidor que respondeu: "+item.json.optString("effectiveHost","não confirmado"),
                                                "Etapa: "+item.json.optString("lastFailurePhase","unknown"),
                                                "Falha: "+item.json.optString("lastFailureKind","unknown"),
                                                "DNS: "+downloadDnsStageLabel(item.json.optString(DOWNLOAD_LAST_DNS_STAGE)),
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
                                    if (false) DropdownMenuItem(
                                        text = { Text("Salvar diagnóstico sem dados sensíveis") }, leadingIcon = { Icon(Icons.Rounded.SaveAlt, contentDescription = null) },
                                        enabled = !exportingDiagnostic,
                                        onClick = {
                                            menu = false
                                            diagnosticPending = DownloadDiagnosticReport.render(item.json)
                                            exportingDiagnostic = true
                                            runCatching { diagnosticDestination.launch("reivex-diagnostico.txt") }
                                                .onFailure {
                                                    diagnosticPending = null
                                                    exportingDiagnostic = false
                                                    error = "Não foi possível abrir o seletor para salvar o diagnóstico."
                                                }
                                        },
                                    )
                                    if(!webDavSource && item.state in setOf("ERROR","PAUSED","WAITING")) DropdownMenuItem(text={Text("Atualizar link")}, leadingIcon = { Icon(Icons.Rounded.Autorenew, contentDescription = null) },onClick={menu=false;edit=item;add=true})
                                }
                            }
                        }),
                    ) {
                        val stateLabel = DownloadState.labels[state] ?: state
                        val stateColor = when (state) {
                            "ERROR", "CORRUPT" -> rowPalette.error
                            else -> rowPalette.state
                        }
                        val percentLabel = percent?.takeIf {
                            progress is DownloadCardProgress.Fraction && progressDisplay != DownloadProgressDisplay.SIZE
                        }
                        Text(
                            text = if (percentLabel != null) "$stateLabel · $percentLabel%" else stateLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = stateColor,
                        )

                        val displayTotal = if (showSize || showEta) downloadDisplaySize(item) else null
                        val hlsCount = item.json.optInt("hlsCount")
                        val parts = if (showParts && item.total <= 0 && hlsCount > 0)
                            "${item.json.optInt("hlsIndex").coerceIn(0, hlsCount)} / $hlsCount partes concluídas" else ""
                        val metadata = if (showSize) {
                            val received = Formatter.formatFileSize(context, item.bytes)
                            val total = if (displayTotal != null) {
                                (if (displayTotal.exact) "" else "≈ ") +
                                    Formatter.formatFileSize(context, if (displayTotal.exact) displayTotal.bytes
                                        else DownloadSizeIntelligence.roundedForDisplay(displayTotal.bytes))
                            } else "tamanho a confirmar"
                            when {
                                state == "COMPLETE" && item.bytes > 0L -> received
                                state == "COMPLETE" || (state == "QUEUED" && item.bytes == 0L) -> total
                                else -> "$received / $total"
                            }
                        } else ""
                        if (parts.isNotBlank()) Text(parts, style = MaterialTheme.typography.bodySmall,
                            color = rowPalette.info)
                        val rate = item.json.optLong("speed").takeIf { state == "DOWNLOADING" && it > 0 }
                        val etaTotal = item.total.takeIf { it > item.bytes } ?: displayTotal?.bytes?.takeIf { it > item.bytes }
                        val eta = rate?.takeIf { etaTotal != null }?.let { speed ->
                            android.text.format.DateUtils.formatElapsedTime((etaTotal!! - item.bytes) / speed)
                        }
                        val speedLabel = (if (showSpeed) item.downloadRate(speedDisplay) else null)?.let {
                            val formatted = if (speedInBits) formatBitsPerSecond(it) else "${Formatter.formatFileSize(context, it)}/s"
                            if (speedDisplay == DownloadSpeedDisplay.AVERAGE) "Média: $formatted" else formatted
                        }.orEmpty()
                        val metrics = downloadCardMetricLabel(progressDisplay, metadata, speedLabel)
                        if (metrics.isNotEmpty()) Text(metrics, style = MaterialTheme.typography.bodyMedium, color = rowPalette.info)
                        val queueWaitUntil = downloadQueueWaitUntil(state,
                            item.json.optLong("nextAttempt"),
                            item.json.optLong(DOWNLOAD_SERVER_RETRY_UNTIL),
                            System.currentTimeMillis())
                        val waitDeadline = queueWaitUntil
                            ?: retryDeadline.takeIf { !retryAllowed && state in setOf("ERROR","PAUSED") }
                        if (waitDeadline != null) {
                            val date = java.util.Date(waitDeadline)
                            val waitingLabel = if (item.json.optLong(DOWNLOAD_SERVER_RETRY_UNTIL) >= waitDeadline &&
                                item.json.optLong(DOWNLOAD_SERVER_RETRY_UNTIL) > 0)
                                "O servidor pediu aguardar até " else "Nova tentativa disponível em "
                            Text(waitingLabel + android.text.format.DateFormat.getMediumDateFormat(context).format(date) + " às " +
                                android.text.format.DateFormat.getTimeFormat(context).format(date),
                                style = MaterialTheme.typography.bodySmall)
                        }
                        val earliest = item.json.optLong("earliestStart")
                        val canSchedule = state == "QUEUED" || state == "WAITING" || state == "PAUSED"
                        if (earliest > System.currentTimeMillis() && canSchedule) {
                            val date = java.util.Date(earliest)
                            Text("Não antes de ${android.text.format.DateFormat.getMediumDateFormat(context).format(date)} às ${android.text.format.DateFormat.getTimeFormat(context).format(date)}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        val priority = DownloadQueuePriority.fromRank(item.json.optInt("priority"))
                        if (priority != DownloadQueuePriority.STANDARD && canSchedule)
                            Text("Prioridade: ${priority.label}", style = MaterialTheme.typography.bodySmall)
                        if (item.json.optBoolean(DOWNLOAD_PREFER_NEXT) && state in DownloadState.pending)
                            Text("Preferência assim que a fila permitir", style = MaterialTheme.typography.bodySmall)
                        if (eta != null && showEta) Text("Tempo restante: ≈ $eta", style = MaterialTheme.typography.bodySmall,
                            color = rowPalette.info)
                        if (state == "COMPLETE") {
                            val fallback=item.json.optString("streamOutputFallback")
                            if (fallback.isNotBlank())
                                Text(fallback, style = MaterialTheme.typography.bodySmall,
                                    color = rowPalette.info)
                        }
                        val reason = item.json.optString("message")
                            .takeIf { state == "ERROR" || state == "CORRUPT" || state == "PAUSED" || state == "WAITING" || state == "QUEUED" || state == "CANCELLED" }
                            .orEmpty()
                        if (reason.isNotBlank() && reason != stateLabel) {
                            Text(reason, style = MaterialTheme.typography.bodyMedium,
                                color = rowPalette.info, maxLines = 2)
                        }
                    }
                }
                }
                if (combinedSections == null) {
                    renderCards(visible)
                } else {
                    val (unfinished, finished) = combinedSections
                    if (unfinished.isNotEmpty()) {
                        item(key = "download-heading:queue") { DownloadListMenuHeading("Fila e outros não concluídos") }
                        renderCards(unfinished)
                    }
                    if (finished.isNotEmpty()) {
                        item(key = "download-heading:complete") { DownloadListMenuHeading("Concluídos") }
                        renderCards(finished)
                    }
                }
                }
            }
            @Composable
            fun addDownloadButton() {
                FloatingActionButton(
                    onClick = ::newDownload,
                    modifier = Modifier.size(56.dp),
                    shape = MaterialTheme.shapes.large,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Icon(Icons.Outlined.OutlinedFileDownload, "Adicionar download")
                }
            }
            @Composable
            fun browserButton() {
                ExtendedFloatingActionButton(
                    onClick = { startReiVexPane(context, Intent(context, DownloadBrowserActivity::class.java)) },
                    icon = { Icon(Icons.Filled.Public, null) },
                    text = { Text("Navegador") },
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Column(
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.End,
            ) {
                floatingActions.forEach { button ->
                    when (button) {
                        DownloadFloatingAction.ADD -> addDownloadButton()
                        DownloadFloatingAction.BROWSER -> browserButton()
                    }
                }
            }
        }
    }
    }
    if(add && sourcePicker && edit==null) VexAlertDialog(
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
    subtitleTarget?.let { SubtitleSidecarDialog(it) { subtitleTarget = null } }
    archiveTarget?.let { ArchivePreviewDialog(it) { archiveTarget = null } }
    if(add && !sourcePicker) key(selectedSource,initialTitle,initialName,edit?.id, workspaceRequest.takeIf { usingIncoming }) {
        val externalOffer = usingIncoming && edit == null && initialExternalSession
        val protectFirstGet = externalOffer && protectFirstExternalDownloadGet(initialExternalView, selectedSource)
        val chosenHeaders = if (!usingIncoming || edit != null) emptyMap() else
            DownloadSourceSelection.scopedIncomingHeaders(suppliedHeaders, initialUrl, selectedSource)
        DownloadDialog(
            initialUrl = selectedSource.takeIf { usingIncoming && edit == null }.orEmpty(),
            initialHeaders = chosenHeaders,
            initialTitle = initialTitle.takeIf { usingIncoming && edit == null }.orEmpty(),
            initialName = initialName.takeIf { usingIncoming && edit == null }.orEmpty(),
            editing = edit, busy = busy, submissionError = error,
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
                        playerCapture?.takeIf { usingIncoming }?.let {JSONObject(it)}?.takeIf {it.optString("url")==url},
                        hlsHint=usingIncoming && hlsHint && url==initialUrl,
                        detectedSize=detected?.bytes,detectedExact=detected?.exact==true,
                        externalInitialGet=protectFirstGet && url.trim() == selectedSource.trim(),
                        externalSessionIsolated=externalOffer,
                        externalHeaderReview=externalOffer && selectedSource == initialUrl &&
                            url.trim() == selectedSource.trim())
                    else store.updateSource(editing.id,url,combined,expected,algorithm,dest,selectedTask=editing)
                    DownloadSnapshots.refresh(context)
                }
                add=false; edit=null
                if(Build.VERSION.SDK_INT>=33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                DownloadScheduling.schedule(context)
            } catch(e: IllegalArgumentException) { error=e.message ?: "Confira os dados do download" }
            catch(_: Exception) { error="Não foi possível adicionar o download. Confira o link, a pasta e o nome do arquivo." }
            finally { busy=false }
        }
    },hlsHint=usingIncoming && edit == null && hlsHint && initialUrl.isNotBlank() && selectedSource==initialUrl,
        initialEstimatedSize=initialEstimatedSize?.takeIf { usingIncoming && edit == null && selectedSource==initialUrl },
        externalOffer=externalOffer, protectFirstExternalGet=protectFirstGet) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OptionalDownloadRefresh(
    enabled: Boolean,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    if (enabled) PullToRefreshBox(isRefreshing = isRefreshing, onRefresh = onRefresh, modifier = modifier, content = content)
    else Box(modifier = modifier, content = content)
}

private const val COMPLETED_FILE_UNAVAILABLE =
    "Arquivo indisponível ou sem permissão. Confira se ainda está na pasta escolhida."

private suspend fun launchCompletedFile(context: Context, item: DownloadItem, share: Boolean) {
    val uri = withContext(Dispatchers.IO) { completedFileUri(context, item) }
        ?: throw IllegalStateException("Arquivo indisponível")
    val mime = item.mime.substringBefore(';').ifBlank { "application/octet-stream" }
    val target = Intent(if (share) Intent.ACTION_SEND else Intent.ACTION_VIEW).apply {
        if (share) { type = mime; putExtra(Intent.EXTRA_STREAM, uri) }
        else setDataAndType(uri, mime)
        clipData = ClipData.newRawUri(item.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    if (!share) DownloadAdvancedPreferences(context).defaultOpener?.let { chosen ->
        val preferred = Intent(target).setComponent(chosen)
        val matches = context.packageManager.queryIntentActivities(target, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            .any { it.activityInfo.packageName == chosen.packageName && it.activityInfo.name == chosen.className && it.activityInfo.exported }
        if (matches && runCatching { context.startActivity(preferred) }.isSuccess) return
    }
    context.startActivity(Intent.createChooser(target, if (share) "Compartilhar arquivo" else "Abrir arquivo"))
}

private enum class CompletedFilesSort(val label: String) {
    RECENT("Adicionados recentemente"), NAME("Nome"), SIZE("Maior tamanho"),
}

private val FileLibraryCategory.icon: ImageVector
    get() = when (this) {
        FileLibraryCategory.VIDEOS -> Icons.Outlined.MovieCreation
        FileLibraryCategory.MUSIC -> Icons.Outlined.MusicNote
        FileLibraryCategory.IMAGES -> Icons.Outlined.Collections
        FileLibraryCategory.DOCUMENTS -> Icons.Outlined.Description
        FileLibraryCategory.APKS -> Icons.Outlined.ViewInAr
        FileLibraryCategory.OTHER -> Icons.Outlined.FolderZip
    }

@Composable
private fun FileLibraryCategoryGrid(
    counts: Map<FileLibraryCategory, Int>,
    onSelect: (FileLibraryCategory) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FileLibraryCategory.entries.chunked(2).forEach { categories ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                categories.forEach { category ->
                    val count = counts[category] ?: 0
                    Surface(
                        onClick = { onSelect(category) },
                        modifier = Modifier.weight(1f).heightIn(min = 104.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = if (dark) Color(0xFF1A1A20) else colors.surfaceContainerLow,
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(category.icon, contentDescription = null, modifier = Modifier.size(28.dp),
                                tint = colors.primary)
                            Text(category.label, style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (dark) Color.White else colors.onSurface,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (count == 1) "1 arquivo" else "$count arquivos",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (dark) Color(0xFF999999) else colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FileLibraryStorageCard(storage: FileLibraryStorageSummary) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color.Transparent,
        contentColor = if (dark) Color.White else colors.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(
            Brush.linearGradient(
                if (dark) listOf(Color(0xFF2B3550), Color(0xFF1C2233))
                else listOf(colors.primaryContainer, colors.secondaryContainer)
            )
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Armazenamento interno", style = MaterialTheme.typography.bodySmall,
                color = if (dark) Color(0xFFAAAABB) else colors.onSecondaryContainer)
            val used = Formatter.formatFileSize(context, storage.usedBytes)
            val total = Formatter.formatFileSize(context, storage.totalBytes)
            Text("$used / $total", style = MaterialTheme.typography.titleLarge,
                fontSize = 22.sp, fontWeight = FontWeight.Bold,
                color = if (dark) Color.White else colors.onSecondaryContainer)
            Box(
                Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(99.dp))
                    .background(if (dark) Color(0xFF333333) else colors.outlineVariant)
            ) {
                Box(
                    Modifier.fillMaxWidth(storage.usedFraction.coerceIn(0f, 1f)).fillMaxHeight()
                        .clip(RoundedCornerShape(99.dp))
                        .background(if (dark) Color(0xFF8AB4FF) else colors.primary)
                )
            }
        }
    }
}

@Composable
private fun FileLibraryManagerCard(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = if (dark) Color(0xFF1A1A20) else colors.surfaceContainerLow,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Filled.FolderOpen, contentDescription = null,
                modifier = Modifier.size(24.dp), tint = colors.primary)
            Text("Gerenciador de arquivos", modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                color = if (dark) Color.White else colors.onSurface,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null,
                tint = if (dark) Color(0xFF888888) else colors.onSurfaceVariant)
        }
    }
}

private data class CompletedFileEntry(
    val item: DownloadItem,
    val name: String,
    val category: DownloadCategory,
    val bytes: Long?,
    val location: String?,
)

private fun completedFileEntry(item: DownloadItem): CompletedFileEntry {
    val name = item.name
    val output = Uri.parse(item.output)
    val location = when {
        output.scheme == "file" -> "Pasta de downloads do app"
        output.scheme == "content" && output.authority == MediaStore.AUTHORITY -> "Downloads / ReiVex"
        output.scheme == "content" && item.json.optString("destination").isNotBlank() -> "Pasta escolhida"
        else -> null
    }
    return CompletedFileEntry(
        item = item,
        name = name,
        category = DownloadCategory.from(item.mime, name),
        bytes = item.bytes.takeIf { it > 0 } ?: item.total.takeIf { it > 0 },
        location = location,
    )
}

@Composable
internal fun DownloadsSummaryStrip(
    summary: DownloadSummary,
    speedInBits: Boolean,
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp,
) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = horizontalPadding, vertical = 8.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                summary.active.toString() to "Ativos",
                summary.queued.toString() to "Aguardando",
                (summary.bytesPerSecond.takeIf { it > 0 }?.let {
                    if (speedInBits) formatBitsPerSecond(it) else "${Formatter.formatFileSize(context, it)}/s"
                } ?: "—") to "Velocidade",
            ).forEach { (value, caption) ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(value, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Text(caption, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun DownloadListMenuHeading(label: String) {
    Text(
        label,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun DownloadsWorkspaceSelector(inQueue: Boolean, enabled: Boolean, queueCount: Int?, onSelect: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        listOf(false to "Transferências", true to (queueCount?.let { "Fila ($it)" } ?: "Fila")).forEach { (queue, label) ->
            val selected = inQueue == queue
            Surface(
                modifier = Modifier.weight(1f),
                shape = MaterialTheme.shapes.extraLarge,
                color = if (selected) colors.secondaryContainer else colors.surfaceContainerLow,
                contentColor = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
            ) {
                Box(
                    Modifier.selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = { onSelect(queue) })
                        .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CompletedFilesScreen(onBack: (() -> Unit)? = null, isActive: Boolean = true) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val store = remember(context) { DownloadStore(context) }
    val scope = rememberCoroutineScope()
    val snapshots by DownloadSnapshots.items.collectAsStateWithLifecycle()
    var nameQuery by rememberSaveable { mutableStateOf("") }
    var categoryName by rememberSaveable { mutableStateOf("") }
    var searchAll by rememberSaveable { mutableStateOf(false) }
    var fileManagerOpen by rememberSaveable { mutableStateOf(false) }
    var storageReviewOpen by rememberSaveable { mutableStateOf(false) }
    var storageReviewStartsWithHealth by rememberSaveable { mutableStateOf(false) }
    var filesMenuOpen by remember { mutableStateOf(false) }
    var internalStorage by remember { mutableStateOf<FileLibraryStorageSummary?>(null) }
    var extension by rememberSaveable { mutableStateOf("") }
    var extensionMenu by remember { mutableStateOf(false) }
    var viewerCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var viewerFileId by rememberSaveable { mutableStateOf<String?>(null) }
    var partialContentUri by rememberSaveable { mutableStateOf<String?>(null) }
    var partialTitle by rememberSaveable { mutableStateOf<String?>(null) }
    val torrentQueue = remember(context) { TorrentQueue.get(context) }
    val torrentJobs by torrentQueue.jobs.collectAsStateWithLifecycle()
    var sort by rememberSaveable(stateSaver = com.reivex.browser.ui.components.enumNameSaver(CompletedFilesSort.RECENT)) { mutableStateOf(CompletedFilesSort.RECENT) }
    var customVideoSort by rememberSaveable(stateSaver = com.reivex.browser.ui.components.nullableEnumNameSaver<CompletedFilesSort>()) { mutableStateOf<CompletedFilesSort?>(null) }
    val videoPreferences = remember(context) { VideoLibraryPreferences(context) }
    var confirmRemovalId by rememberSaveable { mutableStateOf<String?>(null) }
    var recordUndo by remember { mutableStateOf<CompletedDownloadRecordUndo?>(null) }
    var subtitleTarget by remember { mutableStateOf<DownloadItem?>(null) }
    var archiveTarget by remember { mutableStateOf<DownloadItem?>(null) }
    var sortMenu by remember { mutableStateOf(false) }
    var initialized by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var loadFailed by remember { mutableStateOf(false) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner, isActive) {
        if (!isActive) return@DisposableEffect onDispose {}
        var historyLoad: Job? = null
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    historyLoad?.cancel()
                    historyLoad = scope.launch {
                        loadCompletedHistoryOnResume(
                            readScope = {
                                withContext(Dispatchers.IO) {
                                    BrowserProfileRepository(context.applicationContext).selectedId()
                                }
                            },
                            readCurrentUndo = { recordUndo },
                            readLatestUndo = { profileId ->
                                withContext(Dispatchers.IO) { store.latestCompletedRecordUndo(profileId) }
                            },
                            showUndo = { recordUndo = it },
                            reportFailure = {
                                message = it
                                isError = true
                            },
                        )
                    }
                }
                Lifecycle.Event.ON_PAUSE -> historyLoad?.cancel()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            historyLoad?.cancel()
        }
    }
    val category = FileLibraryCategory.entries.firstOrNull { it.name == categoryName }
    val currentSort = if (category == FileLibraryCategory.VIDEOS) {
        customVideoSort ?: when (videoPreferences.defaultSortOrder) {
            VideoLibrarySortOrder.NAME -> CompletedFilesSort.NAME
            VideoLibrarySortOrder.RECENT -> CompletedFilesSort.RECENT
            VideoLibrarySortOrder.LARGEST -> CompletedFilesSort.SIZE
        }
    } else sort
    fun goBack() {
        if (storageReviewOpen) {
            storageReviewOpen = false
        } else if (fileManagerOpen) {
            fileManagerOpen = false
            refresh++
        } else if (viewerCategory != null) {
            viewerFileId = null
            viewerCategory = null
            partialContentUri = null
            partialTitle = null
            refresh++
        } else if (category == null && !searchAll) onBack?.invoke()
        else {
            categoryName = ""
            nameQuery = ""
            searchAll = false
            extension = ""
        }
    }
    BackHandler(enabled = isActive && (category != null || searchAll || viewerCategory != null || fileManagerOpen || storageReviewOpen)) { goBack() }

    LaunchedEffect(store, refresh, isActive) {
        if (!isActive) return@LaunchedEffect
        loadFailed = false
        try {
            withContext(Dispatchers.IO) {
                store.ready()
                DownloadSnapshots.items.value = store.all()
            }
            initialized = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadFailed = true
        }
    }
    LaunchedEffect(recordUndo?.token) {
        val undo = recordUndo ?: return@LaunchedEffect
        delay((undo.expiresAtMillis - System.currentTimeMillis()).coerceAtLeast(0L))
        if (recordUndo?.token == undo.token) recordUndo = null
    }

    val entries = remember(snapshots) {
        uniqueLibraryOutputs(snapshots, { it.state == "COMPLETE" }, { it.output }).map(::completedFileEntry)
    }
    val showGrid = category == null && !searchAll
    LaunchedEffect(showGrid, isActive, refresh) {
        if (showGrid && isActive) internalStorage = withContext(Dispatchers.IO) {
            // StatFs reads the filesystem counters; it never scans user folders.
            runCatching {
                val stats = StatFs(Environment.getDataDirectory().absolutePath)
                fileLibraryStorageSummary(stats.totalBytes, stats.availableBytes)
            }.getOrNull()
        }
    }
    val categoryCounts = remember(entries, showGrid) {
        if (!showGrid) emptyMap()
        else entries.groupingBy { FileLibraryCategory.classify(it.item.mime, it.name) }.eachCount()
    }
    val categoryEntries = remember(entries, category) {
        if (category == null) entries
        else entries.filter { FileLibraryCategory.classify(it.item.mime, it.name) == category }
    }
    // Active videos are listed alongside saved files without exposing a live transfer URI
    // to Android sharing or external apps. Opening a partial uses the player-only route.
    val activeVideos = remember(context, snapshots, category) {
        if (category != FileLibraryCategory.VIDEOS) emptyList()
        else buildVideoDownloadIndex(
            snapshots,
            completedUri = { null },
            partialUri = { item ->
                item.json.optString("virtualUri").takeIf(String::isNotBlank)?.let(Uri::parse)?.takeIf { uri ->
                    uri.scheme == "content" && uri.authority == "${context.packageName}.downloads" &&
                        uri.pathSegments.size == 2 && uri.pathSegments.firstOrNull() == item.id &&
                        LocalVideoCatalog.isLocalReadableUri(uri)
                }
            },
        )
    }
    val torrentVideos by produceState<List<ProgressiveTorrentRegistry.CatalogFile>>(
        initialValue = emptyList(), category, torrentJobs, isActive,
    ) {
        value = if (category != FileLibraryCategory.VIDEOS || !isActive) emptyList()
        else withContext(Dispatchers.IO) { ProgressiveTorrentRegistry.catalog(context, torrentJobs) }
    }
    val indexedTorrentVideos = remember(torrentVideos) {
        torrentVideos.mapNotNull { entry ->
            val name = entry.name.substringAfterLast('/').ifBlank { "Vídeo" }
            val id = "torrent:${entry.handle.key.downloadId}:${entry.index}"
            val video = LocalVideoCatalog.parse(name, null, entry.handle.uri, entry.length)
                ?.copy(stableId = id) ?: return@mapNotNull null
            VideoDownloadIndexRow(id, video, entry.state, downloadVideoProgress(entry.committedBytes, entry.length), 0L)
        }
    }
    val extraVideos = remember(activeVideos, indexedTorrentVideos) { activeVideos + indexedTorrentVideos }
    val extensions = remember(categoryEntries, extraVideos) {
        (categoryEntries.asSequence().map { normalizedLibraryExtension(it.name) } +
            extraVideos.asSequence().map { normalizedLibraryExtension(it.video.displayName) })
            .filter(String::isNotEmpty).distinct().sorted().toList()
    }
    val visibleActiveVideos = remember(extraVideos, nameQuery, extension, currentSort) {
        val rows = extraVideos.filter { row ->
            (extension.isBlank() || normalizedLibraryExtension(row.video.displayName) == extension) &&
                row.video.displayName.contains(nameQuery.trim(), ignoreCase = true)
        }
        when (currentSort) {
            CompletedFilesSort.NAME -> rows.sortedBy { it.video.displayName.lowercase(Locale.ROOT) }
            CompletedFilesSort.SIZE -> rows.sortedByDescending { it.video.sizeBytes ?: -1L }
            CompletedFilesSort.RECENT -> rows.sortedByDescending { it.createdAt }
        }
    }
    val activeViewer = FileLibraryCategory.entries.firstOrNull { it.name == viewerCategory }
    val viewerEntries = remember(context, activeViewer, entries) {
        if (activeViewer == null) emptyList() else entries.mapNotNull { file ->
            if (FileLibraryCategory.classify(file.item.mime, file.name) != activeViewer) null
            else completedLibraryUri(context, file.item)?.let { file.item.id to it }
        }
    }
    val subtitles = remember(activeViewer, entries) {
        if (activeViewer != FileLibraryCategory.VIDEOS) emptyMap()
        else completedLibrarySubtitles(context,
            entries.filter { FileLibraryCategory.classify(it.item.mime, it.name) == FileLibraryCategory.VIDEOS }.map { it.item },
            entries.map { it.item })
    }
    val viewerFile = remember(viewerEntries, viewerFileId) { viewerEntries.firstOrNull { it.first == viewerFileId }?.second }
    val viewerFiles = remember(viewerEntries) { viewerEntries.map { it.second } }
    val visible = remember(categoryEntries, extension, nameQuery, currentSort) {
        val query = nameQuery.trim()
        val filtered = categoryEntries.filter { file ->
            (extension.isEmpty() || extension == normalizedLibraryExtension(file.name)) &&
                file.name.contains(query, ignoreCase = true)
        }
        when (currentSort) {
            CompletedFilesSort.RECENT -> filtered // DownloadStore returns newest inserted record first.
            CompletedFilesSort.NAME -> filtered.sortedBy { it.name.lowercase(Locale.getDefault()) }
            CompletedFilesSort.SIZE -> filtered.sortedByDescending { it.bytes ?: -1L }
        }
    }

    val watchOptions = videoPreferences.continueWatching()
    val videoResumeRows = remember(categoryEntries) {
        categoryEntries.map { it.item.id to it.item.output }
    }
    val videoResumePositions by produceState<Map<String, Long>>(
        initialValue = emptyMap(), category, watchOptions, refresh, videoResumeRows, viewerCategory,
    ) {
        value = if (category != FileLibraryCategory.VIDEOS || !watchOptions.enabled) emptyMap()
        else withContext(Dispatchers.IO) {
            val videos = categoryEntries.mapNotNull { file ->
                val uri = completedLibraryUri(context, file.item) ?: return@mapNotNull null
                LocalVideoCatalog.parse(file.name, file.item.mime, uri, file.bytes)
                    ?.copy(stableId = file.item.id)
            }
            val player = VideoPlayerPreferences(context)
            VideoPlaybackHistory(context).recent(videos, watchOptions.limit).mapNotNull { video ->
                player.position(video.uri).takeIf { it > 0 }?.let { video.stableId to it }
            }.toMap()
        }
    }

    fun perform(file: CompletedFileEntry, failure: String, operation: suspend () -> Unit) {
        if (busyId != null) return
        busyId = file.item.id
        message = null
        isError = false
        scope.launch {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                isError = true
                message = failure
            } finally {
                busyId = null
            }
        }
    }

    fun openPartial(row: VideoDownloadIndexRow) {
        if (busyId != null) return
        scope.launch {
            busyId = row.downloadId
            message = null
            isError = false
            try {
                val result = withContext(Dispatchers.IO) {
                    val torrent = torrentVideos.firstOrNull { it.handle.uri == row.video.uri }
                    if (torrent != null) ProgressiveTorrentRegistry.assess(context, torrent.handle)
                    else store.get(row.downloadId)?.takeIf(::isProgressiveMediaCandidate)?.let {
                        ProgressiveMediaContract.assess(context, it)
                    }
                }
                val assessment = result?.assessment
                val ready = row.isComplete || result?.transferState in setOf("COMPLETE", "READY", "SAVED")
                val supported = assessment is ProgressiveMediaAssessment.Ready || assessment is ProgressiveMediaAssessment.WaitingForIndex
                if (!ready && (!supported || !row.canOpen(true))) {
                    message = localProgressiveUnavailableMessage((assessment as? ProgressiveMediaAssessment.Unsupported)?.reason)
                    return@launch
                }
                partialContentUri = row.video.uri.toString()
                partialTitle = row.video.displayName
                viewerFileId = null
                viewerCategory = FileLibraryCategory.VIDEOS.name
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                isError = true
                message = "Não foi possível abrir este vídeo. Confira o download e tente novamente."
            } finally {
                busyId = null
            }
        }
    }

    if (storageReviewOpen && isActive) {
        StorageDownloadReviewScreen(entries.map { it.item }, onBack = ::goBack, startWithHealth = storageReviewStartsWithHealth)
        return
    }

    if (fileManagerOpen && isActive) {
        FilesManagerRoute(store, onBack = ::goBack)
        return
    }

    if (activeViewer != null && isActive && initialized) {
        if (viewerFileId != null && viewerFile == null) {
            Column(Modifier.fillMaxSize()) {
                VexScreenHeader(activeViewer.label, onBack = ::goBack)
                VexEmptyState(title = "Arquivo indisponível", message = COMPLETED_FILE_UNAVAILABLE)
            }
        } else {
            val live = partialContentUri?.let { raw ->
                LocalVideoCatalog.parse(partialTitle.orEmpty(), null, Uri.parse(raw), null)
            }
            LocalFileLibraryViewer(activeViewer, viewerFile, viewerFiles, ::goBack, subtitles, selectedPartial = live)
        }
        return
    }

    Column(
        Modifier.fillMaxSize().background(
            if (showGrid && MaterialTheme.colorScheme.background.luminance() < 0.5f) Color(0xFF0F0F12)
            else MaterialTheme.colorScheme.background
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (showGrid) {
            VexScreenHeader("Arquivos", onBack = onBack?.let { { goBack() } }) {
                IconButton(onClick = { searchAll = true }) {
                    Icon(Icons.Filled.Search, contentDescription = "Buscar em Arquivos")
                }
                Box {
                    IconButton(onClick = { filesMenuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "Mais opções de arquivos")
                    }
                    DropdownMenu(expanded = filesMenuOpen, onDismissRequest = { filesMenuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("Downloads grandes e antigos") },
                            leadingIcon = { Icon(Icons.Filled.Storage, contentDescription = null) },
                            onClick = { filesMenuOpen = false; storageReviewStartsWithHealth = false; storageReviewOpen = true },
                        )
                    }
                }
            }
        } else {
            VexScreenHeader(
                title = category?.label ?: "Arquivos",
                onBack = ::goBack,
                actions = {
                    if (category != null && category != FileLibraryCategory.VIDEOS &&
                        category in libraryToolCategories && categoryEntries.isNotEmpty()) {
                        IconButton(onClick = { viewerFileId = null; viewerCategory = category.name }) {
                            Icon(category.icon, contentDescription = "Biblioteca de ${category.label.lowercase(Locale.ROOT)}")
                        }
                    }
                },
            )
        }
        LazyColumn(
            Modifier.weight(1f).widthIn(max = 520.dp).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(if (showGrid) 12.dp else 8.dp),
        ) {
            item(key = "tools") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (!showGrid) OutlinedTextField(
                        value = nameQuery, onValueChange = { nameQuery = it.take(200) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Buscar arquivo") }, singleLine = true,
                        leadingIcon = { Icon(Icons.Filled.Search, null) },
                        trailingIcon = if (nameQuery.isNotBlank()) ({
                            IconButton(onClick = { nameQuery = "" }) { Icon(Icons.Filled.Close, "Limpar busca") }
                        }) else null,
                    )
                    if (!showGrid) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (extensions.isNotEmpty() || extension.isNotEmpty()) Box {
                            TextButton(onClick = { extensionMenu = true }) {
                                Icon(Icons.Filled.FilterList, contentDescription = null)
                                Text(if (extension.isBlank()) "Formato" else extension.uppercase(Locale.ROOT))
                            }
                            DropdownMenu(expanded = extensionMenu, onDismissRequest = { extensionMenu = false }) {
                                DropdownMenuItem(text = { Text("Todos os formatos") }, leadingIcon = { Icon(Icons.Rounded.FilePresent, contentDescription = null) }, onClick = { extension = ""; extensionMenu = false })
                                extensions.forEach { option ->
                                    DropdownMenuItem(text = { Text(option.uppercase(Locale.ROOT)) },
                                        leadingIcon = { if (option == extension) Icon(Icons.Filled.Check, "Selecionado") },
                                        onClick = { extension = option; extensionMenu = false })
                                }
                            }
                        }
                        Box {
                            TextButton(onClick = { sortMenu = true }) {
                                Icon(Icons.Filled.SwapVert, contentDescription = null)
                                Text("Ordenar")
                            }
                            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                CompletedFilesSort.entries.forEach { order ->
                                    DropdownMenuItem(
                                        text = { Text(order.label) },
                                        leadingIcon = { if (currentSort == order) Icon(Icons.Filled.Check, "Selecionado") },
                                        onClick = {
                                            if (category == FileLibraryCategory.VIDEOS) customVideoSort = order else sort = order
                                            sortMenu = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                    if (!initialized && !loadFailed) LinearProgressIndicator(Modifier.fillMaxWidth())
                    CompletedFileHealthSummary(entries.map { it.item }, isActive && initialized) {
                        storageReviewStartsWithHealth = true
                        storageReviewOpen = true
                    }
                    message?.let { text ->
                        Text(text, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    recordUndo?.let { undo ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("O arquivo foi mantido.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                TextButton(
                                    enabled = busyId == null && undo.expiresAtMillis > System.currentTimeMillis(),
                                    onClick = {
                                        if (busyId != null) return@TextButton
                                        busyId = undo.id
                                        scope.launch {
                                            try {
                                                withContext(Dispatchers.IO) {
                                                    val currentScope = BrowserProfileRepository(context.applicationContext).selectedId()
                                                    store.undoCompletedRecord(undo, currentScope)
                                                    DownloadSnapshots.items.value = store.all()
                                                }
                                                recordUndo = null
                                                refresh++
                                                message = "Registro restaurado. O arquivo permaneceu na pasta original."
                                                isError = false
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (_: Exception) {
                                                recordUndo = null
                                                message = "Não foi possível desfazer. O prazo expirou, o perfil mudou ou o registro já foi alterado."
                                                isError = true
                                            } finally {
                                                busyId = null
                                            }
                                        }
                                    },
                                ) { Text("Desfazer") }
                        }
                    }
                }
            }
            if (loadFailed) item(key = "error") {
                VexEmptyState(
                    title = "Arquivos indisponíveis",
                    message = "Não foi possível acessar o histórico local.",
                    modifier = Modifier.padding(top = 16.dp),
                    action = { TextButton(onClick = { refresh++ }) { Text("Tentar novamente") } },
                )
            } else if (initialized && showGrid) {
                internalStorage?.let { storage ->
                    item(key = "internal-storage") { FileLibraryStorageCard(storage) }
                }
                item(key = "categories") {
                    FileLibraryCategoryGrid(categoryCounts) { categoryName = it.name; nameQuery = "" }
                }
            } else if (initialized && visible.isEmpty() && visibleActiveVideos.isEmpty()) item(key = "empty") {
                val filtered = nameQuery.isNotBlank() || extension.isNotBlank()
                VexEmptyState(
                    title = if (filtered) "Nenhum resultado" else "Nenhum arquivo concluído",
                    message = if (filtered) "Tente outro nome ou formato."
                        else "Os downloads desse tipo aparecem aqui após serem salvos.",
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            if (showGrid) item(key = "file-manager") {
                FileLibraryManagerCard { fileManagerOpen = true }
            }
            if (initialized && !showGrid) items(visibleActiveVideos, key = { "file:${it.downloadId}" }) { row ->
                val progress = row.progress
                val progressing = row.state in setOf("DOWNLOADING", "VERIFYING", "SAVING")
                DownloadFileCard(
                    name = row.video.displayName,
                    category = DownloadCategory.VIDEO,
                    onOpenFile = if (row.canOpen(true) && busyId == null) ({ openPartial(row) }) else null,
                    primaryAction = if (row.canOpen(true)) ({
                        DownloadCardPrimaryAction(onClick = { openPartial(row) }, enabled = busyId == null) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = "Reproduzir vídeo")
                        }
                    }) else null,
                    progress = when {
                        progress != null -> DownloadCardProgress.Fraction(progress)
                        progressing -> DownloadCardProgress.Indeterminate
                        else -> DownloadCardProgress.Hidden
                    },
                ) {
                    val label = if (row.isComplete) "Concluído" else DownloadState.labels[row.state] ?: "Download em andamento"
                    Text(if (progress == null) label else "$label · ${(progress * 100f).toInt()}%",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (initialized && !showGrid) items(visible, key = { "file:${it.item.id}" }) { file ->
                var menu by remember { mutableStateOf(false) }
                val open = {
                    perform(file, COMPLETED_FILE_UNAVAILABLE) {
                        val group = FileLibraryCategory.classify(file.item.mime, file.name)
                        withContext(Dispatchers.IO) { checkNotNull(completedFileUri(context, file.item)) }
                        viewerFileId = file.item.id
                        viewerCategory = group.name
                    }
                }
                val video = remember(file.item.id, file.item.output, file.name, file.bytes) {
                    if (file.category != DownloadCategory.VIDEO) null
                    else completedLibraryUri(context, file.item)?.let { uri ->
                        LocalVideoCatalog.parse(file.name, file.item.mime, uri, file.bytes)
                    }
                }
                DownloadFileCard(
                    name = file.name,
                    category = file.category,
                    onOpenFile = open.takeIf { file.category == DownloadCategory.VIDEO && busyId == null },
                    preview = if (video != null) {{
                        LocalVideoPreview(video, Modifier.size(width = 66.dp, height = 42.dp))
                    }} else null,
                    primaryAction = {
                        DownloadCardPrimaryAction(
                            onClick = open,
                            enabled = busyId == null,
                        ) {
                            Icon(painterResource(R.drawable.ic_reivex_download_complete_circle),
                                contentDescription = "Abrir arquivo", modifier = Modifier.size(24.dp))
                        }
                    },
                    menu = {
                        Box {
                            IconButton(onClick = { menu = true }, enabled = busyId == null) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "Opções de ${file.name}")
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("Abrir em outro app") }, leadingIcon = { Icon(Icons.Rounded.OpenInNew, contentDescription = null) }, onClick = {
                                    menu = false
                                    perform(file, COMPLETED_FILE_UNAVAILABLE) { launchCompletedFile(context, file.item, false) }
                                })
                                DropdownMenuItem(text = { Text("Compartilhar arquivo") },
                                    leadingIcon = { Icon(Icons.Filled.Share, null) },
                                    onClick = {
                                        menu = false
                                        perform(file, COMPLETED_FILE_UNAVAILABLE) { launchCompletedFile(context, file.item, true) }
                                    })
                                if (canPreviewArchive(file.item)) DropdownMenuItem(
                                    text = { Text("Ver conteúdo do arquivo") }, leadingIcon = { Icon(Icons.Rounded.Inventory2, contentDescription = null) },
                                    onClick = { menu = false; archiveTarget = file.item },
                                )
                                if (file.category == DownloadCategory.VIDEO) DropdownMenuItem(
                                    text = { Text("Adicionar legenda por link") }, leadingIcon = { Icon(Icons.Rounded.Subtitles, contentDescription = null) },
                                    onClick = { menu = false; subtitleTarget = file.item },
                                )
                                DropdownMenuItem(text = { Text("Remover do histórico") }, leadingIcon = { Icon(Icons.Rounded.HistoryToggleOff, contentDescription = null) }, onClick = {
                                    menu = false
                                    confirmRemovalId = file.item.id
                                })
                            }
                        }
                    },
                ) {
                    Text("Concluído", style = MaterialTheme.typography.labelLarge)
                    videoResumePositions[file.item.id]?.let {
                        Text("Continuar em ${formatPlayerTime(it)}", style = MaterialTheme.typography.bodySmall)
                    }
                    val size = file.bytes?.let { Formatter.formatFileSize(context, it) } ?: "Tamanho não registrado"
                    Text(listOfNotNull(file.category.label, size, file.location).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    subtitleTarget?.let { SubtitleSidecarDialog(it) { subtitleTarget = null } }
    archiveTarget?.let { ArchivePreviewDialog(it) { archiveTarget = null } }
    entries.firstOrNull { it.item.id == confirmRemovalId }?.let { file ->
        VexAlertDialog(
            onDismissRequest = { confirmRemovalId = null },
            title = { Text("Remover do histórico?") },
            text = { Text("O arquivo continuará na pasta onde foi salvo. Você poderá restaurar o registro por 30 segundos, desde que permaneça no mesmo perfil e não surja outro registro para o mesmo arquivo.") },
            confirmButton = { TextButton(onClick = {
                confirmRemovalId = null
                var undo: CompletedDownloadRecordUndo? = null
                perform(file, "Não foi possível remover o registro do arquivo.") {
                    withContext(Dispatchers.IO) {
                        val current = checkNotNull(store.get(file.item.id)) { "O registro já foi removido." }
                        check(current.state == "COMPLETE")
                        undo = store.hideCompletedRecord(
                            current, BrowserProfileRepository(context.applicationContext).selectedId(),
                        )
                        DownloadSnapshots.items.value = store.all()
                    }
                    recordUndo = checkNotNull(undo)
                    message = null
                    isError = false
                }
            }) { Text("Remover registro") } },
            dismissButton = { TextButton(onClick = { confirmRemovalId = null }) { Text("Cancelar") } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadDialog(initialUrl: String,initialHeaders: Map<String,String>,initialTitle: String,initialName: String,editing: DownloadItem?,busy: Boolean,submissionError: String,onDismiss: ()->Unit,
    onSubmit: (String,String,String,String,String,Map<String,String>,Boolean,DownloadSizeProbe.Result?)->Unit,
    hlsHint: Boolean = false,initialKnownSize:Long? = null,
    initialEstimatedSize:Long? = null, fromBrowser: Boolean = false,
    replaceWithInitialSource: Boolean = false,
    onChooseExisting: (() -> Unit)? = null,
    sessionWorkspaceId: String? = null,
    externalOffer: Boolean = false,
    protectFirstExternalGet: Boolean = externalOffer,
) {
    val context=LocalContext.current
    var activeSessionWorkspaceId by remember(editing?.id,sessionWorkspaceId) { mutableStateOf(sessionWorkspaceId) }
    var browserProfileBound by remember(editing?.id,sessionWorkspaceId) {
        mutableStateOf(sessionWorkspaceId != null)
    }
    var savedExternalSession by remember(editing?.id) { mutableStateOf(false) }
    val externalSessionIsolated = !browserProfileBound && (externalOffer || savedExternalSession)
    var url by remember { mutableStateOf(initialUrl) }
    val initialReferer=initialHeaders.entries.firstOrNull { it.key.equals("referer",true) }?.value.orEmpty()
    var name by remember { mutableStateOf(editing?.name ?: if (externalOffer)
        externalDownloadSuggestedName(initialTitle, initialUrl, initialName, initialReferer)
    else DownloadIdentity.suggestedName(initialTitle, initialUrl, initialName, initialReferer)) }
    // Names passed by the ReiVex browser are deliberate; a CDN header must not replace them.
    // A fallback CDN name is not a deliberate user choice. Allow a meaningful
    // Content-Disposition to correct it when the server responds.
    var nameTouched by remember {
        mutableStateOf(editing!=null || (initialName.isNotBlank() && !DownloadIdentity.isGenericMediaName(initialName)))
    }
    var directNameReview by remember { mutableStateOf<DirectDownloadReviewName?>(null) }
    var directReviewInputRevision by remember { mutableIntStateOf(0) }
    fun restoreDirectReviewName() {
        directNameReview?.let { name = it.restore(name, nameTouched) }
        directNameReview = null
    }
    var renameRuleOriginal by remember(editing?.id) { mutableStateOf<String?>(null) }
    var reviewedName by remember(editing?.id) { mutableStateOf(false) }
    var namingRules by remember(editing?.id) { mutableStateOf(emptyList<DownloadNamingRules.Rule>()) }
    var namingRulesUnavailable by remember(editing?.id) { mutableStateOf(false) }
    LaunchedEffect(editing?.id, replaceWithInitialSource) {
        if (editing != null || replaceWithInitialSource) return@LaunchedEffect
        try {
            namingRules = DownloadNamingRulePreferences.read(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            namingRulesUnavailable = true
        }
    }
    val namingRuleUrl = url.trim()
    val nameProposal = remember(namingRules, namingRuleUrl, name, reviewedName, editing?.id,
        replaceWithInitialSource, hlsHint) {
        DownloadNamingRules.suggest(
            namingRules, namingRuleUrl, name.trim(),
            newFileReview = editing == null && !replaceWithInitialSource && !hlsHint,
            userChoseName = reviewedName,
        )
    }
    var destination by remember { mutableStateOf(editing?.json?.optString("destination").orEmpty()) }
    var destinationManual by remember(editing?.id) { mutableStateOf(false) }
    var folderRules by remember(editing?.id) { mutableStateOf<DownloadFolderRules.Snapshot?>(null) }
    val dialogCategoryStore = remember(context) { DownloadCustomCategoryStore(context) }
    val dialogSiteRules = remember(context) { BrowserSiteDownloadRulesStore(context) }
    var dialogCategories by remember(editing?.id) { mutableStateOf<DownloadCustomCategorySnapshot?>(null) }
    val pickerScope = rememberCoroutineScope()
    var destinationChecking by remember { mutableStateOf(editing == null) }
    var destinationError by remember { mutableStateOf("") }
    var destinationLookupRetry by remember { mutableIntStateOf(0) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) pickerScope.launch {
            destinationChecking = true
            try {
                withContext(Dispatchers.IO) { persistDownloadTree(context, uri) }
                destination = uri.toString()
                destinationManual = true
                destinationError = ""
                destinationLookupRetry++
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
                if (!destinationManual) destination = ReiVexPreferences(context)
                    .getPreference(DOWNLOAD_DEFAULT_DESTINATION, "").orEmpty()
                folderRules = DownloadFolderRules.read(context)
                dialogCategories = try { dialogCategoryStore.snapshot() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                destinationError = "Não foi possível carregar a pasta padrão."
            } finally {
                destinationChecking = false
            }
        }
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
    var sourceLoading by remember { mutableStateOf(editing!=null && !replaceWithInitialSource) }
    var sourceSessionFailed by remember(editing?.id) { mutableStateOf(false) }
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
    fun invalidateReviewMetadata() {
        directReviewInputRevision++
        sizeProbeUrl = ""
        sizeResult = null
        resolvedMediaUrl = null
        restoreDirectReviewName()
    }
    val dialogCategory = DownloadCustomCategoryPolicy.match(dialogCategories?.entries.orEmpty(), name)
        .takeIf { editing == null }
    val dialogSiteOrigin = siteTransferOrigin(url.trim()).takeIf { browserProfileBound }
    var siteFolderResult by remember(dialogSiteOrigin, activeSessionWorkspaceId, editing?.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(dialogSiteOrigin, activeSessionWorkspaceId, editing?.id) {
        val origin = dialogSiteOrigin
        val workspace = activeSessionWorkspaceId
        if (origin != null && workspace != null && editing == null) siteFolderResult = withContext(Dispatchers.IO) {
            runCatching {
                dialogSiteRules.read(workspace, origin)?.destination?.takeIf { selectedDownloadTree(context, it) != null }
            }.getOrNull()
        }
    }
    fun currentSuggestedFolder(verifyCategoryGrant: Boolean = false): String? {
        if (editing != null || destinationManual) return null
        val source = url.trim()
        val ruleSize = sizeResult?.takeIf { it.exact && sizeProbeUrl == source }?.bytes
        val grants = if (verifyCategoryGrant && dialogCategory?.destination != null)
            dialogCategoryStore.writableDestinations(listOf(dialogCategory))
        else dialogCategories?.writableDestinations.orEmpty()
        val siteFolder = siteFolderResult?.takeIf { !verifyCategoryGrant ||
            runCatching { selectedDownloadTree(context, it) != null }.getOrDefault(false) }
        return suggestedCustomCategoryDestination(destinationManual, editing != null,
            folderRules?.suggest(source, name.trim(), ruleSize) ?: siteFolder, dialogCategory, grants)
    }
    val suggestedFolder = currentSuggestedFolder()
    val effectiveDestination = suggestedFolder ?: destination
    var destinationLabel by remember(effectiveDestination, destinationLookupRetry) {
        mutableStateOf<DownloadReviewFolderLabel?>(null)
    }
    LaunchedEffect(effectiveDestination, destinationLookupRetry) {
        if (effectiveDestination.isNotBlank()) {
            val label = withContext(Dispatchers.IO) { downloadTreeName(context, effectiveDestination) }
            destinationLabel = DownloadReviewFolderLabel(effectiveDestination, label)
        }
    }
    val displayedReview = DisplayedDownloadReview(name, effectiveDestination, destinationLabel,
        suggestedByRule = suggestedFolder != null)
    var sizeLoading by remember { mutableStateOf(true) }
    var sizeRetry by remember { mutableIntStateOf(0) }
    var explicitRefreshRevision by remember { mutableStateOf<Int?>(null) }
    val probeInputRevision = directReviewInputRevision
    val externalTarget = protectFirstExternalGet && url.trim() == initialUrl.trim()
    // Discard HLS preview evidence on any source/session edit or new attempt.
    // The evidence itself does not retain headers, URLs or credentials.
    val hlsReviewAttempt = remember(
        probeInputRevision,
        url, initialUrl, originalHeaders, cookie, referer, user, password, hlsHint,
        initialKnownSize, initialEstimatedSize, sizeRetry, fromBrowser, externalOffer, protectFirstExternalGet,
        activeSessionWorkspaceId, browserProfileBound, externalSessionIsolated, sourceLoading, sourceSessionFailed,
        editing?.id, replaceWithInitialSource, initialHeaders, sessionWorkspaceId,
    ) { Any() }
    var hlsReviewEvidence by remember(hlsReviewAttempt) { mutableStateOf<BrowserHlsReviewEvidence?>(null) }
    val hlsReviewIssue = hlsReviewEvidence?.issueFor(hlsReviewAttempt, android.os.SystemClock.elapsedRealtime())
    LaunchedEffect(hlsReviewEvidence) {
        if (hlsReviewEvidence != null) {
            delay(BrowserHlsReviewEvidence.LIFETIME_MS)
            hlsReviewEvidence = null
        }
    }
    var storageBytes by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) {
        storageBytes=withContext(Dispatchers.IO) {
            DownloadSizeProbe.internalAvailableBytes(context)
        }
    }
    // Debounce edits and inspect metadata automatically without enqueuing a transfer.
    // The exact same authenticated redirect policy applies as in downloads.
    LaunchedEffect(hlsReviewAttempt) {
        if (probeInputRevision != directReviewInputRevision) return@LaunchedEffect
        restoreDirectReviewName()
        sizeLoading=true
        try {
            if(sourceLoading || sourceSessionFailed) return@LaunchedEffect
            val providedForAttempt = initialDownloadReviewSize(providedSize, probeInputRevision)
            if(providedForAttempt?.exact == true && initialKnownSize!=null && initialKnownSize>0 && url.trim()==initialUrl.trim() &&
                !hlsHint && editing==null) {
                sizeResult=DownloadSizeProbe.Result(initialKnownSize,true,"webview-content-length")
                sizeProbeUrl=url.trim()
                return@LaunchedEffect
            }
            sizeResult=providedForAttempt?.takeIf {url.trim()==initialUrl.trim()}
            sizeProbeUrl=if(sizeResult!=null)url.trim() else ""
            // The browser already saw this VOD's master bitrate and duration.
            // Keep the estimate explicitly approximate, without another fragment
            // sampling round merely to open the confirmation dialog.
            if(hlsHint && sizeRetry==0 && sizeResult?.bytes?.let {it>0L}==true &&
                initialEstimatedSize!=null && url.trim()==initialUrl.trim())return@LaunchedEffect
            resolvedMediaUrl=null
            val initialHls = hlsHintAppliesToReviewUrl(hlsHint, url, initialUrl)
            val plan = planDownloadReviewMetadata(url, fromBrowser, initialHls, externalTarget,
                explicitRefresh = explicitRefreshRevision == probeInputRevision,
                inputRevision = probeInputRevision) ?: return@LaunchedEffect
            val target = plan.url
            if (!externalTarget) delay(200)
            val workspaceAtProbe = activeSessionWorkspaceId
            val siteRule = try {
                if (browserProfileBound && workspaceAtProbe != null) withContext(Dispatchers.IO) {
                    dialogSiteRules.read(workspaceAtProbe, target)
                } else null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (sizeResult?.bytes == null) sizeResult = DownloadSizeProbe.Result(null, false, "site-rules-unavailable")
                return@LaunchedEffect
            }
            if (siteRule?.proxy != null) {
                if (sizeResult?.bytes == null) sizeResult = DownloadSizeProbe.Result(null, false, "proxy-deferred")
                return@LaunchedEffect
            }
            if (withContext(Dispatchers.IO) {
                    // If the route is selected (or unreadable), optional inspection
                    // must not query the origin on a direct connection.
                    val proxyPrefs = DownloadProxySettingsStore(context)
                    val profile = (activeSessionWorkspaceId ?: com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID)
                        .takeIf { browserProfileBound }
                    runCatching {
                        proxyPrefs.enabled() || (profile != null && (proxyPrefs.enabled(profile) ||
                            BrowserSiteDownloadRulesStore(context).read(profile, target)?.proxy != null))
                    }.getOrDefault(true)
                }) {
                if (sizeResult?.bytes == null) sizeResult = DownloadSizeProbe.Result(null, false, "proxy-deferred")
                return@LaunchedEffect
            }
            val probeHeaders=if(browserProfileBound) {
                downloadHeadersForStorage(originalHeaders,true).toMutableMap()
            } else originalHeaders.filterKeys {
                it.lowercase() !in setOf("cookie","referer") &&
                    (!it.equals("Authorization",true) || (user.isBlank() && target==initialUrl.trim()))
            }.toMutableMap().apply {
                if(cookie.isNotBlank())this["Cookie"]=cookie.trim()
                if(referer.isNotBlank())this["Referer"]=referer.trim()
                if(user.isNotBlank())this["Authorization"]="Basic "+
                    android.util.Base64.encodeToString("$user:$password".toByteArray(),android.util.Base64.NO_WRAP)
            }
            // Browser HLS has its own short, cancellable preview. Keep the
            // extended metadata fallbacks for other sources.
            val preview=withTimeoutOrNull(20_000) {
                val workspace=activeSessionWorkspaceId ?: com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
                val scopedCookies = isolatedDownloadCookieProvider(externalSessionIsolated) {
                    DownloadSessionHeaders.cookieProvider(context, workspace, browserProfileBound)
                }
                val cookieProvider: DownloadCookieProvider = if (siteRule?.omitProfileCookies == true) {
                    val sourceOrigin = siteTransferOrigin(target)
                    val restrictedCookies: DownloadCookieProvider = { candidate ->
                        if (sourceOrigin != null && siteTransferOrigin(candidate) == sourceOrigin) null
                        else scopedCookies(candidate)
                    }
                    restrictedCookies
                } else scopedCookies
                val sessionHeaders=DownloadSessionHeaders.resolve(context,target,probeHeaders,
                    cookieProvider,browserProfileBound)
                when {
                    !externalTarget && fromBrowser && (initialHls || java.net.URI(target).path.orEmpty().endsWith(".m3u8", true)) ->
                        BrowserHlsSize.inspect(target,sessionHeaders,cookieProvider,browserProfileBound)
                    externalTarget -> BrowserHlsSize.Preview(DownloadSizeProbe.inspectExternalReviewHeaders(
                        target,sessionHeaders,cookieProvider,browserProfileBound))
                    plan.headersOnly -> BrowserHlsSize.Preview(DownloadSizeProbe.inspectDirectHeaders(target,sessionHeaders,
                        cookieProvider,browserProfileBound))
                    else -> BrowserHlsSize.Preview(DownloadSizeProbe.inspect(target,sessionHeaders,initialHls,
                        cookieProvider,browserProfileBound))
                }
            } ?: BrowserHlsSize.Preview(if (externalTarget)
                DownloadSizeProbe.Result(null, false, "head-review-unavailable") else DownloadSizeProbe.Result.Unknown)
            currentCoroutineContext().ensureActive()
            if (probeInputRevision != directReviewInputRevision) return@LaunchedEffect
            val inspected = preview.size
            // Do not reconcile a URL estimate as if it described a playlist we
            // just verified is incompatible. An unverified failure is only size evidence.
            // An existing transfer might only need to publish assembled bytes.
            preview.issue?.takeIf { editing == null }?.let { issue ->
                hlsReviewEvidence = BrowserHlsReviewEvidence(
                    hlsReviewAttempt, android.os.SystemClock.elapsedRealtime(), issue,
                )
                sizeResult = inspected
                sizeProbeUrl = target
                return@LaunchedEffect
            }
            // The probe may fail even though the source app supplied an estimated
            // size. Keep useful evidence; never turn an estimate into Content-Length.
            val fallback=providedForAttempt?.takeIf{target==initialUrl.trim()}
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
                    inspected.resolvedUrl, resumeEvidence = inspected.resumeEvidence,
                    responsePage = inspected.responsePage)
            } ?: inspected
            sizeProbeUrl=target
            resolvedMediaUrl=inspected.resolvedUrl?.takeIf {
                it!=target && runCatching{DownloadHttp.validateUrl(it)}.isSuccess
            }
            val declaredName = inspected.directDispositionName
                .takeIf { initialName.isBlank() && !initialHls && !replaceWithInitialSource }
            val suggestedName = suggestedDownloadReviewName(
                current = name,
                metadataName = sizeResult?.name,
                directDispositionName = declaredName,
                canSuggestName = !nameTouched && editing == null && url.trim() == target,
            )
            if (suggestedName == inspected.directDispositionName && suggestedName != name)
                directNameReview = DirectDownloadReviewName(name, suggestedName)
            name = suggestedName
        } finally { sizeLoading=false }
    }
    LaunchedEffect(editing?.id) {
        if(editing!=null && !replaceWithInitialSource) try {
            val secret=withContext(Dispatchers.IO) { DownloadStore(context).secret(editing) }
            val binding = downloadSessionBinding(secret, editing.json.optBoolean(DOWNLOAD_EXTERNAL_INITIAL_GET))
            savedExternalSession = binding.externalSessionIsolated
            url=secret.getString("url"); name=editing.name; destination=editing.json.optString("destination"); sessionOrigin=runCatching { java.net.URL(url) }.getOrNull()
            activeSessionWorkspaceId=binding.workspaceId
            browserProfileBound=binding.browserProfileBound
            hash=editing.json.optString("expectedHash"); hashType=editing.json.optString("hashType","SHA-256")
            val h=secret.optJSONObject("headers") ?: JSONObject(); originalHeaders=h.keys().asSequence().associateWith { h.getString(it) }
            if(browserProfileBound) originalHeaders=downloadHeadersForStorage(originalHeaders,true)
            cookie=if(browserProfileBound) "" else originalHeaders.entries.firstOrNull { it.key.equals("cookie",true) }?.value.orEmpty()
            referer=originalHeaders.entries.firstOrNull { it.key.equals("referer",true) }?.value.orEmpty()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            sourceSessionFailed=true
            originalHeaders=emptyMap(); cookie=""; user=""; password=""
            error="Não foi possível confirmar a sessão original. Feche esta janela e inicie um novo download no mesmo perfil."
        } finally { sourceLoading=false }
    }
    var menuExpanded by remember { mutableStateOf(false) }
    var showSession by remember { mutableStateOf(false) }
    val canEdit=!busy && !sourceLoading && !sourceSessionFailed && !destinationChecking
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val lines = TextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
    fun begin() {
        if (destinationChecking ||
            hlsReviewEvidence?.issueFor(hlsReviewAttempt, android.os.SystemClock.elapsedRealtime())?.preventsStart == true) return
        try {
            DownloadHttp.validateUrl(url)
            require(name.isNotBlank()) { "Informe o nome do arquivo" }
            val currentRuleFolder = currentSuggestedFolder(verifyCategoryGrant = true)
            val target = currentRuleFolder ?: destination
            val reviewError = when (displayedReview.confirm(name, target, currentSuggestedByRule = currentRuleFolder != null)) {
                DisplayedDownloadReview.Confirmation.READY -> null
                DisplayedDownloadReview.Confirmation.DESTINATION_CHANGED ->
                    "O destino mudou. Confira a nova pasta antes de continuar."
                DisplayedDownloadReview.Confirmation.NAME_CHANGED ->
                    "O nome do arquivo mudou. Confira o nome antes de continuar."
                DisplayedDownloadReview.Confirmation.FOLDER_UNIDENTIFIED ->
                    "Aguarde a identificação da pasta ou escolha outro destino."
            }
            if (reviewError != null) {
                error = reviewError
                return
            }
            val headers=if(browserProfileBound) downloadHeadersForStorage(originalHeaders,true).toMutableMap()
                else originalHeaders.filterKeys { it.lowercase() !in setOf("cookie","referer") }.toMutableMap().apply {
                    if(cookie.isNotBlank())this["Cookie"]=cookie.trim()
                    if(referer.isNotBlank())this["Referer"]=referer.trim()
                }
            if(!browserProfileBound && user.isNotBlank()) {
                headers.keys.filter { it.equals("authorization",true) }.forEach(headers::remove)
                headers["Authorization"]="Basic "+android.util.Base64.encodeToString(
                    "$user:$password".toByteArray(),android.util.Base64.NO_WRAP,
                )
            }
            val targetAuthorized = target.isBlank() || selectedDownloadTree(context, target) != null
            if (!targetAuthorized && currentRuleFolder != null) {
                folderRules = folderRules?.let { it.copy(writeGrants = it.writeGrants - currentRuleFolder) }
                error = "A pasta da regra perdeu acesso. Confira o destino antes de continuar."
                return
            }
            require(targetAuthorized) {
                "A pasta não está mais autorizada. Escolha-a de novo ou use a pasta padrão."
            }
            val measured=sizeResult?.takeIf { sizeProbeUrl==url.trim() && (it.bytes ?: 0L)>0L }
            onSubmit(url.trim(),displayedReview.name.trim(),displayedReview.destination,
                hash.trim(),hashType,headers,!nameTouched,measured)
        } catch(e: Exception) { error=e.message ?: "Confira o link e os dados informados" }
    }
    renameRuleOriginal?.let { original ->
        DownloadFilenameRuleDialog(original, onUseName = { proposed ->
            renameRuleOriginal = null
            if (!busy && editing == null && name == original) {
                name = proposed
                nameTouched = true
                reviewedName = true
            } else error = "O nome foi alterado. Abra a regra novamente para conferir."
        }, onDismiss = { renameRuleOriginal = null })
    }
    Dialog(
        onDismissRequest={ if(!busy) onDismiss() },
        properties=DialogProperties(usePlatformDefaultWidth=false, decorFitsSystemWindows=false),
    ) {
        Surface(
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 16.dp, vertical = 12.dp).widthIn(max = 480.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=12.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text(if (editing == null) "Novo download" else "Atualizar download", style = MaterialTheme.typography.titleLarge, color = ink,
                        modifier=Modifier.weight(1f).semantics { heading() })
                    Box {
                        IconButton(onClick={menuExpanded=true},enabled=!sourceSessionFailed) {
                            Icon(Icons.Filled.MoreVert,"Opções do download",tint=muted)
                        }
                        DropdownMenu(expanded=menuExpanded,onDismissRequest={menuExpanded=false}) {
                            if (editing == null) DropdownMenuItem(
                                text = { Text("Ajustar nome com uma regra") }, leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = null) },
                                enabled = canEdit && name.isNotBlank(),
                                onClick = { menuExpanded = false; renameRuleOriginal = name },
                            )
                            DropdownMenuItem(text={Text("Sessão e autenticação")}, leadingIcon = { Icon(Icons.Rounded.VpnKey, contentDescription = null) },
                                onClick={menuExpanded=false;showSession=!showSession})
                            DropdownMenuItem(text={Text("Copiar link")}, leadingIcon = { Icon(Icons.Rounded.ContentCopy, contentDescription = null) },
                                onClick={
                                    menuExpanded=false
                                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
                                        ?.setPrimaryClip(android.content.ClipData.newPlainText("Link",url))
                                })
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Column(Modifier.weight(1f, fill=false).verticalScroll(rememberScrollState()),
                    verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    if(onChooseExisting!=null) TextButton(onClick=onChooseExisting,enabled=canEdit) {
                        Text("Usar link em um download existente")
                    }
                    if(replaceWithInitialSource) Text(
                        "Confirme que é o mesmo arquivo. O ReiVex só reaproveita progresso quando o servidor comprova a mesma versão; caso contrário, começa novamente.",
                        color=muted,style=MaterialTheme.typography.bodySmall,
                    )
                    Text("Link",color=ink,style=MaterialTheme.typography.bodyMedium)
                    TextField(
                        value=url,
                        onValueChange={ next ->
                            if (next != url) invalidateReviewMetadata()
                            val nextOrigin=runCatching {
                                java.net.URL(DownloadHttp.validateUrl(next).toASCIIString())
                            }.getOrNull()
                            if(nextOrigin!=null) {
                                if(sessionOrigin?.let { !DownloadHttp.sameOrigin(it,nextOrigin) }==true) {
                                    originalHeaders=originalHeaders.filterKeys {
                                        if(browserProfileBound) it.equals("User-Agent", true)
                                        else false // a different origin must not inherit external headers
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
                        maxLines=3,
                        minLines=1,
                        colors=lines,
                        textStyle=MaterialTheme.typography.bodyMedium,
                        placeholder={Text("https://…")},
                    )
                    resolvedMediaUrl?.let {resolved ->
                        val confirmedHost=runCatching {java.net.URL(resolved).host}
                            .getOrDefault("")
                        if(confirmedHost.isNotBlank()) {
                            Text("Arquivo encontrado após redirecionamento: "+confirmedHost,
                                color=muted,
                                style=MaterialTheme.typography.bodySmall)
                            TextButton(onClick={
                                (context.getSystemService(Context.CLIPBOARD_SERVICE)
                                    as? android.content.ClipboardManager)?.setPrimaryClip(
                                    android.content.ClipData.newPlainText("Link do vídeo",resolved))
                            }) {Text("Copiar endereço final")}
                        }
                    }
                    if (reviewShouldShowPageWarning(url,
                            externalOffer && url.trim() == initialUrl.trim(),
                            sizeResult?.takeIf { sizeProbeUrl == url.trim() })) {
                        Text(
                            "Este endereço parece uma página ou intermediário. " +
                                "O link real do vídeo pode ser diferente.",
                            color=muted,
                            style=MaterialTheme.typography.bodySmall
                        )
                        TextButton(
                            onClick={
                                if(browserProfileBound &&
                                    BrowserProfileRepository(context).selectedId() != activeSessionWorkspaceId) {
                                    error="Selecione o perfil original no navegador antes de procurar o vídeo."
                                } else {
                                    startReiVexPane(
                                        context,
                                        Intent(context,DownloadBrowserActivity::class.java)
                                            .setData(Uri.parse(url))
                                    )
                                }
                            },
                            enabled=canEdit
                        ) {Text("Encontrar vídeo no navegador")}
                    }
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text("Nome do arquivo", color = ink, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        val confirmed=sizeResult?.takeIf { sizeProbeUrl == url.trim() && (it.bytes ?: 0L)>0L }
                        if(sizeLoading) {
                            CircularProgressIndicator(Modifier.size(16.dp),
                                color=muted,strokeWidth=2.dp)
                            Spacer(Modifier.width(12.dp))
                        } else if((confirmed==null || externalTarget) && hlsReviewIssue?.preventsStart != true) {
                            IconButton(enabled=!externalTarget || canEdit, onClick={
                                invalidateReviewMetadata()
                                explicitRefreshRevision = directReviewInputRevision
                                sizeRetry++
                            },modifier=Modifier.size(48.dp)) {
                                Icon(Icons.Filled.Refresh,"Consultar tamanho novamente",
                                    tint=muted,modifier=Modifier.size(20.dp))
                            }
                        }
                        IconButton(
                            modifier=Modifier.size(48.dp),
                            onClick={
                                (context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)
                                    ?.setPrimaryClip(android.content.ClipData.newPlainText("Nome",name))
                            },
                        ) {
                            Icon(Icons.Filled.ContentCopy,"Copiar nome",tint=muted,
                                modifier=Modifier.size(20.dp))
                        }
                    }
                    val measured = sizeResult?.takeIf { sizeProbeUrl == url.trim() && (it.bytes ?: 0L) > 0L }
                    if (measured != null) {
                        val availableBytes = downloadReviewAvailableBytes(storageBytes, effectiveDestination)
                        val space = availableBytes?.let { " • Livre: " + Formatter.formatFileSize(context, it) }.orEmpty()
                        Text(
                            "Arquivo: " + (if (measured.exact) "" else "≈ ") + Formatter.formatFileSize(context, measured.bytes!!) + space,
                            color = muted, style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    sizeResult?.takeIf { sizeProbeUrl == url.trim() }?.resumeEvidence?.label?.let { label ->
                        Text(label, color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                    if (hlsReviewIssue != null) {
                        val message = when (hlsReviewIssue) {
                            BrowserHlsReviewIssue.DECLARED_DRM ->
                                "Esta versão do vídeo declara proteção DRM e não pode ser baixada pelo ReiVex."
                            BrowserHlsReviewIssue.UNSUPPORTED_ENCRYPTION ->
                                "O ReiVex não oferece suporte à criptografia desta versão do vídeo."
                            BrowserHlsReviewIssue.INVALID_KEY_DECLARATION ->
                                "Não foi possível validar a declaração de criptografia da playlist."
                        }
                        Text(message, color = if (hlsReviewIssue.preventsStart) MaterialTheme.colorScheme.error else muted,
                            style = MaterialTheme.typography.bodySmall)
                    } else if(!sizeLoading && (sizeResult?.bytes ?: 0L)<=0L && url.isNotBlank()) {
                        val sizeMessage=when(sizeResult?.source) {
                            "signed-http-401" -> "O servidor exige autenticação. Abra novamente o vídeo e capture o link."
                            "signed-http-403" -> "O servidor recusou o link; ele pode ter expirado. Gere um link novo na página."
                            "hls-preview-timeout" -> "A estimativa do vídeo demorou. Você ainda pode iniciar o download."
                            "hls-preview-live" -> "Transmissão ao vivo sem tamanho final."
                            "hls-preview-missing" -> "O link do vídeo não está mais disponível."
                            "hls-preview-unavailable" -> "Não foi possível estimar o tamanho deste vídeo."
                            "proxy-deferred" -> "Com proxy ativo, o ReiVex verifica o tamanho após iniciar o download."
                            "site-rules-unavailable" -> "A regra deste site não pôde ser lida. O ReiVex não consultou o link fora da rota definida."
                            "head-not-supported" -> "O servidor não informa o tamanho antes de iniciar o download."
                            "head-metadata-missing" ->
                                "O servidor não informou o tamanho na consulta. O ReiVex pode verificá-lo ao iniciar."
                            "head-review-forbidden" -> "O servidor recusou a consulta de tamanho. Tente iniciar ou gere um link novo."
                            "head-review-gone" -> "O endereço não respondeu à consulta. Se o download falhar, gere um link novo."
                            "head-review-delayed" -> "O servidor pediu para aguardar. Você pode atualizar mais tarde."
                            "head-review-unavailable" -> "Não foi possível confirmar o tamanho. Você ainda pode iniciar o download."
                            else -> if (protectFirstExternalGet && url.trim() == initialUrl.trim())
                                "O ReiVex verifica o tamanho ao iniciar o download."
                            else "Tamanho não informado pelo servidor."
                        }
                        Text(sizeMessage,
                            color=muted,style=MaterialTheme.typography.bodySmall)
                    }
                    TextField(
                        value=displayedReview.name,
                        onValueChange={name=it;nameTouched=true;reviewedName=true},
                        modifier=Modifier.fillMaxWidth(),
                        enabled=canEdit && editing==null,
                        singleLine=true,
                        textStyle=MaterialTheme.typography.bodyMedium,
                        colors=lines,
                    )
                    dialogCategory?.let {
                        Text("Categoria: ${it.title}", color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                    if (namingRulesUnavailable) Text(
                        "Não foi possível carregar as regras de nome.",
                        color = muted, style = MaterialTheme.typography.bodySmall,
                    )
                    nameProposal?.let { preview ->
                        Text("Nome sugerido pela regra: ${preview.proposedFilename}", style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(enabled = canEdit, onClick = {
                                if (!busy && !reviewedName && namingRuleUrl == url.trim() &&
                                    preview.originalFilename == name.trim()) {
                                    DownloadRenameRule.confirmedFilename(preview, explicitlyConfirmed = true,
                                        eligibleNewItem = editing == null && !replaceWithInitialSource)?.let {
                                        name = it
                                        nameTouched = true
                                        reviewedName = true
                                    }
                                }
                            }) { Text("Usar sugestão") }
                            TextButton(enabled = canEdit, onClick = {
                                if (!busy && !reviewedName && namingRuleUrl == url.trim() &&
                                    preview.originalFilename == name.trim()) {
                                    nameTouched = true
                                    reviewedName = true
                                }
                            }) { Text("Manter meu nome") }
                        }
                    }
                    val folderDisplay = when {
                        displayedReview.destination.isBlank() -> "Downloads/ReiVex"
                        displayedReview.usesUnlabeledDestination -> "Pasta já definida (nome indisponível)"
                        displayedReview.folderLookupFailed -> "Não foi possível identificar a pasta"
                        else -> displayedReview.resolvedLabel ?: "Identificando pasta…"
                    }
                    Text(
                        "Destino: $folderDisplay${if (displayedReview.suggestedByRule) " (regra)" else ""}",
                        style = MaterialTheme.typography.bodySmall, color = muted,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(enabled = canEdit, onClick = {
                            try { folderPicker.launch(selectedDownloadTree(context, effectiveDestination)) }
                            catch (_: ActivityNotFoundException) { destinationError = "O seletor de pastas do Android não está disponível." }
                        }) { Text("Escolher pasta") }
                        if (effectiveDestination.isNotBlank()) TextButton(enabled = canEdit, onClick = {
                            destination = ""; destinationManual = true; destinationError = ""
                        }) { Text("Usar padrão") }
                        if (displayedReview.folderLookupFailed) TextButton(enabled = canEdit, onClick = {
                            destinationLookupRetry++
                        }) { Text("Tentar identificar pasta") }
                    }
                    if (editing != null && destination != editing.json.optString("destination")) Text(
                        "Ao mudar de pasta, esta transferência começa do zero.",
                        color = muted, style = MaterialTheme.typography.bodySmall,
                    )
                    if (destinationError.isNotBlank()) Text(destinationError, color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                    if(showSession) {
                        if (false) OutlinedTextField(hash, { hash = it }, label = { Text("Hash de referência (opcional)") },
                            modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = canEdit)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            downloadReferenceHashChoices.forEach { algorithm ->
                                TextButton(enabled = canEdit, onClick = { hashType = algorithm }) {
                                    Text(if (hashType == algorithm) "✓ $algorithm" else algorithm)
                                }
                            }
                        }
                        if(browserProfileBound) Text(
                            "Este download usa a sessão do perfil de navegador que o iniciou.",
                            color=muted,style=MaterialTheme.typography.bodySmall,
                        ) else {
                            TextField(referer,{ if (it != referer) { invalidateReviewMetadata(); referer=it } },label={Text("Referer")},
                                modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=canEdit,colors=lines)
                            TextField(cookie,{ if (it != cookie) { invalidateReviewMetadata(); cookie=it } },label={Text("Cookie")},
                                modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=canEdit,colors=lines)
                            TextField(user,{ if (it != user) { invalidateReviewMetadata(); user=it } },label={Text("Usuário (opcional)")},
                                modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=canEdit,colors=lines)
                            TextField(password,{ if (it != password) { invalidateReviewMetadata(); password=it } },label={Text("Senha (opcional)")},
                                modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=canEdit,
                                visualTransformation=PasswordVisualTransformation(),colors=lines)
                        }
                    }
                    if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error,
                        style=MaterialTheme.typography.bodySmall)
                    if(submissionError.isNotBlank()) Text(submissionError,
                        color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                }
                FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick=onDismiss,enabled=!busy) {
                        Text("Cancelar")
                    }
                    Button(onClick=::begin,enabled=canEdit && displayedReview.canConfirm &&
                        hlsReviewIssue?.preventsStart != true && (!externalTarget || !sizeLoading) &&
                        (fromBrowser || !sizeLoading ||
                        (editing == null && !hlsHint && directReviewMayStartWithoutSize(url)))) {
                        Text(when {
                            busy -> "Iniciando…"
                            displayedReview.usesUnlabeledDestination && editing == null -> "Iniciar na pasta definida"
                            displayedReview.usesUnlabeledDestination -> "Retomar na pasta definida"
                            editing == null -> "Iniciar"
                            else -> "Retomar"
                        })
                    }
                }
            }
        }
    }

}


private const val FILE_MANAGER_TREE_PREFERENCE = "files.manager_tree"

@Composable
private fun FilesManagerRoute(store: DownloadStore, onBack: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { ReiVexPreferences(context) }
    val catalog = remember(context, store) {
        DownloadStoreFileManagerCatalog(context, store) { oldUri, newUri ->
            VideoPlayerPreferences(context).migratePosition(oldUri, newUri)
            VideoPlaybackHistory(context).migrateUri(oldUri, newUri)
            VideoBookmarkStore(context).migrateUri(oldUri, newUri)

        }
    }
    val scope = rememberCoroutineScope()
    var tree by remember { mutableStateOf<Uri?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var showFavoriteFolders by remember { mutableStateOf(false) }

    LaunchedEffect(preferences) {
        try {
            val saved = preferences.getPreference(FILE_MANAGER_TREE_PREFERENCE, "").orEmpty()
            tree = saved.takeIf { it.isNotBlank() }?.let(Uri::parse)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            message = "Não foi possível carregar a pasta escolhida."
        } finally {
            loaded = true
        }
    }
    val chooseFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { picked ->
        if (picked != null && !selecting) scope.launch {
            selecting = true
            try {
                withContext(Dispatchers.IO) { persistDownloadTree(context, picked) }
                preferences.setPreference(FILE_MANAGER_TREE_PREFERENCE, picked.toString())
                tree = picked
                message = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Não foi possível usar esta pasta. Escolha uma pasta com permissão de leitura e gravação."
            } finally {
                selecting = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        VexScreenHeader("Pastas e arquivos", onBack = onBack) {
            IconButton(onClick = { showFavoriteFolders = true }, enabled = loaded && !selecting) {
                Icon(Icons.Filled.Star, contentDescription = "Pastas favoritas")
            }
        }
        message?.let {
            Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
        }
        if (!loaded || selecting) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            FileManagerScreen(tree, catalog, onChooseFolder = { chooseFolder.launch(tree) }, modifier = Modifier.weight(1f))
        }
    }
    if (showFavoriteFolders) VexAlertDialog(
        onDismissRequest = { showFavoriteFolders = false },
        title = { Text("Pastas favoritas") },
        text = {
            LocalFolderFavoritesSection(
                currentFolder = tree,
                onOpenFolder = { favorite ->
                    if (loaded && !selecting) {
                        tree = favorite
                        message = null
                        showFavoriteFolders = false
                    }
                },
                modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = { TextButton(onClick = { showFavoriteFolders = false }) { Text("Fechar") } },
    )
}
