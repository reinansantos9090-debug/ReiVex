package com.reivex.browser.downloads
import com.reivex.browser.ui.components.VexAlertDialog
import com.reivex.browser.activity.ActivityKind
import com.reivex.browser.activity.LocalActivityLog

import com.reivex.browser.credentials.CredentialVaultScreen
import com.reivex.browser.credentials.BrowserVaultFillController
import com.reivex.browser.credentials.BrowserCredentialFillRequest
import com.reivex.browser.downloads.translation.AndroidPageTranslationAdapter
import com.reivex.browser.downloads.translation.BrowserTranslationController
import com.reivex.browser.downloads.translation.BrowserTranslationDialog
import com.reivex.browser.downloads.translation.BrowserTranslationPolicy
import com.reivex.browser.downloads.translation.BrowserTranslationRequest
import com.reivex.browser.downloads.translation.evaluateTranslationScript
import com.reivex.browser.ui.components.BrowserPageQrDialog
import com.reivex.browser.ui.components.BrowserPageQrPolicy
import com.reivex.browser.ui.components.BrowserPageQrRequest
import com.reivex.browser.ui.components.vexSectionAccent

import android.content.Intent
import com.reivex.browser.torrent.TorrentActivity
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.Manifest
import android.widget.Toast
import android.print.PrintManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.reivex.browser.offline.OfflineBatchPolicy
import com.reivex.browser.offline.OfflineBatchReview
import com.reivex.browser.offline.OfflineBatchRun
import com.reivex.browser.offline.OfflineBatchScreen
import com.reivex.browser.offline.OfflineLimitException
import com.reivex.browser.offline.OfflinePageRefreshContract
import com.reivex.browser.offline.OfflinePageVersionPolicy
import com.reivex.browser.offline.OfflineRefreshNavigation
import com.reivex.browser.offline.browserOfflineStore
import com.reivex.browser.offline.offlineSite
import com.reivex.browser.offline.saveBrowserOfflinePage
import com.reivex.browser.offline.saveBrowserOfflineArticle
import com.reivex.browser.ui.motion.ReiVexPaneMotion
import com.reivex.browser.ui.motion.startReiVexPane
import com.reivex.browser.ui.theme.ReiVexPreservedBrowserNavigationChrome
import com.reivex.browser.ui.theme.ReiVexSealBrowserTheme
import com.reivex.browser.profiles.BrowserProfile
import com.reivex.browser.profiles.BrowserProfileDialog
import com.reivex.browser.profiles.BrowserProfileDownloadPolicy
import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.profiles.BrowserProfileUnavailableScreen
import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap

private class GeneratedBrowserSave(
    val webView: WebView,
    val tabId: String,
    val page: String,
    val epoch: Int,
)


private data class CaptureDismissalUi(
    val page: BrowserReaderRequest,
    val profileId: String,
    val token: BrowserCaptureDismissals.ScopeToken,
    val undo: BrowserCaptureDismissals.UndoToken?,
)

/** The selected URL is edited and enqueued over the web page, never via navigation. */
private data class BrowserDownloadOffer(
    val url: String,
    val headers: Map<String,String>,
    val workspaceId: String,
    val title: String,
    val filename: String,
    val capture: PlayerMediaCandidate?,
    val hlsHint: Boolean,
    val browserLength: Long? = null,
    val providerEstimatedSize:Long?=null,
)

/** HTTP requests never include URL fragments, but player routes may store
 * quality/chunk metadata there. Match captured headers against the wire URL. */
private fun mediaRequestKey(url:String):String = runCatching {
    Uri.parse(url).buildUpon().fragment(null).build().toString()
}.getOrDefault(url.substringBefore('#'))

/** Full-screen browser. Only explicit user actions enqueue a transfer. No JS bridge or SSL bypass. */
class DownloadBrowserActivity: ComponentActivity() {
    private val paneMotion = ReiVexPaneMotion(this, sealBrowserChrome = true)
    private val tabs=mutableStateListOf<BrowserTab>()
    private val tabGroups = mutableStateListOf<BrowserTabGroup>()
    private val recentlyClosed = ClosedNormalBrowserTabs()
    // The tab overview disposes the WebView before a tab is closed.
    private val committedNormalTabs = mutableSetOf<String>()
    // A disposed WebView clears observed request headers. Retain only the exclusion bit per tab.
    private val offlineBatchCredentialTabs = mutableSetOf<String>()
    private val offlineBatchReadyTabs = mutableSetOf<String>()
    private var offlineBatch by mutableStateOf<OfflineBatchRun?>(null)
    private val guideCollection = BrowserGuideCollectionPolicy(android.os.SystemClock::elapsedRealtime)
    private val guideDocuments = mutableMapOf<String, BrowserGuideCollectionPolicy.Scope>()
    private var guideCollectionForeground by mutableStateOf(false)
    private var canReopenTab by mutableStateOf(false)
    private val profileRepository by lazy { BrowserProfileRepository(applicationContext) }
    private val profileSessionPreferences by lazy {
        checkNotNull(BrowserCustomUserAgent.sessionPreferences(this, activeProfileId))
    }
    private var customBrowserUserAgent by mutableStateOf<String?>(null)
    private var activeProfileId by mutableStateOf(DEFAULT_BROWSER_PROFILE_ID)
    private var profileAvailable by mutableStateOf(true)
    private var profileUnavailableReason by mutableStateOf("")
    private var profileCatalogRevision by mutableIntStateOf(0)
    // A Service Worker can finish after its pane is closed. Its callback is
    // process-global and provides no tab identity, so skip media observation
    // for the remainder of this Activity once a second pane has opened.
    private val splitUsedServiceWorkers = java.util.concurrent.atomic.AtomicBoolean(false)
    private var searchEngine by mutableStateOf(BrowserSearchEngine.GOOGLE)
    private var customSearchTemplate by mutableStateOf<String?>(null)
    private var customSearchEnabled by mutableStateOf(false)
    private var defaultDesktop by mutableStateOf(false)
    private var pageDarkening by mutableStateOf(BrowserPageDarkening.Mode.RESPECT_SITE_AND_SYSTEM)
    private var siteDisplayPreferences by mutableStateOf<Set<String>>(emptySet())
    private var siteImagePreferences by mutableStateOf<Set<String>>(emptySet())
    private var siteJavaScriptOrigins by mutableStateOf<Set<String>>(emptySet())
    private var siteThirdPartyCookieOrigins by mutableStateOf<Set<String>>(emptySet())
    private var siteTextScalePreferences by mutableStateOf<Set<String>>(emptySet())
    private var addressBarPlacement by mutableStateOf(BrowserAddressBarPlacement.TOP)
    private var pageTextScale by mutableIntStateOf(100)
    private var savingOfflinePage by mutableStateOf(false)
    private var profileSettingsRequested by mutableStateOf(false)
    private var siteManagerRequested by mutableStateOf(false)
    private var httpsSettingsRequested by mutableStateOf(false)

    private fun loadPagePreferences() {
        customBrowserUserAgent = if (profileAvailable && profileRepository.selectedProfileOrNull()?.id == activeProfileId)
            BrowserCustomUserAgent.read(profileSessionPreferences) else null
        defaultDesktop = runCatching { profileSessionPreferences.getBoolean(BROWSER_DESKTOP_DEFAULT, false) }.getOrDefault(false)
        pageDarkening = BrowserPageDarkening.modeFrom(runCatching {
            profileSessionPreferences.getString(BrowserPageDarkening.PREF, null)
        }.getOrNull())
        pageTextScale = browserTextScale(runCatching { profileSessionPreferences.getString(BROWSER_TEXT_SCALE, null) }.getOrNull())
    }

    private fun createNormalTab(
        url: String,
        headers: Map<String, String> = emptyMap(),
        desktop: Boolean = defaultDesktop,
        desktopOverride: Boolean? = null,
        openerId: String? = null,
    ): BrowserTab = BrowserTab(url, headers, openerId = openerId).apply {
        desktopMode = desktop
        desktopModeOverride = desktopOverride
    }

    private fun saveSiteDisplayMode(origin: String, mode: BrowserSiteDisplayMode): Boolean {
        if (privateOpen || !profileAvailable || BrowserPrivacyPolicy.secureOrigin(origin) != origin) return false
        val updated = BrowserSitePreferences.set(siteDisplayPreferences, origin, mode)
        if (updated == siteDisplayPreferences && mode != BrowserSitePreferences.forOrigin(siteDisplayPreferences, origin)) return false
        siteDisplayPreferences = updated
        profileSessionPreferences.edit().putStringSet(BrowserSitePreferences.PREF, updated).apply()
        return true
    }

    private fun addNormalTab(
        url: String,
        headers: Map<String, String> = emptyMap(),
        desktop: Boolean = defaultDesktop,
        desktopOverride: Boolean? = null,
        openerId: String? = null,
    ): Boolean {
        if (tabs.size >= MAX_NORMAL_BROWSER_TABS) {
            Toast.makeText(this, "Limite de guias abertas. Feche uma guia para continuar.", Toast.LENGTH_SHORT).show()
            return false
        }
        val tab = createNormalTab(url, headers, desktop, desktopOverride, openerId)
        tabs.add(tab)
        activeTabId = tab.id
        return true
    }

    private fun supportsNamedProfiles(): Boolean =
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)

    private fun persistCurrentProfileTabs(): Boolean {
        val (snapshot, selected, organization) = normalTabSnapshot()
        return profileSessionPreferences.edit()
            .putString("normal_tabs", JSONArray(snapshot.map { it.address }).toString())
            .putString("normal_tab_desktop_modes", encodeDesktopFlags(snapshot))
            .putString("normal_tab_organization", organization.encode())
            .putInt("normal_tab_selected", selected)
            .commit()
    }

    private fun selectBrowserProfile(id: String): Boolean {
        if (id == activeProfileId) return true
        if (id != DEFAULT_BROWSER_PROFILE_ID && (!supportsNamedProfiles() || profileRepository.profile(id) == null)) return false
        if (!persistCurrentProfileTabs()) return false
        if (!profileRepository.select(id)) return false
        clearGuideCollection()
        clearConsumedNavigationIntent()
        recreate()
        return true
    }

    private fun createBrowserProfile(label: String): Boolean {
        if (!supportsNamedProfiles()) return false
        if (!persistCurrentProfileTabs()) return false
        val created = profileRepository.create(label) ?: return false
        if (!profileRepository.select(created.id)) return false
        clearGuideCollection()
        clearConsumedNavigationIntent()
        recreate()
        return true
    }

    private fun clearConsumedNavigationIntent() {
        requested = ""
        sourceHeaders = emptyMap()
        intent?.apply {
            data = null
            removeExtra(Intent.EXTRA_TEXT)
            removeExtra(Intent.EXTRA_SUBJECT)
            removeExtra("url")
            removeExtra("downloadUrl")
            removeExtra("mediaUrl")
        }
    }

    private fun requestBrowserProfileDeletion(id: String) {
        if (!profileRepository.requestDeletion(id)) {
            Toast.makeText(this, "Não foi possível solicitar a exclusão deste perfil.", Toast.LENGTH_SHORT).show()
            return
        }
        profileCatalogRevision++
        Toast.makeText(this, "Exclusão solicitada. O WebView processará os dados na próxima inicialização.", Toast.LENGTH_LONG).show()
        if (id == activeProfileId) recreate()
    }

    private var browserHomeUrl by mutableStateOf<String?>(null)
    private var offlineRefresh by mutableStateOf<OfflineRefreshNavigation?>(null)

    private fun updateBrowserHome(address: String?) {
        browserHomeUrl = address
        val editor = profileSessionPreferences.edit()
        if (address == null) editor.remove("browser_home_url") else editor.putString("browser_home_url", address)
        editor.apply()
    }

    private fun copyWebAddress(url: String) {
        val clipboard = getSystemService(android.content.ClipboardManager::class.java)
        val clip = android.content.ClipData.newPlainText("Endereço da web", url)
        if (Build.VERSION.SDK_INT >= 33 && ('?' in url || '#' in url)) {
            clip.description.extras = android.os.PersistableBundle().apply {
                putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboard?.setPrimaryClip(clip)
    }

    private fun shareWebAddress(url: String) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
        }, null))
    }
    private var privateOpen by mutableStateOf(false)
    private var popupSites by mutableStateOf<Set<String>>(emptySet())

    private fun savePopupSitePreferences(sites: Set<String>) {
        popupSites = sites
        profileSessionPreferences.edit().putStringSet("popup_sites", sites).apply()
    }
    private var activeTabId by mutableStateOf("")
    private var incomingGeneration by mutableIntStateOf(0)
    private var requested by mutableStateOf("")
    private var sourceHeaders by mutableStateOf<Map<String,String>>(emptyMap())
    private var pendingOffer by mutableStateOf<BrowserDownloadOffer?>(null)
    private var offerError by mutableStateOf("")
    private var web: WebView?=null
    private var browserActionMode by mutableStateOf<android.view.ActionMode?>(null)
    private var webTabId: String = ""
    internal val browserWorkspaceKey: String get() = activeProfileId
    internal val currentBrowserWebView: WebView? get() =
        web?.takeIf { webTabId == activeTabId && !privateOpen && profileAvailable }
    private val mediaRequests=ConcurrentHashMap<String,Pair<Long,Map<String,String>>>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        paneMotion.onCreate(intent, savedInstanceState)
        sweepAbandonedPrivateProfiles()
        val fromSiteShortcut = intent.hasCategory(BrowserHomeScreenShortcut.ROUTE_CATEGORY)
        if (!DownloadAdvancedPreferences(this).accepts(intent, browser = true) ||
            (!fromSiteShortcut && routeSharedDownload(intent))) {
            finish(); return
        }
        activeProfileId = profileRepository.selectedId()
        if (fromSiteShortcut) {
            requested = siteShortcutAddress(intent).orEmpty()
            // Never keep externally supplied extras for Activity recreation.
            setIntent(Intent(this, DownloadBrowserActivity::class.java))
        } else {
            accept(intent)
            profileSettingsRequested = intent.getBooleanExtra(EXTRA_OPEN_PROFILE_SETTINGS, false)
            intent.removeExtra(EXTRA_OPEN_PROFILE_SETTINGS)
            siteManagerRequested = intent.getBooleanExtra(EXTRA_OPEN_SITE_MANAGER, false)
            intent.removeExtra(EXTRA_OPEN_SITE_MANAGER)
            httpsSettingsRequested = intent.getBooleanExtra(EXTRA_OPEN_HTTPS_SETTINGS, false)
            intent.removeExtra(EXTRA_OPEN_HTTPS_SETTINGS)
        }
        val profileSupportsIsolation = supportsNamedProfiles()
        profileAvailable = profileRepository.ensureProfileOpen(activeProfileId)
        profileUnavailableReason = when {
            profileAvailable -> ""
            !profileSupportsIsolation -> "Este Android System WebView não oferece MULTI_PROFILE."
            else -> "O Android System WebView não conseguiu abrir o armazenamento deste perfil."
        }
        searchEngine = BrowserSearchEngine.fromId(profileSessionPreferences.getString("search_engine", null))
        customSearchTemplate = profileSessionPreferences.getString("custom_search_template", null)
            ?.let(BrowserCustomSearchProvider::validate)
        customSearchEnabled = customSearchTemplate != null &&
            profileSessionPreferences.getBoolean("custom_search_enabled", false)
        loadPagePreferences()
        addressBarPlacement = BrowserAddressBarPlacement.fromPreference(
            runCatching { profileSessionPreferences.getString(BrowserAddressBarPlacement.PREF, null) }.getOrNull(),
        )
        browserHomeUrl = profileSessionPreferences.getString("browser_home_url", null)?.let(BrowserNavigationUxPolicy::homePage)
        popupSites = profileSessionPreferences.getStringSet("popup_sites", emptySet()).orEmpty().toSet()
        siteDisplayPreferences = BrowserSitePreferences.canonicalize(
            profileSessionPreferences.getStringSet(BrowserSitePreferences.PREF, emptySet()).orEmpty(),
        )
        siteImagePreferences = BrowserSitePreferences.canonicalizeImageOrigins(
            profileSessionPreferences.getStringSet(BrowserSitePreferences.IMAGE_PREF, emptySet()).orEmpty(),
        )
        siteJavaScriptOrigins = BrowserSitePreferences.canonicalizeRestrictedOrigins(
            profileSessionPreferences.getStringSet(BrowserSitePreferences.JAVASCRIPT_BLOCK_PREF, emptySet()).orEmpty(),
        )
        siteThirdPartyCookieOrigins = BrowserSitePreferences.canonicalizeRestrictedOrigins(
            profileSessionPreferences.getStringSet(BrowserSitePreferences.THIRD_PARTY_COOKIE_BLOCK_PREF, emptySet()).orEmpty(),
        )
        siteTextScalePreferences = BrowserSitePreferences.canonicalizeTextScales(
            profileSessionPreferences.getStringSet(BrowserSitePreferences.TEXT_SCALE_PREF, emptySet()).orEmpty(),
        )
        val savedProfileId = savedInstanceState?.getString("browser.profile_id")
        val savedProfileMatches = savedProfileId == activeProfileId ||
            (savedProfileId == null && activeProfileId == DEFAULT_BROWSER_PROFILE_ID)
        val stateUrls = if (savedProfileMatches) savedInstanceState?.getStringArrayList("browser.urls") else null
        val diskTabs = if (stateUrls == null)
            runCatching { JSONArray(profileSessionPreferences.getString("normal_tabs", "[]")) }.getOrNull()
            else null
        val restored = stateUrls
            ?: diskTabs?.let { list -> (0 until minOf(list.length(), MAX_NORMAL_BROWSER_TABS)).map { list.optString(it) } }
            ?: emptyList()
        val desktopFlags = if (stateUrls != null) savedInstanceState?.getString("browser.desktop_modes")
            else if (diskTabs != null) profileSessionPreferences.getString("normal_tab_desktop_modes", null) else null
        val organization = decodeBrowserTabOrganization(
            if (stateUrls != null) savedInstanceState?.getString("browser.organization")
            else profileSessionPreferences.getString("normal_tab_organization", null),
            minOf(restored.size, MAX_NORMAL_BROWSER_TABS),
        )
        tabGroups.addAll(organization.groups)
        restoreNormalBrowserTabs(restored, desktopFlags, defaultDesktop).forEachIndexed { index, saved ->
            tabs.add(createNormalTab(saved.address, desktop = saved.desktop, desktopOverride = saved.desktopOverride).apply {
                placement = organization.placementAt(index)
                if (saved.address.isNotBlank()) title = BrowserAdBlock.host(saved.address)
            })
        }
        if (tabs.isEmpty()) {
            tabs.add(if (requested.isNotBlank()) createNormalTab(requested, sourceHeaders) else createNormalTab(browserHomeUrl.orEmpty()))
        }
        val selected = (if (stateUrls != null) savedInstanceState?.getInt("browser.selected")
            else if (diskTabs != null) profileSessionPreferences.getInt("normal_tab_selected", 0) else 0) ?: 0
        activeTabId=tabs.getOrElse(selected){tabs.first()}.id
        if (requested.isNotBlank()) {
            val existing = tabs.firstOrNull { it.initialUrl == requested }
            if (existing == null) addNormalTab(requested, sourceHeaders)
            else if (fromSiteShortcut) activeTabId = existing.id
        }
        setContent { ReiVexSealBrowserTheme { BrowserShell() } }
    }
    override fun finish() {
        paneMotion.beforeFinish()
        super.finish()
        paneMotion.afterFinish()
    }

    override fun onNewIntent(intent: Intent) {
        offlineBatch?.cancel()
        guideCollection.cancelPending()
        super.onNewIntent(intent)
        val fromSiteShortcut = intent.hasCategory(BrowserHomeScreenShortcut.ROUTE_CATEGORY)
        if (!DownloadAdvancedPreferences(this).accepts(intent, browser = true) ||
            (!fromSiteShortcut && routeSharedDownload(intent))) return
        if (fromSiteShortcut) {
            val address = siteShortcutAddress(intent) ?: return
            if (!profileAvailable) return
            val existing = tabs.firstOrNull { !it.home && it.url == address && it.headers.isEmpty() }
            if (existing == null) {
                if (!addNormalTab(address)) return
            } else activeTabId = existing.id
            incomingGeneration++
            return
        }
        accept(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_PROFILE_SETTINGS, false)) {
            intent.removeExtra(EXTRA_OPEN_PROFILE_SETTINGS)
            privateOpen = false
            profileSettingsRequested = true
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_SITE_MANAGER, false)) {
            intent.removeExtra(EXTRA_OPEN_SITE_MANAGER)
            privateOpen = false
            siteManagerRequested = true
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_HTTPS_SETTINGS, false)) {
            intent.removeExtra(EXTRA_OPEN_HTTPS_SETTINGS)
            privateOpen = false
            httpsSettingsRequested = true
        }
        if(requested.isNotBlank()) {
            privateOpen = false
            addNormalTab(requested, sourceHeaders)
        }
    }
    private fun siteShortcutAddress(intent: Intent): String? {
        val address = BrowserHomeScreenShortcut.routeAddress(intent.action, intent.dataString, activeProfileId, privateOpen)
        if (address == null) {
            val message = if (privateOpen || activeProfileId != DEFAULT_BROWSER_PROFILE_ID)
                "O atalho de site funciona apenas no perfil padrão, fora da sessão privada."
            else "Este atalho não contém um endereço compatível."
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
        return address
    }

    private fun routeSharedDownload(intent: Intent): Boolean {
        if (intent.action != Intent.ACTION_SEND || !BrowserShareRoute.preferDownload(
                intent.component?.className,
                DownloadAdvancedPreferences(this).enabled(AdvancedDownloadFlag.PREFER_SHARED),
            )) return false
        val target = Intent(intent).apply {
            component = android.content.ComponentName(this@DownloadBrowserActivity, DownloadsActivity::class.java)
            selector = null
            flags = 0
        }
        return runCatching { startReiVexPane(this, target) }.isSuccess
    }
    private fun accept(intent: Intent) {
        // Nuvio's external-player ACTION_VIEW can also land in the browser,
        // which has a separate Android VIEW intent filter. Preserve the same
        // String[] headers here as in DownloadsActivity.
        val viewData = intent.dataString.takeIf { intent.action == Intent.ACTION_VIEW }
        val raw=if(intent.action==Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty() else intent.dataString.orEmpty()
        val candidates=DownloadSourceSelection.incoming(
            texts=listOf(raw,intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()),
            explicitUrls=listOfNotNull(intent.dataString,
                intent.getStringExtra("url"),
                intent.getStringExtra("downloadUrl"),
                intent.getStringExtra("mediaUrl")), viewData=viewData
        )
        requested=candidates.firstOrNull()?.url.orEmpty()
        val headerSource = intent.dataString?.takeIf { rawUrl ->
            runCatching { DownloadHttp.validateUrl(rawUrl) }.isSuccess
        } ?: candidates.singleOrNull()?.url
        sourceHeaders = DownloadSourceSelection.scopedIncomingHeaders(
            DownloadIncomingHeaders.parse(intent), headerSource, requested,
        )
        incomingGeneration++
        intent.data=null; intent.removeExtra(Intent.EXTRA_TEXT)
    }
    private fun normalTabSnapshot(): Triple<List<BrowserNormalTabState>, Int, BrowserTabOrganization> {
        val selected = tabs.indexOfFirst { it.id == activeTabId }.coerceAtLeast(0)
        val start = (selected - MAX_NORMAL_BROWSER_TABS + 1).coerceAtLeast(0)
        val window = tabs.drop(start).take(MAX_NORMAL_BROWSER_TABS)
        val addresses = window.map { tab ->
            val address = if (tab.home) "" else BrowserPrivacyPolicy.restorableAddress(tab.url, tab.headers.isNotEmpty()).orEmpty()
            BrowserNormalTabState(address, tab.desktopMode, tab.desktopModeOverride)
        }
        return Triple(addresses, selected - start, BrowserTabOrganization(tabGroups.toList(), window.map { it.placement }))
    }

    override fun onSaveInstanceState(outState:Bundle) {
        super.onSaveInstanceState(outState)
        paneMotion.onSaveInstanceState(outState)
        val (snapshot, selected, organization) = normalTabSnapshot()
        outState.putString("browser.profile_id", activeProfileId)
        outState.putStringArrayList("browser.urls", ArrayList(snapshot.map { it.address }))
        outState.putString("browser.desktop_modes", encodeDesktopFlags(snapshot))
        outState.putString("browser.organization", organization.encode())
        outState.putInt("browser.selected", selected)
    }

    override fun onStop() {
        super.onStop()
        if (profileAvailable && tabs.isNotEmpty()) persistCurrentProfileTabs()
    }

    @Composable private fun BrowserShell() {
        var overview by remember {mutableStateOf(false)}
        var tabTreeEnabled by remember(activeProfileId) { mutableStateOf(false) }
        var tabOverviewLayout by remember(activeProfileId, privateOpen) {
            mutableStateOf(BrowserTabOverviewLayoutPolicy.decode(
                BrowserTabOverviewLayoutPolicy.preferenceKey(activeProfileId, privateOpen)
                    ?.let { runCatching { profileSessionPreferences.getString(it, null) }.getOrNull() },
            ))
        }
        var savedSessionsOpen by remember { mutableStateOf(false) }
        var guideReviewOpen by remember(activeProfileId, privateOpen) { mutableStateOf(false) }
        var selectedGuideIds by remember { mutableStateOf<List<String>?>(null) }
        var guidePages by remember { mutableStateOf<List<BrowserGuideCollectionPolicy.Page>>(emptyList()) }
        var reviewedGuides by remember { mutableStateOf<BrowserGuideCollectionPolicy.Review?>(null) }
        fun closeGuideReview() {
            guideReviewOpen = false
            selectedGuideIds = null
            guidePages = emptyList()
            reviewedGuides = null
        }
        fun refreshGuideReview() {
            val audience = guideAudience()
            val documents = currentGuideDocuments()
            guidePages = guideCollection.availablePages(audience, documents)
            reviewedGuides = selectedGuideIds?.let { guideCollection.review(audience, documents, it) }
        }
        LaunchedEffect(overview, privateOpen, guideReviewOpen, guideCollectionForeground, selectedGuideIds) {
            if (!overview || privateOpen || !guideCollectionForeground) {
                closeGuideReview()
                return@LaunchedEffect
            }
            while (guideReviewOpen) {
                refreshGuideReview()
                delay(1_000L)
            }
        }
        var offlineBatchReview by remember(activeProfileId) { mutableStateOf<List<OfflineBatchPolicy.Entry>?>(null) }
        var offlineBatchResult by remember { mutableStateOf<String?>(null) }
        val offlineScope = rememberCoroutineScope()
        val offlineLibrary = rememberLauncherForActivityResult(remember { OfflinePageRefreshContract() }) { selection ->
            if (selection != null && selection.workspace == activeProfileId && !privateOpen && profileAvailable) {
                offlineScope.launch {
                    val page = withContext(Dispatchers.IO) {
                        runCatching { browserOfflineStore(applicationContext, selection.workspace).list()
                            .firstOrNull { it.id == selection.pageId } }.getOrNull()
                    }
                    val source = OfflinePageVersionPolicy.validatedSourceUrl(page?.sourceUrl)
                    if (activeProfileId != selection.workspace || privateOpen || !profileAvailable) return@launch
                    if (page == null || source == null) {
                        Toast.makeText(this@DownloadBrowserActivity, "Esta cópia não pode mais ser atualizada.", Toast.LENGTH_SHORT).show()
                    } else if (addNormalTab(source)) {
                        offlineRefresh = OfflineRefreshNavigation(selection.workspace, page.id, source, activeTabId, page.isArticle)
                        overview = false
                        val message = if (page.isArticle) "Use Modo de leitura e salve o artigo para guardar uma nova versão."
                            else "Depois que a página carregar, use Salvar para ler offline para guardar uma nova versão."
                        Toast.makeText(this@DownloadBrowserActivity, message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        // Persist normal tabs as they change, not only when Android saves the Activity.
        // Private tabs live in BrowserPrivateScreen and are never part of this snapshot.
        LaunchedEffect(profileAvailable) {
            if (profileAvailable) snapshotFlow { normalTabSnapshot() }.collect { (snapshot, selected, organization) ->
                if (snapshot.isNotEmpty()) profileSessionPreferences.edit()
                    .putString("normal_tabs", JSONArray(snapshot.map { it.address }).toString())
                    .putString("normal_tab_desktop_modes", encodeDesktopFlags(snapshot))
                    .putString("normal_tab_organization", organization.encode())
                    .putInt("normal_tab_selected", selected).apply()
            }
        }
        fun newTab(
            url: String = browserHomeUrl.orEmpty(),
            desktop: Boolean = defaultDesktop,
            desktopOverride: Boolean? = null,
            openerId: String? = null,
        ): Boolean {
            if (!addNormalTab(url, desktop = desktop, desktopOverride = desktopOverride, openerId = openerId)) return false
            overview = false
            return true
        }
        LaunchedEffect(incomingGeneration) {
            overview = false
            savedSessionsOpen = false
            offlineBatchReview = null
            closeGuideReview()
        }
        fun rememberClosed(tab: BrowserTab) {
            val committed = committedNormalTabs.remove(tab.id)
            val hadObservedCredentials = offlineBatchCredentialTabs.remove(tab.id)
            offlineBatchReadyTabs.remove(tab.id)
            invalidateGuideDocument(tab.id)
            if (!tab.home && committed) {
                recentlyClosed.record(
                    tab.url, browserHomeUrl,
                    tab.headers.isNotEmpty() || hadObservedCredentials || hasObservedExportCredential(tab.url),
                    tab.desktopMode, tab.desktopModeOverride,
                )
                canReopenTab = recentlyClosed.hasEntries
            }
        }
        fun closeTabsByIds(closingIds: List<String>, fallbackTabId: String) {
            val closing = tabs.filter { it.id in closingIds && !it.placement.pinned }
            closing.filterNot { it.id == activeTabId }.forEach(::rememberClosed)
            closing.firstOrNull { it.id == activeTabId }?.let(::rememberClosed)
            tabs.removeAll(closing.toSet())
            if (tabs.isEmpty()) newTab()
            else if (tabs.none { it.id == activeTabId }) activeTabId = fallbackTabId.takeIf { id -> tabs.any { it.id == id } } ?: tabs.first().id
        }
        fun closeBatch(plan: BrowserTabBatchPlan) {
            if (privateOpen || !profileAvailable) return
            val snapshot = tabs.map { BrowserTabBatchItem(it.id, it.placement.pinned) }
            val closingIds = BrowserTabBatchPolicy.resolve(plan, snapshot, activeTabId) ?: run {
                Toast.makeText(this@DownloadBrowserActivity,
                    "As guias mudaram. Abra o menu e tente novamente.", Toast.LENGTH_SHORT).show()
                return
            }
            closeTabsByIds(closingIds, plan.anchorId)
        }
        fun closeSelectedBatch(plan: BrowserTabBatchPolicy.MultiClosePlan) {
            if (privateOpen || !profileAvailable || !overview || activeProfileId != plan.profileId) return
            val current = tabs.map { BrowserTabBatchItem(it.id, it.placement.pinned) }
            val ids = BrowserTabBatchPolicy.resolveSelected(
                plan, current, plan.selectedIds.toSet(), activeProfileId, plan.context, privateOpen,
            ) ?: run {
                Toast.makeText(this@DownloadBrowserActivity, "As guias mudaram. Selecione-as novamente.", Toast.LENGTH_SHORT).show()
                return
            }
            closeTabsByIds(ids, activeTabId)
        }
        fun reorderOverview(expected: BrowserTabReorderPolicy.Overview, movingId: String, targetId: String) {
            if (!overview || privateOpen || !profileAvailable || activeProfileId != expected.profileId ||
                (expected.groupId != null && tabGroups.none { it.id == expected.groupId })) return
            val current = tabs.toList()
            if (current.none { it.id == activeTabId }) return
            val currentOverview = BrowserTabReorderPolicy.capture(
                current.map { BrowserTabReorderItem(it.id, it.placement.pinned, it.placement.groupId) },
                activeProfileId, privateMode = privateOpen, query = "", groupFilter = expected.groupId,
            )
            val proposed = BrowserTabReorderPolicy.resolve(expected, currentOverview, movingId, targetId) ?: return
            val byId = current.associateBy { it.id }
            // Avoid transient duplicate or missing IDs in snapshotFlow and the lazy grid.
            // Reuse the original tab objects, including the active tab's state and identity.
            Snapshot.withMutableSnapshot {
                proposed.forEachIndexed { index, id ->
                    val tab = byId.getValue(id)
                    if (tabs[index] !== tab) tabs[index] = tab
                }
            }
        }
        fun reopenLatest() {
            recentlyClosed.reopen(privateOpen) { newTab(it.address, it.desktop, it.desktopOverride) }
            canReopenTab = recentlyClosed.hasEntries
        }
        if (!profileAvailable && activeProfileId != DEFAULT_BROWSER_PROFILE_ID) {
            val label = profileRepository.profile(activeProfileId)?.label ?: "Perfil selecionado"
            BrowserProfileUnavailableScreen(label, profileUnavailableReason) {
                if (profileRepository.select(DEFAULT_BROWSER_PROFILE_ID)) recreate()
            }
            return
        }
        if (privateOpen) {
            BrowserPrivateScreen(
                searchEngine, window,
                activity = this@DownloadBrowserActivity,
                onOpenDownloads = {
                    startReiVexPane(this@DownloadBrowserActivity, Intent(this@DownloadBrowserActivity, DownloadsActivity::class.java))
                },
                onClose = { privateOpen = false },
            )
            return
        }
        offlineBatchResult?.let { result ->
            VexAlertDialog(
                onDismissRequest = { offlineBatchResult = null },
                title = { Text("Páginas offline") },
                text = { Text(result) },
                confirmButton = { TextButton(onClick = { offlineBatchResult = null }) { Text("Fechar") } },
            )
        }
        offlineBatch?.let { run ->
            OfflineBatchScreen(
                run,
                isSessionCurrent = {
                    !privateOpen && profileAvailable && activeProfileId == run.plan.profile &&
                        profileRepository.selectedProfileOrNull()?.id == run.plan.profile &&
                        lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                },
                isTabCurrent = { entry ->
                    OfflineBatchPolicy.stillOpen(run.plan, entry, activeProfileId, eligibleOfflineBatchTabs(entry.tabId))
                },
                bindProfile = { view ->
                    runCatching {
                        val cookieManager = if (run.plan.profile == DEFAULT_BROWSER_PROFILE_ID) CookieManager.getInstance()
                        else {
                            val name = requireNotNull(profileRepository.profile(run.plan.profile)?.webViewName)
                            WebViewCompat.setProfile(view, name)
                            val profile = WebViewCompat.getProfile(view)
                            check(profile.name == name)
                            profile.cookieManager
                        }
                        if (profileSessionPreferences.getBoolean(BrowserThirdPartyCookies.BLOCK_PREF, false)) {
                            cookieManager.setAcceptThirdPartyCookies(view, false)
                            check(!cookieManager.acceptThirdPartyCookies(view))
                        }
                        true
                    }.getOrDefault(false)
                },
                onFinished = { result ->
                    if (offlineBatch === run) {
                        offlineBatch = null
                        offlineBatchResult = result
                    }
                },
            )
            return
        }
        offlineBatchReview?.takeIf { overview }?.let { entries ->
            OfflineBatchReview(entries, onDismiss = { offlineBatchReview = null }) { selected ->
                val plan = OfflineBatchPolicy.confirm(activeProfileId, entries, selected)
                offlineBatchReview = null
                if (plan != null && !privateOpen && profileAvailable && !savingOfflinePage &&
                    profileRepository.selectedProfileOrNull()?.id == plan.profile &&
                    lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                ) offlineBatch = OfflineBatchRun(plan)
            }
        }
        if (overview && guideReviewOpen && guideCollectionForeground && activeProfileId == DEFAULT_BROWSER_PROFILE_ID) {
            BrowserGuideCollectionDialog(
                guidePages,
                reviewedGuides,
                showingResults = selectedGuideIds != null,
                onReview = {
                    selectedGuideIds = it
                    refreshGuideReview()
                },
                onBackToSelection = { selectedGuideIds = null; refreshGuideReview() },
                onClose = ::closeGuideReview,
            )
        }
        if (overview && savedSessionsOpen) {
            var sessions by remember(activeProfileId) {
                mutableStateOf(BrowserSavedSessionCodec.decode(
                    profileSessionPreferences.getString(BrowserSavedSessionPolicy.PREF, null)
                ))
            }
            val pages = tabs.map { tab ->
                BrowserSavedSessionPage(
                    url = tab.url.takeIf { !tab.home && tab.id in committedNormalTabs }.orEmpty(),
                    hasExternalHeaders = tab.headers.isNotEmpty() || tab.id in offlineBatchCredentialTabs ||
                        hasObservedExportCredential(tab.url),
                )
            }
            BrowserSavedSessionsDialog(sessions, pages, tabs.size,
                onChange = { updated ->
                    val encoded = BrowserSavedSessionCodec.encode(updated)
                    if (privateOpen || !profileAvailable || encoded == null) false
                    else {
                        profileSessionPreferences.edit().putString(BrowserSavedSessionPolicy.PREF, encoded).apply()
                        sessions = updated
                        true
                    }
                },
                onRestore = { session ->
                    val plan = BrowserSavedSessionPolicy.previewRestore(session, tabs.size)
                    if (privateOpen || !profileAvailable || session !in sessions || !plan.canRestore) false
                    else {
                        tabs.addAll(plan.addressesToAppend.map { createNormalTab(it) })
                        true
                    }
                },
                onDismiss = { savedSessionsOpen = false },
            )
        }
        if(overview) BrowserTabOverview(tabs.toList(),activeTabId,
            onSelect={activeTabId=it.id;overview=false},
            onClose={tab ->
                val index=tabs.indexOf(tab)
                if (index >= 0 && !tab.placement.pinned) {
                    rememberClosed(tab)
                    tabs.removeAt(index)
                    if(tabs.isEmpty())newTab()
                    else if(activeTabId==tab.id)activeTabId=tabs[(index-1).coerceAtLeast(0).coerceAtMost(tabs.lastIndex)].id
                }
            }, onNew={newTab()}, onBack={overview=false},
            onCloseAll={
                val closing = tabs.filterNot { it.placement.pinned }
                closing.filterNot { it.id == activeTabId }.forEach(::rememberClosed)
                closing.firstOrNull { it.id == activeTabId }?.let(::rememberClosed)
                tabs.removeAll(closing.toSet())
                if (tabs.isEmpty()) newTab()
                else if (tabs.none { it.id == activeTabId }) activeTabId = tabs.first().id
            },
            onReopen=::reopenLatest, canReopen=canReopenTab,
            organizationGroups = tabGroups.toList(),
            onPlacement = { tab, placement -> if (tab in tabs) tab.placement = placement },
            onSaveGroup = { group ->
                val index = tabGroups.indexOfFirst { it.id == group.id }
                if (index >= 0) tabGroups[index] = group
                else if (tabGroups.size < MAX_BROWSER_TAB_GROUPS) tabGroups.add(group)
            },
            onCloseBatch = ::closeBatch,
            profileScope = activeProfileId,
            onCloseSelected = ::closeSelectedBatch,
            onReorder = ::reorderOverview,
            treeEnabled = tabTreeEnabled,
            onToggleTree = { tabTreeEnabled = !tabTreeEnabled },
            overviewLayout = BrowserTabOverviewLayoutPolicy.forSession(tabOverviewLayout, privateOpen),
            onOverviewLayoutChange = { layout ->
                val key = BrowserTabOverviewLayoutPolicy.preferenceKey(activeProfileId, privateOpen)
                if (key != null && profileAvailable) {
                    tabOverviewLayout = layout
                    profileSessionPreferences.edit()
                        .putString(key, BrowserTabOverviewLayoutPolicy.encode(layout))
                        .apply()
                }
            },
            onSavedSessions = { savedSessionsOpen = true },
            onReviewCollectedLinks = if (activeProfileId == DEFAULT_BROWSER_PROFILE_ID && profileAvailable) ({
                if (!privateOpen && overview && guideCollectionForeground) {
                    guideReviewOpen = true
                    refreshGuideReview()
                }
            }) else null,
            onSaveOfflineBatch = {
                if (!privateOpen && profileAvailable && !savingOfflinePage) {
                    offlineBatchReview = eligibleOfflineBatchTabs()
                }
            },
            onDeleteGroup = { group ->
                tabs.filter { it.placement.groupId == group.id }.forEach { it.placement = it.placement.copy(groupId = null) }
                tabGroups.removeAll { it.id == group.id }
            },
        )
        else tabs.firstOrNull {it.id==activeTabId}?.let {tab ->
            key(tab.id, tab.permissionRevision, tab.homeRendererRevision) {
                if (tab.rendererRecoveryRequired) {
                    BackHandler { overview = true }
                    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("O WebView encerrou esta página.")
                        TextButton(onClick = { tab.rendererRecoveryRequired = false }) { Text("Reabrir página") }
                        TextButton(onClick = { overview = true }) { Text("Gerenciador de guias") }
                    }
                } else Browser(tab, onTabs = { overview = true }, onNewTab = { newTab() },
                    onOpenLinkTab = { newTab(it) },
                    onOpenChildTab = { url ->
                        if (!privateOpen && profileAvailable && activeTabId == tab.id) newTab(url, openerId = tab.id)
                    },
                    onDuplicateTab = { url, desktop, override ->
                        if (!privateOpen && profileAvailable && activeTabId == tab.id) {
                            newTab(url, desktop, override, openerId = tab.id)
                        }
                    }, onReopenTab = ::reopenLatest,
                    captureTabPreview = tabOverviewLayout == BrowserTabOverviewLayout.GRID,
                    onSwitchAdjacentTab = { target ->
                        if (!privateOpen && profileAvailable && activeTabId == tab.id &&
                            tabs.any { it.id == target }) activeTabId = target
                    },
                    onOpenOffline = { pageId ->
                        if (profileAvailable && !privateOpen) {
                            offlineLibrary.launch(OfflinePageRefreshContract.Open(activeProfileId, pageId))
                        }
                    })
            }
        }
    }
    private fun eligibleOfflineBatchTabs(tabId: String? = null): List<OfflineBatchPolicy.Entry> =
        OfflineBatchPolicy.eligible(tabs.filter { tabId == null || it.id == tabId }.map { tab ->
            OfflineBatchPolicy.Tab(
                tab.id, tab.title, tab.url,
                committed = !tab.home && tab.id in committedNormalTabs && tab.id in offlineBatchReadyTabs,
                sensitive = tab.headers.isNotEmpty() || tab.id in offlineBatchCredentialTabs ||
                    hasObservedExportCredential(tab.url),
            )
        }, normalProfile = !privateOpen && profileAvailable)

    private fun guideAudience() = BrowserGuideCollectionPolicy.Audience(
        activeProfileId, profileAvailable, privateOpen,
        guideCollectionForeground && !isFinishing && !isDestroyed &&
            profileRepository.selectedProfileOrNull()?.id == activeProfileId,
    )

    private fun currentGuideDocuments(): List<BrowserGuideCollectionPolicy.Scope> {
        if (!guideCollectionForeground || privateOpen || !profileAvailable ||
            activeProfileId != DEFAULT_BROWSER_PROFILE_ID
        ) return emptyList()
        val disabledOrigins = BrowserDetectionRules.clean(
            profileSessionPreferences.getStringSet(BrowserDetectionRules.PREF, emptySet()).orEmpty(),
        )
        return tabs.mapNotNull { tab -> guideDocuments[tab.id]?.takeIf { captured ->
            captured.pageUrl == tab.url && captured.profileId == activeProfileId && !tab.home &&
                tab.id in committedNormalTabs && tab.headers.isEmpty() &&
                BrowserDetectionRules.enabled(captured.pageUrl, disabledOrigins)
        } }
    }

    private fun invalidateGuideDocument(tabId: String) {
        guideDocuments.remove(tabId)
        guideCollection.invalidateTab(tabId)
    }

    private fun clearGuideCollection() {
        guideDocuments.clear()
        guideCollection.clear()
    }

    private fun hasObservedExportCredential(url: String): Boolean =
        mediaRequests[mediaRequestKey(url)]?.second?.keys.orEmpty().any { name ->
            name.equals("Authorization", true) || name.equals("Cookie", true) ||
                name.contains("token", true) || name.equals("X-API-Key", true)
        }

    private data class DetectedExportSelection(
        val request: BrowserReaderRequest,
        val profile: String,
        val candidates: List<DetectedLinkExportCandidate>,
    )

    private data class PendingDetectedExport(
        val selection: DetectedExportSelection,
        val preview: DetectedLinkExportPreview,
        val format: DetectedExportFormat,
    )

    private data class BrowserMediaPackageRequest(
        val review: BrowserMediaPackagePolicy.Review,
        val choices: Map<String, BrowserDownloadChoice>,
        val profile: String,
        val pageEpoch: Int,
        val tabId: String,
        val webView: WebView,
        val filter: BrowserFileFilter,
        val reviewId: String = java.util.UUID.randomUUID().toString(),
        val selectionRevision: Long = 0L,
    )

    private data class BrowserMediaPackageInput(
        val candidate: BrowserMediaPackagePolicy.Candidate,
        val filename: String,
        val evidence: String?,
    )

    private data class BrowserQrCaptureContext(val profileId: String, val tabId: String, val epoch: Int, val viewToken: Any)
    private data class BrowserTabHistorySheetState(
        val profileId: String, val tabId: String, val webView: WebView, val epoch: Int,
        val currentIndex: Int, val currentUrl: String, val direction: BrowserTabHistoryDirection,
        val entries: List<BrowserTabHistoryEntry>,
    )

    private class BrowserMediaPackageContextChanged : IllegalStateException()
    private class BrowserMediaPackageItemUnavailable : IllegalStateException()

    private data class SiteDownloadRequest(
        val consent: BrowserSiteDownloadConsent,
        val source: BrowserMediaOption,
        val title: String,
    )

    @OptIn(ExperimentalLayoutApi::class)
    @Composable private fun Browser(tab:BrowserTab,onTabs:()->Unit,onNewTab:()->Unit,
        onOpenLinkTab:(String)->Unit,onOpenChildTab:(String)->Unit,
        onDuplicateTab:(String, Boolean, Boolean?)->Unit,onReopenTab:()->Unit,
        onSwitchAdjacentTab:(String)->Unit,onOpenOffline:(String?)->Unit,
        captureTabPreview: Boolean) {
        val requested=tab.initialUrl
        val focusManager = LocalFocusManager.current
        val browserActionColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)
        var menu by remember {mutableStateOf(false)}
        var menuSection by remember(tab.id) { mutableStateOf(BrowserApprovedMenuSection.ROOT) }
        var editToolbar by remember(activeProfileId) { mutableStateOf(false) }
        var toolbarLayout by remember(activeProfileId) {
            mutableStateOf(BrowserToolbarCustomization.decode(runCatching {
                profileSessionPreferences.getString(BrowserToolbarCustomization.STORAGE_KEY, null)
            }.getOrNull()))
        }
        var toolbarSwipeEnabled by remember(activeProfileId) {
            mutableStateOf(runCatching { profileSessionPreferences.getBoolean(BROWSER_TOOLBAR_SWIPE_PREF, false) }.getOrDefault(false))
        }
        var addressFocused by remember(tab.id) { mutableStateOf(false) }
        var searchWorkspace by remember(tab.id, activeProfileId) { mutableStateOf<String?>(null) }
        var showRecentlyClosed by remember(tab.id, activeProfileId) { mutableStateOf(false) }
        var showProfileDialog by remember { mutableStateOf(false) }
        var showCredentialVault by remember(activeProfileId, tab.id) { mutableStateOf(false) }
        var showSiteManager by remember(activeProfileId, tab.id) { mutableStateOf(false) }
        var siteManagerOrigin by remember(activeProfileId, tab.id) { mutableStateOf<String?>(null) }
        var siteManagerError by remember(activeProfileId, tab.id) { mutableStateOf<String?>(null) }
        var showManagerCookies by remember(activeProfileId, tab.id) { mutableStateOf(false) }
        var showManagerLinkAuth by remember(activeProfileId, tab.id) { mutableStateOf(false) }
        var siteTransferRuleOrigin by remember(activeProfileId, tab.id) { mutableStateOf<String?>(null) }
        var siteTransferRevision by remember(activeProfileId) { mutableIntStateOf(0) }
        val siteDownloadRules = remember(activeProfileId) { BrowserSiteDownloadRulesStore(applicationContext) }
        LaunchedEffect(siteManagerRequested) {
            if (siteManagerRequested) {
                showSiteManager = !privateOpen && profileAvailable
                siteManagerRequested = false
            }
        }
        LaunchedEffect(profileSettingsRequested) {
            if (profileSettingsRequested) {
                showProfileDialog = true
                profileSettingsRequested = false
            }
        }
        val profileList = remember(profileCatalogRevision) { profileRepository.profiles() }
        val currentProfile = remember(profileCatalogRevision, activeProfileId) {
            profileRepository.profile(activeProfileId) ?: BrowserProfile(DEFAULT_BROWSER_PROFILE_ID, "Padrão")
        }
        val namedProfilesSupported = remember { supportsNamedProfiles() }
        var chooseSearchEngine by remember { mutableStateOf(false) }
        var chooseHome by remember { mutableStateOf(false) }
        var linkActions by remember { mutableStateOf<String?>(null) }
        val mobileUA = remember { BrowserNavigationUxPolicy.mobileUserAgent(WebSettings.getDefaultUserAgent(this)) }
        val desktopUA = remember(mobileUA) { BrowserNavigationUxPolicy.desktopUserAgent(mobileUA) }
        var siteDisplaySelection by remember(tab.id, activeProfileId) { mutableStateOf<String?>(null) }
        var privacyNotice by remember { mutableStateOf(false) }
        var showWebViewDiagnostics by remember { mutableStateOf(false) }
        var popupSettings by remember { mutableStateOf(false) }
        val privateSupported = remember { supportsPrivateBrowser() }
        var mediaPermission by remember { mutableStateOf<BrowserMediaPermission?>(null) }
        var mediaWaiting by remember { mutableStateOf<BrowserMediaPermission?>(null) }
        var mediaRuntimeInFlight by remember { mutableStateOf(false) }
        var committedOrigin by remember { mutableStateOf<String?>(null) }
        var permissionNavigation by remember { mutableLongStateOf(0L) }
        var locationConsent by remember { mutableStateOf<BrowserLocationRequest?>(null) }
        var locationWaiting by remember { mutableStateOf<BrowserLocationRequest?>(null) }
        var locationRuntimeInFlight by remember { mutableStateOf(false) }

        fun finishLocation(pending: BrowserLocationRequest, allow: Boolean) {
            val foreground = web?.isShown == true && !tab.home &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            val verified = BrowserLocationPolicy.trustedOrigin(
                pending.originalOrigin, committedOrigin, web?.url.orEmpty(), foreground,
            )
            pending.finish(allow && BrowserLocationPolicy.canGrant(
                pending.verifiedOrigin, pending.navigation, verified, permissionNavigation, foreground,
            ))
        }
        fun cancelLocation(hiddenByWebView: Boolean = false) {
            val pending = locationConsent ?: locationWaiting
            locationConsent = null
            locationWaiting = null
            if (hiddenByWebView) pending?.hide() else pending?.finish(false)
        }
        val locationRuntimePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            locationRuntimeInFlight = false
            val pending = locationWaiting
            locationWaiting = null
            if (pending != null) finishLocation(pending, granted)
        }
        DisposableEffect(lifecycle) {
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) cancelLocation()
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        fun resolveMediaRequest(allow: Boolean, pending: BrowserMediaPermission) {
            val owner = currentBrowserWebView
            val stillOnPage = owner != null && owner === pending.owner && owner.isShown && !tab.home &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
                pending.navigation == permissionNavigation && committedOrigin == pending.origin &&
                BrowserPrivacyPolicy.secureOrigin(owner.url.orEmpty()) == pending.origin
            pending.finish(allow && stillOnPage)
        }

        fun clearMediaRequests(rendererGone: Boolean = false) {
            val shown = mediaPermission
            val waiting = mediaWaiting
            mediaPermission = null
            mediaWaiting = null
            if (rendererGone) {
                shown?.cancelFromWebView()
                waiting?.cancelFromWebView()
            } else {
                shown?.finish(false)
                waiting?.finish(false)
            }
        }
        val mediaRuntimePermissions = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions(),
        ) {
            mediaRuntimeInFlight = false
            val pending = mediaWaiting
            mediaWaiting = null
            if (pending != null) {
                val allGranted = pending.androidPermissions?.all { permission ->
                    checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
                } == true
                resolveMediaRequest(allGranted, pending)
            }
        }
        var browsingLibrary by remember { mutableStateOf<BrowserLibrarySection?>(null) }
        var showSettings by remember {mutableStateOf(false)}
        var showSiteAdExceptions by remember(activeProfileId) { mutableStateOf(false) }
        var showAppearance by remember {mutableStateOf(false)}
        var showAddressBarPlacement by remember(activeProfileId) { mutableStateOf(false) }
        var showPageFind by remember { mutableStateOf(false) }
        var findQuery by remember { mutableStateOf("") }
        var findActive by remember { mutableIntStateOf(0) }
        var findCount by remember { mutableIntStateOf(0) }
        var findReady by remember { mutableStateOf(false) }
        val findFocus = remember { FocusRequester() }
        fun closePageFind() {
            showPageFind = false
            findQuery = ""
            findReady = false
            focusManager.clearFocus()
        }
        var protectionReady by remember {mutableStateOf(false)}
        var protectionError by remember {mutableStateOf("")}
        var rememberedMode by remember {mutableStateOf(BrowserAdBlock.mode)}
        val siteAdExceptionPreferences = remember(activeProfileId) {
            val name = if (activeProfileId == DEFAULT_BROWSER_PROFILE_ID) BROWSER_NAVIGATION_PREFS
                else "reivex.browser_profile_session.$activeProfileId"
            applicationContext.getSharedPreferences(name, MODE_PRIVATE)
        }
        var siteAdExceptions by remember(activeProfileId) {
            mutableStateOf(BrowserSiteAdExceptionPolicy.canonicalize(
                siteAdExceptionPreferences.getStringSet(BrowserSiteAdExceptionPolicy.PREF, emptySet()).orEmpty(),
            ))
        }
        SideEffect { BrowserAdBlock.updateSiteExceptions(activeProfileId, siteAdExceptions) }
        var address by remember { mutableStateOf(if(tab.home)"" else tab.url) }
        val startPageStore = remember(activeProfileId) { BrowserStartPageStore(applicationContext, activeProfileId) }
        var recents by remember { mutableStateOf(startPageStore.recents()) }
        var favorites by remember { mutableStateOf(startPageStore.favorites()) }
        var backAvailable by remember {mutableStateOf(false)}
        var forwardAvailable by remember {mutableStateOf(false)}
        var restoreScroll by remember {mutableStateOf(!tab.saved.isEmpty)}
        var title by remember { mutableStateOf("") }
        var progress by remember { mutableIntStateOf(0) }
        var manuallyStopped by remember { mutableStateOf(false) }
        var pageLoading by remember { mutableStateOf(false) }
        var mainFrameFailed by remember { mutableStateOf(false) }
        var readerDocument by remember(tab.id) { mutableStateOf<BrowserReaderDocument?>(null) }
        var offlineArticleRequest by remember(tab.id) { mutableStateOf<BrowserReaderRequest?>(null) }
        var mainFrameEpoch by remember(tab.id) { mutableIntStateOf(0) }
        var error by remember { mutableStateOf("") }
        val fullscreen=remember {BrowserFullscreen(this@DownloadBrowserActivity)}
        var splitRequest by remember(tab.id, activeProfileId) { mutableStateOf<BrowserSplitRequest?>(null) }
        var splitAddressPrompt by remember(tab.id, activeProfileId) {
            mutableStateOf<Pair<BrowserSplitSession, Int>?>(null)
        }
        fun closeSplit() {
            splitAddressPrompt = null
            splitRequest = null
        }
        val browserVaultFill = remember(tab.id, activeProfileId) { BrowserVaultFillController(applicationContext) }
        var vaultPending by remember(tab.id, activeProfileId) { mutableStateOf<BrowserVaultFillController.Pending?>(null) }
        var vaultJob by remember(tab.id, activeProfileId) { mutableStateOf<Job?>(null) }
        fun cancelVaultFill() {
            vaultPending?.request?.cancel()
            vaultPending = null
            vaultJob?.cancel()
        }
        var pageCaptureJob by remember(tab.id, activeProfileId) { mutableStateOf<Job?>(null) }
        var pageCaptureRun by remember(tab.id, activeProfileId) { mutableStateOf<BrowserPageCapture?>(null) }
        fun stopPageCapture() {
            pageCaptureRun?.restore()
            pageCaptureJob?.cancel()
        }
        var historySheet by remember(tab.id, activeProfileId) { mutableStateOf<BrowserTabHistorySheetState?>(null) }
        var connectionSheet by remember(tab.id, activeProfileId, privateOpen) { mutableStateOf<BrowserConnectionSheet?>(null) }
        val blockCounter = remember(tab.id, activeProfileId) { BrowserBlockedRequestCounter(maxTrackedTabs = 1) }
        val activeBlockToken = remember(tab.id, activeProfileId) {
            java.util.concurrent.atomic.AtomicReference<BrowserBlockedLoadToken?>(null)
        }
        var blockedRequestSnapshot by remember(tab.id, activeProfileId) { mutableStateOf<Int?>(null) }
        var pageQrRequest by remember(tab.id, activeProfileId) { mutableStateOf<BrowserPageQrRequest?>(null) }
        var pinSiteRequest by remember(tab.id, activeProfileId) { mutableStateOf<BrowserReaderRequest?>(null) }
        var pinSiteInFlight by remember(tab.id) { mutableStateOf(false) }
        var showAutoScroll by remember(tab.id) { mutableStateOf(false) }
        var autoScrollSpeed by remember(tab.id) { mutableIntStateOf(60) }
        var autoScrollPending by remember(tab.id) { mutableStateOf<Int?>(null) }
        var autoScrollRunning by remember(tab.id) { mutableStateOf(false) }
        val autoScroll = remember(tab.id) { BrowserAutoScroll() }
        fun stopAutoScroll(reason: BrowserAutoScroll.StopReason) {
            autoScroll.stop(reason)
            autoScrollPending = null
            autoScrollRunning = false
        }
        var selectedTextPreview by remember(tab.id, activeProfileId) {
            mutableStateOf<Pair<BrowserSelectedTextSearch.RequestStamp, String>?>(null)
        }
        var selectedTextCaptureActive by remember(tab.id) { mutableStateOf(false) }
        val pinSiteSupported = remember { BrowserHomeScreenShortcut.supported(this@DownloadBrowserActivity) }
        val pinExecutor = remember { Dispatchers.IO.asExecutor() }
        val scope = rememberCoroutineScope()
        var detectedExportSelection by remember(tab.id, activeProfileId) { mutableStateOf<DetectedExportSelection?>(null) }
        var pendingDetectedExport by remember(tab.id, activeProfileId) { mutableStateOf<PendingDetectedExport?>(null) }
        fun completeDetectedExport(uri: Uri?, format: DetectedExportFormat) {
            val pending = pendingDetectedExport
            pendingDetectedExport = null
            if (uri?.scheme != "content" || pending == null || pending.format != format ||
                pending.selection.profile != activeProfileId || privateOpen || !profileAvailable ||
                pending.selection.request.tabId != activeTabId ||
                pending.selection.request.pageEpoch != mainFrameEpoch ||
                pending.selection.request.pageUrl != currentBrowserWebView?.url) return
            if (pending.preview.items.any { hasObservedExportCredential(it.url) }) {
                Toast.makeText(this@DownloadBrowserActivity,
                    "A página informou novos links restritos. Revise a seleção de novo.", Toast.LENGTH_SHORT).show()
                return
            }
            scope.launch {
                val message = try {
                    withContext(Dispatchers.IO) {
                        val bytes = when (format) {
                            DetectedExportFormat.TXT -> DetectedLinkExport.txtUtf8(pending.preview)
                            DetectedExportFormat.CSV -> DetectedLinkExport.csvUtf8(pending.preview)
                        }
                        val output = contentResolver.openOutputStream(uri) ?: throw java.io.IOException("Sem acesso ao destino")
                        output.use { it.write(bytes) }
                    }
                    "Links salvos em ${format.name}."
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    "Não foi possível salvar os links neste destino."
                }
                Toast.makeText(this@DownloadBrowserActivity, message, Toast.LENGTH_SHORT).show()
            }
        }
        val detectedTxt = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DetectedExportFormat.TXT.mimeType)) {
            completeDetectedExport(it, DetectedExportFormat.TXT)
        }
        val detectedCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DetectedExportFormat.CSV.mimeType)) {
            completeDetectedExport(it, DetectedExportFormat.CSV)
        }
        var generatedReview by remember(tab.id, activeProfileId, privateOpen) {
            mutableStateOf<Pair<GeneratedBrowserSave, GeneratedDataDownloadPolicy.DecodedFile>?>(null)
        }
        var generatedDestination by remember(tab.id, activeProfileId, privateOpen) {
            mutableStateOf<Pair<GeneratedBrowserSave, GeneratedDataDownloadPolicy.DecodedFile>?>(null)
        }
        var generatedWork by remember(tab.id, activeProfileId, privateOpen) { mutableStateOf(false) }
        fun generatedSaveMatches(request: GeneratedBrowserSave): Boolean =
            !isFinishing && !isDestroyed && !privateOpen && profileAvailable &&
                activeProfileId == DEFAULT_BROWSER_PROFILE_ID && activeTabId == request.tabId &&
                request.tabId == tab.id && !tab.home && request.tabId in committedNormalTabs &&
                !mainFrameFailed && !pageLoading && request.epoch == mainFrameEpoch &&
                currentBrowserWebView === request.webView && request.webView.url == request.page &&
                BrowserPrivacyPolicy.secureOrigin(request.page) != null
        val generatedPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val pending = generatedDestination
            generatedDestination = null
            val uri = result.data?.data
            if (result.resultCode == RESULT_OK && pending != null && uri?.scheme == "content" &&
                generatedSaveMatches(pending.first)) {
                generatedWork = true
                scope.launch {
                    val notice = try {
                        withContext(Dispatchers.IO) {
                            val output = contentResolver.openOutputStream(uri, "wt")
                                ?: throw java.io.IOException("Sem acesso ao destino")
                            output.use { it.write(pending.second.bytes) }
                        }
                        "Arquivo da página salvo."
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        "Não foi possível salvar o arquivo neste destino."
                    } finally {
                        generatedWork = false
                    }
                    Toast.makeText(this@DownloadBrowserActivity, notice, Toast.LENGTH_SHORT).show()
                }
            }
        }
        var pendingEpubArticle by remember(tab.id, activeProfileId) { mutableStateOf<BrowserReaderDocument?>(null) }
        var exportingReaderEpub by remember(tab.id, activeProfileId) { mutableStateOf(false) }
        val epubDestination = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument(BrowserEpubWriter.MIME_TYPE),
        ) { uri ->
            val article = pendingEpubArticle
            pendingEpubArticle = null
            if (uri != null && article != null && !privateOpen && profileAvailable && activeTabId == tab.id) {
                exportingReaderEpub = true
                scope.launch {
                    val notice = try {
                        withContext(Dispatchers.IO) {
                            val output = contentResolver.openOutputStream(uri)
                                ?: throw java.io.IOException("Sem acesso ao destino")
                            BrowserEpubWriter.write(article, output)
                        }
                        "Artigo exportado em EPUB."
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        "Não foi possível exportar. Escolha outro destino e tente de novo."
                    } finally {
                        exportingReaderEpub = false
                    }
                    Toast.makeText(this@DownloadBrowserActivity, notice, Toast.LENGTH_SHORT).show()
                }
            }
        }
        val httpsPrefs = remember(activeProfileId) { BrowserHttpsFirstPrefs(profileSessionPreferences) }
        var httpsFirstEnabled by remember(activeProfileId) { mutableStateOf(httpsPrefs.enabled) }
        var showHttpsSettings by remember(tab.id, activeProfileId) { mutableStateOf(false) }
        val httpsConfirmation = remember(tab.id, activeProfileId) { BrowserHttpsFirstConfirmation() }
        var pendingHttp by remember(httpsConfirmation) { mutableStateOf<BrowserHttpsFirstConfirmation.Pending?>(null) }
        LaunchedEffect(httpsSettingsRequested) {
            if (httpsSettingsRequested) {
                showHttpsSettings = true
                httpsSettingsRequested = false
            }
        }
        DisposableEffect(httpsConfirmation) {
            onDispose { httpsConfirmation.clear() }
        }
        val translationController = remember(tab.id, activeProfileId) {
            BrowserTranslationController(
                context = this@DownloadBrowserActivity,
                scope = scope,
                adapter = AndroidPageTranslationAdapter(),
                evaluate = { view, script -> view.evaluateTranslationScript(script) },
                isCurrent = { request ->
                    BrowserTranslationPolicy.isCurrent(
                        request, activeTabId, activeProfileId, currentBrowserWebView?.url.orEmpty(),
                        mainFrameEpoch, currentBrowserWebView != null && webTabId == tab.id,
                        privateOpen || tab.home, pageLoading || mainFrameFailed,
                    )
                },
                activeWebView = { currentBrowserWebView?.takeIf { webTabId == tab.id } },
            )
        }
        val translationUi = translationController.state
        DisposableEffect(translationController) {
            onDispose { translationController.onExternalContextChanged() }
        }
        androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
            httpsFirstEnabled = httpsPrefs.enabled
            translationController.retryAvailability()
        }
        androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE) {
            stopPageCapture()
            cancelVaultFill()
            stopAutoScroll(BrowserAutoScroll.StopReason.LIFECYCLE_PAUSED)
            pendingHttp = null
            httpsConfirmation.clear()
        }
        LaunchedEffect(translationUi.translated) {
            if (translationUi.translated && translationUi.partial) {
                Toast.makeText(this@DownloadBrowserActivity,
                    "Parte do texto foi traduzida. Alguns trechos não estavam disponíveis.", Toast.LENGTH_SHORT).show()
            }
        }
        fun navigate(approvedHttp: Boolean = false, action: () -> Unit) {
            stopPageCapture()
            cancelVaultFill()
            stopAutoScroll(BrowserAutoScroll.StopReason.DOCUMENT_NAVIGATION)
            historySheet = null
            connectionSheet = null
            pendingHttp = null
            if (!approvedHttp) httpsConfirmation.clear()
            translationController.beforeNavigate()
            committedNormalTabs.remove(tab.id)
            invalidateGuideDocument(tab.id)
            action()
        }
        fun httpsScope(view: WebView) = BrowserHttpsFirstConfirmation.Scope(view, tab.id, activeProfileId, mainFrameEpoch)
        val browserUserAgentBoundary = remember(tab.id, activeProfileId) { BrowserUserAgentBoundary() }
        fun builtInUserAgent(desktop: Boolean): String = if (desktop) desktopUA ?: mobileUA else mobileUA
        fun selectedBrowserAgent(desktop: Boolean): String = browserUserAgentBoundary.forNavigation(
            builtInUserAgent(desktop),
            customBrowserUserAgent.takeIf { profileAvailable && !privateOpen && tab.headers.isEmpty() },
        )
        fun transferAgent(reported: String?): String? =
            browserUserAgentBoundary.forTransfer(reported, builtInUserAgent(tab.desktopMode))
        fun applySiteDisplayPreference(view: WebView, url: String) {
            if (privateOpen) return
            val mode = BrowserSitePreferences.forOrigin(siteDisplayPreferences, url)
            val desktop = BrowserSitePreferences.resolve(mode, defaultDesktop, tab.desktopModeOverride)
            tab.desktopMode = desktop
            val agent = selectedBrowserAgent(desktop)
            // Change the agent only as part of an explicit app navigation. Mutating it
            // in a commit/redirect callback can make WebView restart an in-flight load.
            if (view.settings.userAgentString != agent) {
                if (pageLoading) view.stopLoading()
                view.settings.userAgentString = agent
            }
            if (view.settings.loadWithOverviewMode != desktop) view.settings.loadWithOverviewMode = desktop
        }
        var blockThirdPartyCookies by remember(activeProfileId) {
            mutableStateOf(profileSessionPreferences.getBoolean(BrowserThirdPartyCookies.BLOCK_PREF, false))
        }
        val siteControlPolicy = remember(tab.id, activeProfileId) { BrowserSiteControlPolicy() }
        fun siteControls() = BrowserSiteControlPreferences(siteJavaScriptOrigins, siteImagePreferences, siteThirdPartyCookieOrigins)
        fun siteCookieManager(view: WebView): CookieManager =
            if (activeProfileId == DEFAULT_BROWSER_PROFILE_ID) CookieManager.getInstance()
            else WebViewCompat.getProfile(view).cookieManager
        fun applySiteRestrictions(view: WebView, url: String) {
            siteControlPolicy.forMainFrame(url, profileAvailable && !privateOpen,
                siteControls(), blockThirdPartyCookies)?.restrict(view, siteCookieManager(view))
        }
        fun reloadNormalPage(view: WebView) {
            val url = view.url.orEmpty()
            applySiteRestrictions(view, url)
            if (profileAvailable && !privateOpen && view.settings.javaScriptEnabled)
                browserVaultFill.prepareExplicitLoad(view, url)
            else browserVaultFill.close()
            view.reload()
        }
        fun applySiteTextScale(view: WebView, url: String) {
            if (privateOpen || !profileAvailable || currentBrowserWebView !== view) return
            val scale = BrowserSitePreferences.textScaleForOrigin(siteTextScalePreferences, url, pageTextScale)
            if (view.settings.textZoom != scale) view.settings.textZoom = scale
        }
        fun saveSiteTextScale(origin: String, scale: Int?): Boolean {
            if (privateOpen || !profileAvailable || BrowserPrivacyPolicy.secureOrigin(origin) != origin) return false
            val updated = BrowserSitePreferences.setTextScale(siteTextScalePreferences, origin, scale)
            if (BrowserSitePreferences.explicitTextScale(updated, origin) != scale) return false
            if (updated == siteTextScalePreferences) return true
            siteTextScalePreferences = updated
            profileSessionPreferences.edit().putStringSet(BrowserSitePreferences.TEXT_SCALE_PREF, updated).apply()
            return true
        }
        fun saveSiteControls(origin: String, rules: BrowserSiteControlRules): Boolean {
            if (privateOpen || !profileAvailable || BrowserPrivacyPolicy.secureOrigin(origin) != origin) return false
            val updated = siteControls().set(origin, rules) ?: return false
            profileSessionPreferences.edit()
                .putStringSet(BrowserSitePreferences.IMAGE_PREF, updated.imageOrigins)
                .putStringSet(BrowserSitePreferences.JAVASCRIPT_BLOCK_PREF, updated.javaScriptOrigins)
                .putStringSet(BrowserSitePreferences.THIRD_PARTY_COOKIE_BLOCK_PREF, updated.thirdPartyCookieOrigins)
                .apply()
            siteImagePreferences = updated.imageOrigins
            siteJavaScriptOrigins = updated.javaScriptOrigins
            siteThirdPartyCookieOrigins = updated.thirdPartyCookieOrigins
            return true
        }
        fun loadNormalPage(view: WebView, url: String, headers: Map<String, String> = emptyMap()) {
            val target = BrowserHttpsFirstPolicy.forAppLoad(url, profileAvailable && httpsFirstEnabled, privateOpen)
            applySiteDisplayPreference(view, target)
            applySiteRestrictions(view, target)
            if (profileAvailable && !privateOpen && view.settings.javaScriptEnabled)
                browserVaultFill.prepareExplicitLoad(view, target)
            else browserVaultFill.close()
            if (headers.isEmpty()) view.loadUrl(target) else view.loadUrl(target, headers)
        }
        var showMedia by remember { mutableStateOf(false) }
        var submitting by remember { mutableStateOf(false) }
        var imageGallery by remember(tab.id) { mutableStateOf<BrowserImageCapture.Result?>(null) }
        var imageGalleryRequest by remember(tab.id) { mutableStateOf<BrowserReaderRequest?>(null) }
        var imageGalleryProfile by remember(tab.id) { mutableStateOf<String?>(null) }
        var imageReviewQueue by remember(tab.id) { mutableStateOf<List<BrowserImageCapture.Candidate>>(emptyList()) }
        var imageReviewOffer by remember(tab.id) { mutableStateOf<String?>(null) }
        fun resetImageReview() {
            if (!submitting && imageReviewOffer != null && pendingOffer?.url == imageReviewOffer) pendingOffer = null
            imageGallery = null
            imageGalleryRequest = null
            imageGalleryProfile = null
            imageReviewQueue = emptyList()
            imageReviewOffer = null
        }
        var preparingSiteDownload by remember {mutableStateOf(false)}
        var siteDownloadRequest by remember { mutableStateOf<SiteDownloadRequest?>(null) }
        var sitePromptSeen by remember { mutableStateOf(false) }
        var siteDownloadJob by remember { mutableStateOf<Job?>(null) }
        val downloadStore=remember {DownloadStore(applicationContext)}
        val keyboardVisible=WindowInsets.ime.getBottom(LocalDensity.current)>0
        val notificationPermission=rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) { }
        var candidates by remember { mutableStateOf<List<BrowserDownloadChoice>>(emptyList()) }
        val captureDismissals = remember(tab.id, activeProfileId, privateOpen) { BrowserCaptureDismissals() }
        val dismissalViewIdentity = remember(tab.id, activeProfileId, privateOpen) { Any() }
        var captureDismissalUi by remember(captureDismissals) { mutableStateOf<CaptureDismissalUi?>(null) }
        fun clearCaptureDismissals() {
            captureDismissals.bindScope(null)
            captureDismissalUi = null
        }
        fun isCaptureHidden(page: String, url: String): Boolean {
            val ui = captureDismissalUi ?: return false
            return !privateOpen && ui.profileId == activeProfileId && ui.page.tabId == activeTabId &&
                ui.page.pageEpoch == mainFrameEpoch && ui.page.pageUrl == page &&
                captureDismissals.isHidden(ui.token, url)
        }
        var mediaPackageRequest by remember(tab.id, activeProfileId) { mutableStateOf<BrowserMediaPackageRequest?>(null) }
        var mediaPackageMessage by remember { mutableStateOf<String?>(null) }
        val browserDownloadsEnabled = BrowserProfileDownloadPolicy.forwardingEnabled(activeProfileId, profileAvailable)
        var disabledDetectionOrigins by remember(activeProfileId) {
            mutableStateOf(BrowserDetectionRules.clean(profileSessionPreferences
                .getStringSet(BrowserDetectionRules.PREF, emptySet()).orEmpty()))
        }
        val trackSmartRequests = remember(tab.id) { java.util.concurrent.atomic.AtomicBoolean(false) }
        var applyDetectionScriptRules by remember(tab.id) { mutableStateOf<((Set<String>) -> Unit)?>(null) }
        var showDetectionRules by remember(tab.id) { mutableStateOf(false) }
        fun detectionAllowed(url: String?) = browserDownloadsEnabled && !privateOpen &&
            BrowserDetectionRules.enabled(url, disabledDetectionOrigins)
        var candidateRefreshJob by remember { mutableStateOf<Job?>(null) }
        val observed=remember {ConcurrentHashMap<String,PlayerMediaCandidate>()}
        val sourceOptions=remember { BrowserMediaShelf() }
        val inspectedHls=remember {mutableSetOf<String>()}
        val hlsProbeSlots=remember { Semaphore(2) }
        val hlsJobs=remember {mutableListOf<Job>()}
        val popupViews=remember {mutableListOf<WebView>()}
        val popupCallbacks = remember { mutableMapOf<WebView, Pair<WebView, Runnable>>() }
        fun releasePopup(popup: WebView, rendererGone: Boolean = false) {
            popupCallbacks.remove(popup)?.let { (owner, task) -> owner.removeCallbacks(task) }
            if (rendererGone) destroyExitedBrowserView(popup) else { popup.stopLoading(); popup.destroy() }
        }
        val delayedMediaScans = remember { mutableListOf<Job>() }
        fun cancelDelayedMediaScans() {
            delayedMediaScans.forEach { it.cancel() }
            delayedMediaScans.clear()
        }
        var pageFocus by remember(activeTabId, activeProfileId) { mutableStateOf(false) }
        var pageFocusEpoch by remember(activeTabId, activeProfileId) { mutableIntStateOf(mainFrameEpoch) }
        LaunchedEffect(privateOpen, mainFrameEpoch, error, mainFrameFailed, fullscreen.active) {
            if (BrowserPageFocusPolicy.shouldExit(
                    privateMode = privateOpen,
                    profileChanged = false,
                    navigationStarted = pageFocus && pageFocusEpoch != mainFrameEpoch,
                    pageFailed = error.isNotBlank() || mainFrameFailed,
                    videoFullscreen = fullscreen.active,
                )) pageFocus = false
        }
        var discoveryRequested by remember {mutableStateOf(false)}
        var discoveryGeneration by remember {mutableIntStateOf(0)}
        var discoveringHls by remember {mutableIntStateOf(0)}
        fun rememberMediaRequest(request:WebResourceRequest, allowHeader: (String) -> Boolean) {
            if(!browserDownloadsEnabled || !trackSmartRequests.get() || request.method!="GET" || request.url.scheme !in setOf("http","https"))return
            val forbidden=setOf("host","content-length","transfer-encoding","accept-encoding",
                "range","if-range","connection","keep-alive","upgrade","proxy-authorization",
                "proxy-connection","te","trailer","expect")
            val headers=LinkedHashMap<String,String>()
            var size=0
            val priority=mapOf("referer" to 0,"origin" to 1,"user-agent" to 2,
                "cookie" to 3,"authorization" to 4,"accept" to 5)
            for((key,value) in request.requestHeaders.entries.sortedBy {
                priority[it.key.lowercase(java.util.Locale.ROOT)] ?: 10
            }.map {it.key to it.value}) {
                val lower=key.lowercase(java.util.Locale.ROOT)
                if(key.length !in 1..64 || !key.all {it.isLetterOrDigit()||it=='-'} ||
                    lower in forbidden || !allowHeader(key) ||
                    value.length>4096 || value.any {it=='\r'||it=='\n'})continue
                val addition=key.length+value.length
                if(headers.size>=48 || size+addition>16384)continue
                headers[key]=value;size+=addition
            }
            if(mediaRequests.size>=128)
                mediaRequests.entries.minByOrNull {it.value.first}?.let {mediaRequests.remove(it.key,it.value)}
            mediaRequests[mediaRequestKey(request.url.toString())]=
                android.os.SystemClock.elapsedRealtime() to headers
        }
        fun updateCandidates() {
            if (!detectionAllowed(tab.url)) { candidates = emptyList(); return }
            val now=System.nanoTime()/1_000_000
            val confirmed=observed.values.filter {
                now-it.receivedAt in 0..20000 && PlayerMediaCandidate.eligible(it)
            }
            // Compare size only among players with the same strength of evidence.
            val highest=confirmed.maxOfOrNull(PlayerMediaCandidate::confidence)
            val trusted=confirmed.filter {PlayerMediaCandidate.confidence(it)==highest}
            val largest=trusted.maxOfOrNull {it.area} ?: 0.0
            val main=trusted.filter {it.area>=largest*0.75}
            val visible=sourceOptions.available(now)
            candidates=BrowserMediaResults.combine(main,visible)
        }
        fun refreshCandidates(immediate: Boolean = false) {
            if (immediate) {
                candidateRefreshJob?.cancel()
                candidateRefreshJob = null
                updateCandidates()
            } else if (candidateRefreshJob?.isActive != true) {
                candidateRefreshJob = scope.launch {
                    delay(150)
                    candidateRefreshJob = null
                    updateCandidates()
                }
            }
        }
        fun discoverHls() {
            if(!detectionAllowed(tab.url) || !discoveryRequested)return
            val generation=discoveryGeneration
            sourceOptions.available().filter {it.masterUrl.isBlank() &&
                BrowserHlsDiscovery.isProbeCandidate(it)}.sortedBy {it.url}.forEach { source ->
                val key=source.frame+"::"+source.url
                if(inspectedHls.size>=8 || !inspectedHls.add(key))return@forEach
                discoveringHls++
                hlsJobs+=scope.launch {
                    try {
                        val provided=mediaRequests[mediaRequestKey(source.url)]?.second.orEmpty().toMutableMap()
                        if(provided.keys.none {it.equals("Referer",true)})provided["Referer"]=source.page
                        transferAgent(web?.settings?.userAgentString)?.let { provided["User-Agent"] = it }
                        val cookieProvider=DownloadSessionHeaders.cookieProvider(
                            applicationContext,activeProfileId,browserProfileBound=true,
                        )
                        val headers=DownloadSessionHeaders.resolve(applicationContext,source.url,provided,
                            cookieProvider,browserProfileBound=true)
                        val variants=hlsProbeSlots.withPermit {
                            if (generation != discoveryGeneration || !sourceOptions.contains(source))
                                emptyList()
                            else withTimeoutOrNull(8_000) {
                                BrowserHlsDiscovery.inspect(source,headers,cookieProvider,browserProfileBound=true)
                            }.orEmpty()
                        }
                        if(generation==discoveryGeneration && sourceOptions.contains(source)) {
                            variants.forEach(sourceOptions::record)
                            refreshCandidates()
                        }
                    } catch(c:CancellationException) {throw c}
                    catch(_:Exception) { /* Keep other resolved sources; allow a new toolbar retry. */ }
                    finally {if(generation==discoveryGeneration)discoveringHls--}
                }
            }
        }
        // Candidates are short-lived page observations. Keep the toolbar count
        // in sync while the browser is idle so expired sources do not linger.
        LaunchedEffect(tab.id, tab.url, tab.home, candidates.isNotEmpty()) {
            if (!tab.home && candidates.isNotEmpty()) {
                while (true) {
                    delay(5_000)
                    updateCandidates()
                }
            }
        }
        val darkeningApplied = remember(tab.id) { java.util.concurrent.atomic.AtomicReference<BrowserPageDarkening.Mode?>(null) }
        val adFilterProfileId = activeProfileId
        val adFilterMainPage = remember(tab.id, activeProfileId) {
            java.util.concurrent.atomic.AtomicReference(tab.url)
        }
        val mainRenderer = remember { BrowserRendererLifetime() }
        val cosmeticReplies = remember { BrowserCosmeticReplyLifetime(scope) }
        val browser=remember {
            SelectionSearchWebView(this).apply {
                BrowserPageDarkening.apply(this, pageDarkening)
                darkeningApplied.set(pageDarkening)
                if (activeProfileId != DEFAULT_BROWSER_PROFILE_ID) {
                    val profileName = requireNotNull(profileRepository.profile(activeProfileId)?.webViewName)
                    WebViewCompat.setProfile(this, profileName)
                    check(WebViewCompat.getProfile(this).name == profileName) {
                        "WebView did not attach to the requested browser profile"
                    }
                }
                web=this
                webTabId=tab.id
                try { BrowserAdBlock.install(applicationContext, this, cosmeticReplies) }
                catch(e:Exception) { android.util.Log.w("ReiVexBrowser","Filtro visual indisponível",e) }
                catch(e:LinkageError) { android.util.Log.w("ReiVexBrowser","Filtro visual não suportado",e) }
                if (browserDownloadsEnabled) applyDetectionScriptRules = BrowserMediaCapture.install(
                    this,
                    onMedia = { frame,item ->
                        if(item==null)observed.remove(frame)
                        else if(observed.size<20 || observed.containsKey(frame))observed[frame]=item
                        refreshCandidates()
                    },
                    // A WebMessage is page data and cannot authorize native network activity.
                    onDownload = { source, downloadTitle ->
                        val page = url?.takeIf { validatedBrowserPage(it) != null }
                        if (page != null && isShown && !tab.home && !sitePromptSeen &&
                            pendingOffer == null && !submitting && !preparingSiteDownload) {
                            sitePromptSeen = true
                            fullscreen.hide()
                            siteDownloadRequest = SiteDownloadRequest(
                                BrowserSiteDownloadConsent(page, discoveryGeneration), source, downloadTitle,
                            )
                        }
                    },
                    onOption = { item ->
                        if (item.format != "subtitle" || DownloadAdvancedPreferences(applicationContext)
                                .enabled(AdvancedDownloadFlag.SUBTITLES)) {
                            sourceOptions.record(item)
                            discoverHls()
                            refreshCandidates()
                        }
                    },
                    captureSubtitles = DownloadAdvancedPreferences(applicationContext).enabled(AdvancedDownloadFlag.SUBTITLES),
                    acceptOrigin = { origin -> currentBrowserWebView === this && !tab.home && detectionAllowed(url) && detectionAllowed(origin) },
                )?.also { it(disabledDetectionOrigins) }
                settings.javaScriptEnabled=true; settings.domStorageEnabled=true
                settings.setGeolocationEnabled(true)
                settings.allowFileAccess=false; settings.allowContentAccess=false
                // Respect the mobile viewport without zooming the whole page out when
                // a player/popover temporarily reports wider overflow content.
                settings.useWideViewPort=true; settings.loadWithOverviewMode=tab.desktopMode
                settings.textZoom=pageTextScale
                setFindListener { active, count, done ->
                    if (mainRenderer.canUse(currentBrowserWebView === this@apply) &&
                        showPageFind && findQuery.isNotBlank()
                    ) {
                        findActive = active
                        findCount = count
                        findReady = done
                    }
                }
                settings.setSupportZoom(true);settings.builtInZoomControls=true;settings.displayZoomControls=false
                // Some sites serve a broken embedded-WebView experience when they
                // see Android's `; wv` / `Version/4.0` markers. Keep WebView's
                // current Chromium version, but present it as the ReiVex browser.
                settings.userAgentString = selectedBrowserAgent(tab.desktopMode)
                setOnLongClickListener {
                    // Leave stock selection untouched for text, images, and unknown hit types.
                    // SRC_IMAGE_ANCHOR_TYPE may expose the image URL instead of the anchor, so it is not consumed.
                    val hit = hitTestResult
                    if (hit?.type == WebView.HitTestResult.SRC_ANCHOR_TYPE) {
                        val selected = hit.extra
                        val page = this.url.orEmpty()
                        val request = GeneratedBrowserSave(this, tab.id, page, mainFrameEpoch)
                        if (selected != null && selected.startsWith("data:", ignoreCase = true) &&
                            isShown && hasWindowFocus() && generatedSaveMatches(request)) {
                            if (generatedWork || generatedReview != null || generatedDestination != null)
                                return@setOnLongClickListener true
                            if (selected.length > GeneratedDataDownloadPolicy.MAX_URI_CHARS) {
                                Toast.makeText(this@DownloadBrowserActivity,
                                    "Este arquivo gerado excede o limite de 4 MiB.", Toast.LENGTH_SHORT).show()
                                return@setOnLongClickListener true
                            }
                            generatedWork = true
                            scope.launch {
                                try {
                                    val decoded = withContext(Dispatchers.Default) {
                                        GeneratedDataDownloadPolicy.decode(selected, null, explicitSave = true)
                                    }
                                    if (generatedSaveMatches(request)) generatedReview = request to decoded
                                } catch (_: IllegalArgumentException) {
                                    if (generatedSaveMatches(request)) Toast.makeText(this@DownloadBrowserActivity,
                                        "Arquivo da página inválido, grande demais ou de formato incompatível.",
                                        Toast.LENGTH_LONG).show()
                                } finally {
                                    generatedWork = false
                                }
                            }
                            return@setOnLongClickListener true
                        }
                    }
                    val target = if (hit?.type == WebView.HitTestResult.SRC_ANCHOR_TYPE)
                        BrowserNavigationUxPolicy.linkTarget(hit.extra) else null
                    if (target == null || tab.home || !isShown) false
                    else {
                        linkActions = target
                        true
                    }
                }
                settings.setSupportMultipleWindows(true)
                settings.mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                if (Build.VERSION.SDK_INT >= 26) settings.safeBrowsingEnabled = true
                val profileCookies = if (activeProfileId == DEFAULT_BROWSER_PROFILE_ID)
                    CookieManager.getInstance() else WebViewCompat.getProfile(this).cookieManager
                profileCookies.setAcceptCookie(true)
                profileCookies.setAcceptThirdPartyCookies(this, BrowserThirdPartyCookies.pageAcceptance(blockThirdPartyCookies))
                webViewClient=object: WebViewClient() {
                    override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                        if (!mainRenderer.onGone()) return true
                        cosmeticReplies.close()
                        // Returning false (WebView's default) takes down the app as well.
                        android.util.Log.w("ReiVexBrowser", "WebView principal encerrado: crash=${detail.didCrash()}")
                        if (web === view) { web = null; webTabId = "" }
                        trackSmartRequests.set(false)
                        committedNormalTabs.remove(tab.id)
                        offlineBatchReadyTabs.remove(tab.id)
                        offlineBatchCredentialTabs.remove(tab.id)
                        invalidateGuideDocument(tab.id)
                        // Keep the profile and tab URL. Never restore WebView state from a dead renderer.
                        tab.saved = Bundle()
                        if (tab.home) tab.homeRendererRevision++ else tab.rendererRecoveryRequired = true
                        pageCaptureRun?.discardRenderer()
                        fullscreen.hide(notifyWebView = false)
                        destroyExitedBrowserView(view)
                        return true
                    }

                    override fun shouldInterceptRequest(view: WebView,request: WebResourceRequest): WebResourceResponse? {
                        val load = activeBlockToken.get()
                        if (!request.isForMainFrame && BrowserAdBlock.blocked(
                                request, adFilterMainPage.get(), profileId = adFilterProfileId,
                            )) {
                            blockCounter.record(load, blocked = true)
                            return WebResourceResponse("text/plain", "UTF-8", java.io.ByteArrayInputStream(byteArrayOf()))
                        }
                        rememberMediaRequest(request, browserUserAgentBoundary::acceptsObservedHeader)
                        return null
                    }
                    override fun shouldOverrideUrlLoading(view: WebView,request: WebResourceRequest): Boolean {
                        if (request.url.scheme.equals("magnet", true)) {
                            if (request.isForMainFrame && request.hasGesture() && !BrowserAdBlock.blocked(request, tab.url)) {
                                if (profileAvailable && !privateOpen && currentBrowserWebView === view &&
                                    activeTabId == tab.id && siteDownloadRules.blocksMagnet(activeProfileId, view.url.orEmpty())) {
                                    Toast.makeText(this@DownloadBrowserActivity, "Links magnet bloqueados para este site.", Toast.LENGTH_SHORT).show()
                                    return true
                                }
                                startActivity(Intent(this@DownloadBrowserActivity, TorrentActivity::class.java).apply {
                                    action = Intent.ACTION_VIEW
                                    data = request.url
                                })
                            }
                            return true
                        }
                        if(request.url.scheme !in setOf("http","https")) { return true }
                        if(BrowserAdBlock.blocked(request,tab.url))return true
                        if (request.isForMainFrame && httpsFirstEnabled && profileAvailable && !privateOpen) {
                            if (currentBrowserWebView !== view || activeTabId != tab.id) return true
                            val scope = httpsScope(view)
                            val url = request.url.toString()
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (!httpsConfirmation.consumeCallback(url, request.method, true, scope, now)) {
                                when (val decision = BrowserHttpsFirstPolicy.forWebViewRequest(
                                    url, request.method, true, request.isRedirect, true, false,
                                )) {
                                    is BrowserHttpsFirstPolicy.Decision.UpgradeToHttps -> {
                                        navigate { loadNormalPage(view, decision.url) }
                                        return true
                                    }
                                    is BrowserHttpsFirstPolicy.Decision.ConfirmHttpRedirect -> {
                                        pendingHttp = httpsConfirmation.requestRedirectConfirmation(decision.url, scope, now)
                                        return true
                                    }
                                    BrowserHttpsFirstPolicy.Decision.PassThrough -> Unit
                                }
                            }
                        }
                        if (request.isForMainFrame) {
                            committedNormalTabs.remove(tab.id)
                            if (view === currentBrowserWebView) invalidateGuideDocument(tab.id)
                        }
                        siteControlPolicy.forWebViewRequest(request.url.toString(), request.isForMainFrame,
                            request.method, profileAvailable && !privateOpen, siteControls(), blockThirdPartyCookies)
                            ?.restrict(view, profileCookies)
                        return false
                    }
                    override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                        if (isReload || pageQrRequest?.url != url) pageQrRequest = null
                        if (isReload || url != tab.url) stopPageCapture()
                        if (view === currentBrowserWebView &&
                            (isReload || guideDocuments[tab.id]?.pageUrl?.let { it != url } == true)
                        ) invalidateGuideDocument(tab.id)
                        if (view === currentBrowserWebView &&
                            (isReload || mediaPackageRequest?.review?.page?.let { it != url } == true)
                        ) mediaPackageRequest = null
                        if (view === currentBrowserWebView &&
                            (isReload || captureDismissalUi?.page?.pageUrl?.let { it != url } == true)
                        ) clearCaptureDismissals()
                    }
                    override fun onPageStarted(view: WebView,url: String,favicon: Bitmap?) {
                        cosmeticReplies.onPageStarted()
                        cancelDelayedMediaScans()
                        if (view === currentBrowserWebView) invalidateGuideDocument(tab.id)
                        historySheet = null
                        connectionSheet = null
                        applySiteRestrictions(view, url)
                        if (!privateOpen && committedOrigin != BrowserPrivacyPolicy.secureOrigin(url) &&
                            view.settings.textZoom != pageTextScale) view.settings.textZoom = pageTextScale
                        adFilterMainPage.set(url)
                        offlineBatchCredentialTabs.remove(tab.id)
                        offlineBatchReadyTabs.remove(tab.id)
                        pageQrRequest = null
                        siteDisplaySelection = null
                        blockedRequestSnapshot = null
                        detectedExportSelection = null
                        pendingDetectedExport = null
                        val normalLoad = !privateOpen && profileAvailable && activeTabId == tab.id &&
                            (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true))
                        blockCounter.activate(tab.id.takeIf { normalLoad })
                        activeBlockToken.set(blockCounter.beginLoad(tab.id.takeIf { normalLoad }))
                        trackSmartRequests.set(detectionAllowed(url))
                        generatedReview = null
                        generatedDestination = null
                        clearCaptureDismissals()
                        mainFrameEpoch++
                        stopPageCapture()
                        cancelVaultFill()
                        pendingHttp = null
                        httpsConfirmation.onPageStarted(url, httpsScope(view), android.os.SystemClock.elapsedRealtime())
                        translationController.onMainFrameNavigation()
                        readerDocument = null
                        resetImageReview()
                        committedNormalTabs.remove(tab.id)
                        mainFrameFailed = false
                        if (showPageFind) closePageFind()
                        siteDownloadRequest = null
                        sitePromptSeen = false
                        siteDownloadJob?.cancel()
                        siteDownloadJob = null
                        preparingSiteDownload = false
                        linkActions = null
                        permissionNavigation++
                        committedOrigin = null
                        cancelLocation()
                        clearMediaRequests()
                        discoveryGeneration++;discoveryRequested=false
                        hlsJobs.forEach {it.cancel()};hlsJobs.clear();inspectedHls.clear();discoveringHls=0
                        manuallyStopped=false
                        pageLoading=true
                        progress=1
                        if(!tab.home)address=url
                        if (BrowserAdBlock.host(tab.url) != BrowserAdBlock.host(url)) tab.favicon = null
                        tab.url=url;observed.clear();sourceOptions.clear();mediaRequests.clear();error=""
                        showMedia=false;candidates=emptyList()
                    }
                    override fun onPageCommitVisible(view: WebView, url: String) {
                        if (view.url == url) {
                            applySiteRestrictions(view, url)
                            if (!mainFrameFailed && !manuallyStopped) applySiteTextScale(view, url)
                            trackSmartRequests.set(detectionAllowed(url) && !tab.home)
                            committedOrigin = BrowserPrivacyPolicy.secureOrigin(url)
                            if (!mainFrameFailed && !manuallyStopped) {
                                committedNormalTabs.add(tab.id)
                                if (view === currentBrowserWebView && activeProfileId == DEFAULT_BROWSER_PROFILE_ID &&
                                    !tab.home && tab.headers.isEmpty() && committedOrigin != null
                                ) {
                                    guideDocuments[tab.id] = BrowserGuideCollectionPolicy.Scope(
                                        activeProfileId, tab.id, url, BrowserGuideCollectionPolicy.DocumentToken(),
                                    )
                                }
                            }
                        }
                    }
                    override fun onPageFinished(view: WebView,url: String) {
                        if (manuallyStopped || url != view.url) return
                        pageLoading=false
                        if(!tab.home)address=url
                        progress=100
                        tab.url=url;title=view.title.orEmpty();tab.title=title.ifBlank {BrowserAdBlock.host(url)}
                        if (!tab.home && error.isBlank()) {
                            startPageStore.recordVisit(url, tab.title)
                            recents = startPageStore.recents()
                        }
                        backAvailable=view.canGoBack();forwardAvailable=view.canGoForward()
                        if(restoreScroll) {restoreScroll=false;view.post {view.scrollTo(tab.scrollX,tab.scrollY)}}
                    }
                    override fun onReceivedError(view:WebView,request:WebResourceRequest,failure:WebResourceError) {
                        if (request.isForMainFrame) {
                            historySheet = null
                            connectionSheet = null
                            mainFrameFailed = true
                            committedNormalTabs.remove(tab.id)
                            if (view === currentBrowserWebView) invalidateGuideDocument(tab.id)
                            if (!manuallyStopped) {pageLoading=false;progress=100;error="Não foi possível carregar a página: "+failure.description}
                        }
                    }
                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                        if (request.isForMainFrame) {
                            historySheet = null
                            connectionSheet = null
                            mainFrameFailed = true
                            committedNormalTabs.remove(tab.id)
                            if (view === currentBrowserWebView) invalidateGuideDocument(tab.id)
                        }
                    }

                }
                webChromeClient=object: WebChromeClient() {
                    override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                        val foreground = this@apply.isShown && !tab.home &&
                            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
                        val verified = BrowserLocationPolicy.trustedOrigin(origin, committedOrigin, this@apply.url.orEmpty(), foreground)
                        if (verified == null || locationConsent != null || locationRuntimeInFlight ||
                            mediaPermission != null || mediaRuntimeInFlight) {
                            callback.invoke(origin, false, false)
                            return
                        }
                        locationConsent = BrowserLocationRequest(origin, verified, permissionNavigation, callback)
                    }
                    override fun onGeolocationPermissionsHidePrompt() { cancelLocation(hiddenByWebView = true) }

                    override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                        // This WebView callback does not identify the initiating origin/frame.
                        // A displayed HTTPS URL alone cannot authorize passing a file to that caller.
                        callback.onReceiveValue(null)
                        return true
                    }
                    override fun onPermissionRequest(request: PermissionRequest) {
                        val origin = BrowserPrivacyPolicy.secureOrigin(request.origin.toString())
                        val top = BrowserPrivacyPolicy.secureOrigin(this@apply.url.orEmpty())
                        if (origin == null || origin != committedOrigin || origin != top || !this@apply.isShown ||
                            mediaPermission != null || mediaRuntimeInFlight ||
                            locationConsent != null || locationRuntimeInFlight) {
                            request.deny()
                            return
                        }
                        val pending = BrowserMediaPermission(request, this@apply, origin, permissionNavigation)
                        if (pending.androidPermissions == null) pending.finish(false) else mediaPermission = pending
                    }
                    override fun onPermissionRequestCanceled(request: PermissionRequest) {
                        mediaPermission?.takeIf { it.request === request }?.let {
                            mediaPermission = null
                            it.cancelFromWebView()
                        }
                        mediaWaiting?.takeIf { it.request === request }?.let {
                            mediaWaiting = null
                            it.cancelFromWebView()
                        }
                    }
                    override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
                        if (!tab.home && icon != null) {
                            val pageUrl = view.url.orEmpty()
                            if (pageUrl != tab.url) return
                            tab.favicon = Bitmap.createScaledBitmap(icon, 24, 24, true)
                            scope.launch(Dispatchers.IO) {
                                startPageStore.saveFavicon(pageUrl, icon)
                            }
                        }
                    }
                    override fun onShowCustomView(view: android.view.View, callback: CustomViewCallback) {
                        if (mainRenderer.gone) return
                        if (currentBrowserWebView !== this@apply || !this@apply.isAttachedToWindow) {
                            callback.onCustomViewHidden()
                            return
                        }
                        fullscreen.show(view, callback)
                    }
                    override fun onHideCustomView() {fullscreen.hide()}
                    override fun onProgressChanged(view: WebView,n: Int) { if (!manuallyStopped) progress=n }
                    // Open a requested new window within this browser instead of silently dropping download links.
                    override fun onCreateWindow(view: WebView,isDialog: Boolean,isUserGesture: Boolean,resultMsg: android.os.Message): Boolean {
                        if (!isUserGesture) return false
                        val sourcePage = view.url.orEmpty()
                        val popup=WebView(this@DownloadBrowserActivity)
                        if (activeProfileId != DEFAULT_BROWSER_PROFILE_ID) {
                            val profileName = profileRepository.profile(activeProfileId)?.webViewName
                            val attached = profileName != null && runCatching {
                                WebViewCompat.setProfile(popup, profileName)
                                WebViewCompat.getProfile(popup).name == profileName
                            }.getOrDefault(false)
                            if (!attached) {
                                releasePopup(popup)
                                return false
                            }
                            val popupCookies = WebViewCompat.getProfile(popup).cookieManager
                            popupCookies.setAcceptCookie(true)
                        }
                        val namedProfile = activeProfileId != DEFAULT_BROWSER_PROFILE_ID
                        val cookiePolicyApplied = runCatching {
                            siteControlPolicy.popupCookieAcceptance(blockThirdPartyCookies, namedProfile)?.let { accept ->
                                val cookieManager = if (namedProfile) WebViewCompat.getProfile(popup).cookieManager
                                    else CookieManager.getInstance()
                                cookieManager.setAcceptThirdPartyCookies(popup, accept)
                                check(cookieManager.acceptThirdPartyCookies(popup) == accept)
                            }
                        }.isSuccess
                        if (!cookiePolicyApplied) {
                            releasePopup(popup)
                            return false
                        }
                        popupViews.add(popup)
                        fun closePopup() {
                            if (popupViews.remove(popup)) releasePopup(popup)
                        }
                        val closeTimer = Runnable { closePopup() }
                        popupCallbacks[popup] = view to closeTimer
                        view.postDelayed(closeTimer, 5000)
                        popup.webChromeClient=object:WebChromeClient() {
                            override fun onCloseWindow(window:WebView) {closePopup()}
                        }
                        popup.settings.javaScriptEnabled=true
                        popup.settings.domStorageEnabled=true
                        popup.settings.allowFileAccess=false;popup.settings.allowContentAccess=false
                        popup.settings.mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        if (Build.VERSION.SDK_INT >= 26) popup.settings.safeBrowsingEnabled = true
                        popup.webViewClient=object: WebViewClient() {
                            override fun onRenderProcessGone(v: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                                if (popupViews.remove(v)) {
                                    android.util.Log.w("ReiVexBrowser", "WebView auxiliar encerrado: crash=${detail.didCrash()}")
                                    releasePopup(v, rendererGone = true)
                                }
                                return true
                            }

                            override fun shouldInterceptRequest(v:WebView,r:WebResourceRequest):WebResourceResponse? =
                                if(BrowserAdBlock.blocked(r,tab.url,profileId=adFilterProfileId))
                                    WebResourceResponse("text/plain","UTF-8",java.io.ByteArrayInputStream(byteArrayOf())) else null
                            override fun shouldOverrideUrlLoading(v: WebView,r: WebResourceRequest): Boolean {
                                if(r.url.toString()=="about:blank")return false
                                val target=r.url.toString()
                                val sourceOrigin = BrowserPrivacyPolicy.secureOrigin(sourcePage)
                                val permitted = mayOpenBrowserPopup(
                                    sourcePage, view.url, target,
                                    blocked = BrowserAdBlock.blocked(target, page=sourcePage,
                                        type=io.github.edsuns.adblockclient.ResourceType.POPUP),
                                    related = BrowserAdBlock.related(sourcePage,target),
                                    verified = BrowserVerificationPolicy.isVerificationResource(target,sourcePage),
                                    allowed = sourceOrigin != null && sourceOrigin in popupSites &&
                                        BrowserPrivacyPolicy.secureOrigin(target) != null,
                                )
                                if (permitted) navigate {
                                    applySiteDisplayPreference(view, target)
                                    applySiteRestrictions(view, target)
                                    view.loadUrl(target, browserPopupHeaders(sourcePage, target))
                                }
                                closePopup(); return true
                            }
                        }
                        popup.setDownloadListener { url,ua,cd,mime,length ->
                            if(view.url==sourcePage && !BrowserAdBlock.blocked(url,page=sourcePage,
                                type=io.github.edsuns.adblockclient.ResourceType.POPUP)) {
                                offer(url,ua,cd,mime,title,sourcePage,browserLength=length.takeIf{it>0},responseObserved=true)
                            }
                            closePopup()
                        }
                        (resultMsg.obj as WebView.WebViewTransport).webView=popup; resultMsg.sendToTarget(); return true
                    }
                }
                setDownloadListener { url,ua,cd,mime,length ->
                    if (url == tab.url || tab.id !in committedNormalTabs) {
                        mainFrameFailed = true
                        committedNormalTabs.remove(tab.id)
                    }
                    offer(url,transferAgent(ua),cd,mime,title,this.url.orEmpty(),browserLength=length.takeIf{it>0},responseObserved=true)
                }
            }
        }
        // AndroidX has one ServiceWorkerClient per process. Bind it only while
        // this view owns the foreground and never clear a more recent binding.
        DisposableEffect(browser, lifecycle, browserDownloadsEnabled) {
            val token = Any()
            val controller = if (
                browserDownloadsEnabled &&
                WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)
            ) ServiceWorkerControllerCompat.getInstance() else null
            val client = object : ServiceWorkerClientCompat() {
                override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
                    if (browserServiceWorkerOwner.get() === token && !splitUsedServiceWorkers.get()) {
                        rememberMediaRequest(request, BrowserCustomUserAgent::acceptsServiceWorkerHeader)
                    }
                    return null
                }
            }
            fun bind() {
                if (controller == null || mainRenderer.gone || currentBrowserWebView !== browser) return
                browserServiceWorkerOwner.set(token)
                try {
                    controller.setServiceWorkerClient(client)
                } catch (failure: RuntimeException) {
                    browserServiceWorkerOwner.compareAndSet(token, null)
                    android.util.Log.w("ReiVexBrowser", "Observação de Service Workers indisponível.", failure)
                }
            }
            fun unbind() {
                if (controller != null && browserServiceWorkerOwner.compareAndSet(token, null)) {
                    try {
                        controller.setServiceWorkerClient(null)
                    } catch (failure: RuntimeException) {
                        android.util.Log.w("ReiVexBrowser", "Não foi possível remover a observação de Service Workers.", failure)
                    }
                }
            }
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                when (event) {
                    androidx.lifecycle.Lifecycle.Event.ON_RESUME -> bind()
                    androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> unbind()
                    else -> Unit
                }
            }
            if (controller != null) lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                unbind()
            }
        }
        var qrCaptureContext by remember(tab.id, activeProfileId) { mutableStateOf<BrowserQrCaptureContext?>(null) }
        var pendingQrAddress by remember(tab.id, activeProfileId) { mutableStateOf<String?>(null) }
        var pendingQrContext by remember(tab.id, activeProfileId) { mutableStateOf<BrowserQrCaptureContext?>(null) }
        var qrReaderMessage by remember(tab.id, activeProfileId) { mutableStateOf<String?>(null) }
        var qrDecoding by remember(tab.id, activeProfileId) { mutableStateOf(false) }
        fun qrRequestMatches(request: BrowserQrCaptureContext): Boolean =
            !isFinishing && !isDestroyed && !privateOpen && profileAvailable &&
                request.profileId == activeProfileId && request.tabId == activeTabId &&
                request.epoch == mainFrameEpoch && request.viewToken === browser && currentBrowserWebView === browser
        val qrPreviewLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
            val requested = qrCaptureContext
            qrCaptureContext = null
            if (bitmap == null) return@rememberLauncherForActivityResult
            if (requested == null || !qrRequestMatches(requested)) {
                bitmap.recycle()
                return@rememberLauncherForActivityResult
            }
            qrDecoding = true
            scope.launch {
                val text = try {
                    withContext(Dispatchers.Default) { BrowserQrReaderPolicy.decodeQr(bitmap) }
                } finally {
                    qrDecoding = false
                }
                if (!qrRequestMatches(requested)) return@launch
                val address = BrowserQrReaderPolicy.webAddress(text)
                if (address == null) qrReaderMessage = "Não foi possível reconhecer um endereço web compatível neste QR code."
                else {
                    pendingQrContext = requested
                    pendingQrAddress = address
                }
            }.invokeOnCompletion {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
        fun startQrReader() {
            val requested = BrowserQrCaptureContext(activeProfileId, tab.id, mainFrameEpoch, browser)
            if (!qrRequestMatches(requested) || qrCaptureContext != null || qrDecoding) return
            qrReaderMessage = null
            pendingQrAddress = null
            pendingQrContext = null
            qrCaptureContext = requested
            try {
                qrPreviewLauncher.launch(null)
            } catch (_: Exception) {
                qrCaptureContext = null
                qrReaderMessage = "Não foi possível abrir a câmera para ler o QR code."
            }
        }
        LaunchedEffect(tab.id, activeProfileId, mainFrameEpoch, browser) {
            if (pendingQrContext?.let(::qrRequestMatches) != true) {
                pendingQrAddress = null
                pendingQrContext = null
            }
        }
        pendingQrAddress?.takeIf { pendingQrContext?.let(::qrRequestMatches) == true }?.let { address ->
            VexAlertDialog(
                onDismissRequest = { pendingQrAddress = null; pendingQrContext = null },
                title = { Text("Abrir endereço do QR code?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(BrowserQrReaderPolicy.origin(address).orEmpty(), style = MaterialTheme.typography.bodyMedium)
                        Text(address, maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        if (BrowserQrReaderPolicy.origin(address)?.startsWith("http://") == true) {
                            Text("O código aponta para um endereço HTTP, sem criptografia.")
                        }
                        Text("O endereço só será aberto depois da sua confirmação.")
                    }
                },
                confirmButton = { TextButton(onClick = {
                    pendingQrAddress = null
                    val pending = pendingQrContext
                    pendingQrContext = null
                    if (pending != null && qrRequestMatches(pending)) onOpenLinkTab(address)
                }) { Text("Abrir") } },
                dismissButton = { TextButton(onClick = { pendingQrAddress = null; pendingQrContext = null }) { Text("Cancelar") } },
            )
        }
        qrReaderMessage?.let { message ->
            VexAlertDialog(onDismissRequest = { qrReaderMessage = null }, title = { Text("Leitor de QR code") },
                text = { Text(message) }, confirmButton = { TextButton(onClick = { qrReaderMessage = null }) { Text("Fechar") } })
        }
        LaunchedEffect(browser, pageDarkening) {
            if (darkeningApplied.get() != pageDarkening && currentBrowserWebView === browser && !privateOpen) {
                BrowserPageDarkening.apply(browser, pageDarkening)
                darkeningApplied.set(pageDarkening)
            }
        }
        LaunchedEffect(tab.id) {
            // Preferences and filter preparation are independent: neither failure may
            // prevent a tab from loading. The WebView always stays usable.
            try {
                val preferences=ReiVexPreferences(applicationContext)
                BrowserAdBlock.mode=withContext(Dispatchers.IO) {
                    preferences.getPreference("browser.ad_mode","balanced")
                }
            } catch(c:CancellationException) {throw c}
            catch(e:Exception) {android.util.Log.w("ReiVexBrowser","Não foi possível ler o modo de proteção",e)}
            rememberedMode=BrowserAdBlock.mode
            try {
                if(BrowserAdBlock.mode!="off")BrowserAdBlock.prepare(applicationContext)
                protectionError=""
            } catch(c:CancellationException) {throw c}
            catch(e:Exception) {
                protectionError="Bloqueador indisponível. A navegação continua."
                android.util.Log.e("ReiVexBrowser","Falha na inicialização dos filtros",e)
            } catch(e:LinkageError) {
                protectionError="Bloqueador indisponível. A navegação continua."
                android.util.Log.e("ReiVexBrowser","Biblioteca nativa do bloqueador indisponível",e)
            }
            if (mainRenderer.gone || web !== browser) return@LaunchedEffect
            protectionReady=true
            if (tab.saved.isEmpty || runCatching {
                    applySiteDisplayPreference(browser, tab.url)
                    applySiteRestrictions(browser, tab.url)
                    browser.restoreState(tab.saved)
                }.getOrNull() == null) {
                if(!tab.home && tab.url.isNotBlank()) {
                    val destination=validatedBrowserPage(tab.url)
                    if(destination!=null) {tab.home=false;navigate { loadNormalPage(browser, destination) }}
                    else error="Endereço inválido"
                }
            }
        }
        fun stepPageFind(forward: Boolean) {
            if (mainRenderer.canUse(currentBrowserWebView === browser) &&
                showPageFind && findReady && findCount > 0
            ) browser.findNext(forward)
        }
        LaunchedEffect(browser,showPageFind,findQuery) {
            if (!mainRenderer.canUse(currentBrowserWebView === browser)) return@LaunchedEffect
            browser.clearMatches()
            findActive = 0
            findCount = 0
            findReady = false
            val query = findQuery.trim()
            if (showPageFind && query.isNotEmpty()) {
                delay(180)
                if (mainRenderer.canUse(currentBrowserWebView === browser) &&
                    showPageFind && findQuery.trim() == query
                ) browser.findAllAsync(query)
            }
        }
        LaunchedEffect(browser, pageTextScale, pageLoading, committedOrigin) {
            if (!mainRenderer.canUse(web === browser)) return@LaunchedEffect
            if (privateOpen) {
                if (browser.settings.textZoom != pageTextScale) browser.settings.textZoom = pageTextScale
            } else if (!pageLoading && tab.id in committedNormalTabs &&
                committedOrigin == BrowserPrivacyPolicy.secureOrigin(browser.url.orEmpty())) {
                applySiteTextScale(browser, browser.url.orEmpty())
            }
        }
        LaunchedEffect(showSettings) {
            if(!showSettings && rememberedMode!=BrowserAdBlock.mode) {
                rememberedMode=BrowserAdBlock.mode
                try {
                    if(BrowserAdBlock.mode!="off")BrowserAdBlock.prepare(applicationContext)
                    protectionError=""
                } catch(c:CancellationException) {throw c}
                catch(e:Exception) {
                    protectionError="Bloqueador indisponível. A navegação continua."
                    android.util.Log.e("ReiVexBrowser","Falha ao alternar modo de filtros",e)
                } catch(e:LinkageError) {
                    protectionError="Bloqueador indisponível. A navegação continua."
                    android.util.Log.e("ReiVexBrowser","Biblioteca nativa do bloqueador indisponível",e)
                }
                if (mainRenderer.gone || web !== browser) return@LaunchedEffect
                protectionReady=true
                if(!tab.home && browser.url!=null) navigate {
                    applySiteDisplayPreference(browser, browser.url.orEmpty())
                    reloadNormalPage(browser)
                }
            }
        }
        DisposableEffect(browser) {onDispose {
            cosmeticReplies.close()
            candidateRefreshJob?.cancel()
            cancelDelayedMediaScans()
            hlsJobs.forEach { it.cancel() }
            hlsJobs.clear()
            discoveryGeneration++
            clearCaptureDismissals()
            val originalScroll = if (mainRenderer.gone) null else pageCaptureRun?.originalScrollForTab(tab.url)
            if (mainRenderer.gone) pageCaptureJob?.cancel() else stopPageCapture()
            cancelVaultFill()
            browserVaultFill.close()
            browser.requestSelectedTextSearch = null
            browser.onUserTouchStart = null
            stopAutoScroll(BrowserAutoScroll.StopReason.DISPOSED)
            activeBlockToken.set(null)
            blockCounter.forgetTab(tab.id)
            cancelLocation(hiddenByWebView = mainRenderer.gone)
            clearMediaRequests(rendererGone = mainRenderer.gone)
            if (!mainRenderer.gone) {
                fullscreen.hide()
                // A same-document URL change can be newer than the tracked page.
                if (browser.url?.let { it != tab.url } == true) committedNormalTabs.remove(tab.id)
                if (!tab.home && !pageLoading && !mainFrameFailed && !manuallyStopped &&
                    browser.url == tab.url && tab.id in committedNormalTabs
                ) offlineBatchReadyTabs.add(tab.id)
                else offlineBatchReadyTabs.remove(tab.id)
                if (hasObservedExportCredential(tab.url)) offlineBatchCredentialTabs.add(tab.id)
                if (tab.home || tab.id !in committedNormalTabs || pageLoading || mainFrameFailed || manuallyStopped ||
                    browser.url != tab.url || hasObservedExportCredential(tab.url)
                ) invalidateGuideDocument(tab.id)
                tab.saved=Bundle();browser.saveState(tab.saved)
                tab.scrollX = originalScroll?.first ?: browser.scrollX
                tab.scrollY = originalScroll?.second ?: browser.scrollY
                browser.onPause();browser.stopLoading()
                (browser.parent as? android.view.ViewGroup)?.removeView(browser)
                browser.destroy()
            }
            popupViews.toList().forEach { releasePopup(it) }; popupViews.clear()
            if (web === browser) { web=null; webTabId="" }
            trackSmartRequests.set(false)
            mediaRequests.clear();sourceOptions.clear();pendingOffer=null
        }}
        fun confirmSiteDownload(request: SiteDownloadRequest) {
            if (!browserDownloadsEnabled) {
                error = "Captura, consulta e encaminhamento de downloads ficam desativados em perfis nomeados."
                return
            }
            fun current(): Boolean = detectionAllowed(browser.url) && request.consent.stillOnPage(
                browser.url, discoveryGeneration, !tab.home && browser.isShown &&
                    lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED),
            )
            if (!current() || pendingOffer != null || submitting || preparingSiteDownload) return
            preparingSiteDownload = true
            siteDownloadJob = scope.launch {
                try {
                    if (!current()) return@launch
                    val source = request.source
                    // Prefer variants the normal WebView already saw; no extra request for these.
                    val captured = sourceOptions.available().firstOrNull {
                        it.frame == source.frame && it.masterUrl == source.url && it.quality == source.quality
                    }
                    val selected = captured ?: run {
                        val provided = mediaRequests[mediaRequestKey(source.url)]?.second.orEmpty().toMutableMap()
                        if (provided.keys.none { it.equals("Referer", true) }) provided["Referer"] = source.page
                        transferAgent(browser.settings.userAgentString)?.let { provided["User-Agent"] = it }
                        val cookieProvider=DownloadSessionHeaders.cookieProvider(
                            applicationContext,activeProfileId,browserProfileBound=true,
                        )
                        val headers = DownloadSessionHeaders.resolve(applicationContext, source.url, provided,
                            cookieProvider,browserProfileBound=true)
                        withTimeoutOrNull(8000) { BrowserHlsDiscovery.inspect(source, headers,
                            cookieProvider,browserProfileBound=true) }
                            .orEmpty().firstOrNull { it.quality == source.quality }
                    }
                    if (!current() || pendingOffer != null) return@launch
                    // Separate-audio variant: enqueue its master so the
                    // audio rendition is muxed in, never the silent variant.
                    if (selected != null) offer(
                        if (selected.separateAudio && selected.masterUrl.isNotBlank()) selected.masterUrl
                        else selected.url,
                        transferAgent(browser.settings.userAgentString), null,
                        "application/vnd.apple.mpegurl", request.title.ifBlank { title }, source.page)
                    else {
                        error = "Não foi possível consultar essa qualidade. Tente novamente pelo botão de download."
                        discoveryRequested = true
                        discoverHls()
                        updateCandidates()
                        showMedia = true
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (current()) error = "Não foi possível preparar o download. Tente novamente."
                } finally {
                    if (request.consent.navigation == discoveryGeneration) preparingSiteDownload = false
                }
            }
        }
        var collectingGuideLinks by remember(tab.id) { mutableStateOf(false) }
        fun activeGuideDocument(): BrowserGuideCollectionPolicy.Scope? {
            val page = browser.url.orEmpty()
            if (!guideCollectionForeground || privateOpen || !profileAvailable ||
                activeProfileId != DEFAULT_BROWSER_PROFILE_ID || tab.home || pageLoading || mainFrameFailed ||
                manuallyStopped || error.isNotBlank() || tab.id !in committedNormalTabs ||
                currentBrowserWebView !== browser || !browser.isShown || tab.url != page ||
                committedOrigin == null || committedOrigin != BrowserPrivacyPolicy.secureOrigin(page) ||
                splitRequest != null || fullscreen.active || showMedia || mediaPackageRequest != null ||
                tab.headers.isNotEmpty() || hasObservedExportCredential(page) ||
                !detectionAllowed(page) || !browser.settings.javaScriptEnabled
            ) return null
            return guideDocuments[tab.id]?.takeIf {
                it.pageUrl == page && guideCollection.supportsDocument(it)
            }
        }

        fun collectCurrentGuideLinks() {
            if (collectingGuideLinks) return
            val active = activeGuideDocument() ?: return
            val binding = guideCollection.begin(guideAudience(), active, userGesture = true) ?: return
            val pager = BrowserPackageLinkPaging()
            val epoch = mainFrameEpoch
            val context = BrowserPackageLinkPaging.Context(active.pageUrl, active.profileId, epoch, browser)
            val cursor = pager.begin(context, userGesture = true)
            val script = cursor?.let { started ->
                pager.script(context, started, userGesture = true)?.let { scan ->
                    BrowserGuideCollectionJavascript.singleRead(scan, pager.cleanupScript(started))
                }
            }
            if (cursor == null || script == null) {
                guideCollection.cancel(binding)
                return
            }

            fun stillCurrent(): Boolean =
                mainFrameEpoch == epoch && activeGuideDocument()?.documentToken === active.documentToken &&
                    guideAudience().resumed

            collectingGuideLinks = true
            scope.launch {
                try {
                    if (!stillCurrent()) return@launch
                    val response = withTimeoutOrNull(2_500L) {
                        suspendCancellableCoroutine<String?> { continuation ->
                            try {
                                browser.evaluateJavascript(script) { if (continuation.isActive) continuation.resume(it) }
                            } catch (_: RuntimeException) {
                                if (continuation.isActive) continuation.resume(null)
                            }
                        }
                    }
                    if (!stillCurrent()) return@launch
                    val page = withContext(Dispatchers.Default) {
                        pager.decode(context, cursor, userGesture = true, rawResult = response)
                    }
                    if (!stillCurrent()) return@launch
                    val message = if (page == null || page.invalidated) {
                        "Não foi possível ler os links desta página. Tente novamente."
                    } else {
                        val candidates = page.links.map { anchor ->
                            BrowserGuideCollectionPolicy.Candidate(
                                anchor,
                                observedCredential = hasObservedExportCredential(anchor.url),
                                hidden = isCaptureHidden(active.pageUrl, anchor.url) || !detectionAllowed(anchor.url),
                            )
                        }
                        when (val result = guideCollection.publish(
                            binding, guideAudience(), activeGuideDocument(), candidates, hasMoreAnchors = !page.finished,
                        )) {
                            is BrowserGuideCollectionPolicy.Publish.Stored -> {
                                val count = result.page.linkCount
                                when (count) {
                                    0 -> "Nenhum link compatível no trecho lido."
                                    1 -> "1 link coletado. Veja em Guias → Links coletados."
                                    else -> "$count links coletados. Veja em Guias → Links coletados."
                                }
                            }
                            BrowserGuideCollectionPolicy.Publish.Capacity ->
                                "Limite de coleta temporária. Feche uma guia coletada ou aguarde a expiração."
                            BrowserGuideCollectionPolicy.Publish.Stale -> return@launch
                        }
                    }
                    Toast.makeText(this@DownloadBrowserActivity, message, Toast.LENGTH_SHORT).show()
                } finally {
                    pager.invalidate(cursor)
                    guideCollection.cancel(binding)
                    collectingGuideLinks = false
                }
            }
        }

        fun captureTab() {
            closeSplit()
            if (pageCaptureJob?.isActive == true) stopPageCapture()
            translationController.beforeNavigate()
            if(captureTabPreview && browser.width>0 && browser.height>0 && !tab.home)runCatching {
                val bitmap=Bitmap.createBitmap(240,420,Bitmap.Config.RGB_565)
                val canvas=android.graphics.Canvas(bitmap)
                canvas.scale(240f/browser.width,420f/browser.height)
                browser.draw(canvas);tab.preview=bitmap
            }
        }
        BackHandler {
            when {
                pageCaptureJob?.isActive == true -> stopPageCapture()
                fullscreen.active -> fullscreen.hide()
                pageFocus -> pageFocus = false
                showPageFind -> closePageFind()
                showAddressBarPlacement -> showAddressBarPlacement = false
                showAppearance -> showAppearance=false
                showManagerLinkAuth -> showManagerLinkAuth = false
                showSettings -> showSettings=false
                tab.home && browser.url!=null -> {tab.home=false;browser.onResume();address=tab.url}
                pendingOffer!=null -> {
                    if (!submitting) { if (imageReviewOffer != null) resetImageReview() else pendingOffer=null }
                }
                imageGallery != null -> resetImageReview()
                siteDownloadRequest != null -> { siteDownloadRequest = null }
                translationUi.visible -> translationController.close()
                showMedia -> showMedia=false
                splitRequest != null -> closeSplit()
                browser.canGoBack() -> navigate {
                    val history = browser.copyBackForwardList()
                    history.getItemAtIndex(history.currentIndex - 1)?.url?.let {
                        applySiteDisplayPreference(browser, it)
                        applySiteRestrictions(browser, it)
                    }
                    browser.goBack()
                }
                else -> finish()
            }
        }
        LaunchedEffect(tab.home, pageFocus, fullscreen.active, showSettings, showAppearance, browsingLibrary, showManagerLinkAuth) {
            if (tab.home || pageFocus || fullscreen.active || showSettings || showAppearance || browsingLibrary != null || showManagerLinkAuth)
                closeSplit()
        }
        if (showAppearance) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                BrowserAppearanceSettings(onBack = { showAppearance = false }, preferencesOverride = profileSessionPreferences,
                    onDarkeningChanged = { pageDarkening = it },
                    userAgentProfileId = activeProfileId,
                    onUserAgentChanged = { customBrowserUserAgent = it },
                ) { desktop, scale ->
                    defaultDesktop = desktop
                    pageTextScale = scale
                }
            }
            return
        }
        if (showManagerLinkAuth) {
            com.reivex.browser.settings.ReiVexSettingsStyle {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    DownloadSettingsScreen(DownloadSettingsPage.LINK_PROFILE) { showManagerLinkAuth = false }
                }
            }
            return
        }
        if(showSettings) {
            DownloadSettingsScreen {showSettings=false}
            return
        }
        val library = browsingLibrary
        if (library != null) {
            BrowserLibraryScreen(
                section = library,
                favoriteStore = startPageStore.takeIf { library == BrowserLibrarySection.FAVORITES },
                onFavoritesChanged = { favorites = startPageStore.favorites() },
                entries = if (library == BrowserLibrarySection.HISTORY) recents else favorites,
                onBack = { browsingLibrary = null },
                onOpen = { url ->
                    validatedBrowserPage(url)?.let { destination ->
                        browsingLibrary = null
                        error = ""
                        address = destination
                        tab.home = false
                        browser.onResume()
                        navigate { loadNormalPage(browser, destination) }
                    }
                },
                onRemove = { link ->
                    if (library == BrowserLibrarySection.HISTORY) {
                        startPageStore.removeRecent(link.url)
                        recents = startPageStore.recents()
                    } else {
                        startPageStore.toggleFavorite(link)
                        favorites = startPageStore.favorites()
                    }
                },
                onEdit = { old, url, title ->
                    startPageStore.updateFavorite(old.url, url, title).also { updated ->
                        if (updated) favorites = startPageStore.favorites()
                    }
                },
                onClearHistory = { earliest ->
                    if (earliest == null) startPageStore.clearRecents() else startPageStore.clearRecentsSince(earliest)
                    recents = startPageStore.recents()
                },
            )
            return
        }
        var duplicatePlan by remember(tab.id, activeProfileId) {
            mutableStateOf<BrowserTabDuplicationPolicy.Plan?>(null)
        }
        fun duplicateContext() = BrowserTabDuplicationPolicy.Context(
            activeTabId, activeProfileId, mainFrameEpoch, tabs.map(BrowserTab::id),
            privateMode = privateOpen, profileAvailable = profileAvailable,
        )
        fun prepareDuplicate(): BrowserTabDuplicationPolicy.Plan? {
            val blankHome = tab.home && tab.url.isEmpty()
            if (!blankHome && (tab.home || pageLoading || mainFrameFailed ||
                    tab.id !in committedNormalTabs || currentBrowserWebView !== browser ||
                    browser.url != tab.url)) return null
            return BrowserTabDuplicationPolicy.prepare(
                BrowserTabDuplicationPolicy.Source(
                    tab.id, activeProfileId, mainFrameEpoch, tab.url, blankHome, tab.headers.isNotEmpty(),
                    tab.desktopMode, tab.desktopModeOverride,
                ),
                duplicateContext(),
                explicitUserChoice = true,
            )
        }
        fun duplicateUnavailable() {
            Toast.makeText(this@DownloadBrowserActivity,
                "Não foi possível duplicar esta guia. Confira o endereço e o limite de guias.",
                Toast.LENGTH_SHORT).show()
        }
        duplicatePlan?.let { plan ->
            VexAlertDialog(
                onDismissRequest = { duplicatePlan = null },
                title = { Text("Duplicar guia?") },
                text = { Text("O endereço será aberto em uma nova guia do mesmo perfil, sem copiar o histórico da guia, os formulários ou os cabeçalhos originais.") },
                confirmButton = { TextButton(onClick = {
                    duplicatePlan = null
                    val current = BrowserTabDuplicationPolicy.resolve(plan, duplicateContext(), explicitUserChoice = true)
                    if (current == null || prepareDuplicate() != current) {
                        duplicateUnavailable()
                    } else {
                        val target = when (val destination = current.destination) {
                            BrowserTabDuplicationPolicy.Destination.BlankLocalHome -> ""
                            is BrowserTabDuplicationPolicy.Destination.SecurePage -> destination.address
                        }
                        captureTab()
                        onDuplicateTab(target, current.desktop, current.desktopOverride)
                    }
                }, colors = browserActionColors) { Text("Duplicar") } },
                dismissButton = { TextButton(onClick = { duplicatePlan = null }, colors = browserActionColors) { Text("Cancelar") } },
            )
        }
        fun linkContext() = BrowserTabOpenContext(activeTabId, activeProfileId, mainFrameEpoch, tabs.map { it.id })
        generatedReview?.let { review ->
            if (generatedSaveMatches(review.first)) VexAlertDialog(
                onDismissRequest = { generatedReview = null },
                title = { Text("Salvar arquivo da página?") },
                text = {
                    val file = review.second
                    Text("${file.fileName} · ${file.bytes.size} bytes\nO tipo é informado pelo site. O arquivo será salvo sem abrir.")
                },
                confirmButton = { TextButton(onClick = save@{
                    if (generatedReview !== review || !generatedSaveMatches(review.first) ||
                        generatedDestination != null) return@save
                    generatedReview = null
                    generatedDestination = review
                    try {
                        generatedPicker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = review.second.mimeType
                            putExtra(Intent.EXTRA_TITLE, review.second.fileName)
                        })
                    } catch (_: android.content.ActivityNotFoundException) {
                        generatedDestination = null
                        Toast.makeText(this@DownloadBrowserActivity,
                            "O seletor de arquivos não está disponível.", Toast.LENGTH_SHORT).show()
                    }
                }, colors = browserActionColors) { Text("Escolher destino") } },
                dismissButton = { TextButton(onClick = { generatedReview = null },
                    colors = browserActionColors) { Text("Cancelar") } },
            )
        }
        val activeLink = linkActions
        if (activeLink != null) VexAlertDialog(
            onDismissRequest = { linkActions = null },
            title = { Text("Opções do link") },
            text = {
                Column {
                    Text(activeLink, maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    TextButton(onClick = child@{
                        if (activeLink != linkActions || !profileAvailable || privateOpen ||
                            activeTabId != tab.id || currentBrowserWebView !== browser) return@child
                        linkActions = null
                        captureTab()
                        onOpenChildTab(activeLink)
                    }, colors = browserActionColors) { Text("Abrir em nova guia") }
                    val deferred = BrowserTabOpenPolicy.backgroundLink(
                        activeLink, linkContext(), privateMode = privateOpen, userGesture = true,
                    )
                    TextButton(
                        enabled = deferred != null && profileAvailable && currentBrowserWebView === browser,
                        onClick = background@{
                            if (activeLink != linkActions || deferred == null || !profileAvailable ||
                                activeTabId != tab.id || currentBrowserWebView !== browser) return@background
                            val address = BrowserTabOpenPolicy.resolve(
                                deferred, linkContext(), privateMode = privateOpen, userGesture = true,
                            ) ?: return@background
                            linkActions = null
                            // The browser creates a WebView only for activeTabId; don't change it.
                            tabs.add(createNormalTab(address, openerId = tab.id))
                            Toast.makeText(this@DownloadBrowserActivity, "Link aberto em segundo plano.", Toast.LENGTH_SHORT).show()
                        },
                        colors = browserActionColors,
                    ) { Text("Abrir em segundo plano") }

                    if (browserDownloadsEnabled) TextButton(onClick = {
                        linkActions = null
                        offer(activeLink,transferAgent(browser.settings.userAgentString),null,null,title,browser.url.orEmpty())
                    }, colors = browserActionColors) { Text("Revisar download do link") }
                    TextButton(onClick = { linkActions = null; copyWebAddress(activeLink) }, colors = browserActionColors) { Text("Copiar link") }
                    TextButton(onClick = { linkActions = null; shareWebAddress(activeLink) }, colors = browserActionColors) { Text("Compartilhar link") }
                    val cleanLink = BrowserSharePrivacy.stripTrackingParameters(activeLink)
                    if (cleanLink != activeLink) TextButton(
                        onClick = { linkActions = null; shareWebAddress(cleanLink) }, colors = browserActionColors,
                    ) { Text("Compartilhar link limpo") }
                }
            },
            confirmButton = { TextButton(onClick = { linkActions = null }, colors = browserActionColors) { Text("Fechar") } },
        )
        if (chooseHome) {
            BrowserHomePreferencesDialog(browserHomeUrl, onDismiss = { chooseHome = false }) { value ->
                updateBrowserHome(value)
                chooseHome = false
            }
        }
        if (showWebViewDiagnostics) BrowserWebViewDiagnosticsDialog { showWebViewDiagnostics = false }
        if (privacyNotice) VexAlertDialog(
            onDismissRequest = { privacyNotice = false },
            title = { Text("Sessão privada indisponível") },
            text = { Text("Este Android ou a versão instalada do Android System WebView não oferece perfis separados. Navegação normal não é usada como alternativa.") },
            confirmButton = { TextButton(onClick = { privacyNotice = false }, colors = browserActionColors) { Text("Fechar") } },
        )
        if (showCredentialVault && !privateOpen && profileAvailable) {
            CredentialVaultScreen(
                profileId = activeProfileId,
                currentPageUrl = tab.url,
                onDismiss = { showCredentialVault = false },
            )
        }
        if (showProfileDialog) BrowserProfileDialog(
            profiles = profileList,
            selectedId = activeProfileId,
            supported = namedProfilesSupported,
            onDismiss = { showProfileDialog = false },
            onSelect = { id ->
                if (!selectBrowserProfile(id)) Toast.makeText(this@DownloadBrowserActivity,
                    "Não foi possível trocar de perfil.", Toast.LENGTH_SHORT).show()
            },
            onCreate = ::createBrowserProfile,
            onDelete = ::requestBrowserProfileDeletion,
        )
        siteDownloadRequest?.let { request ->
            VexAlertDialog(
                onDismissRequest = { siteDownloadRequest = null },
                title = { Text("Consultar opção de download?") },
                text = { Text("Esta página sugeriu uma fonte em ${Uri.parse(request.source.url).host.orEmpty()}. " +
                    "O ReiVex só vai consultar a fonte se você confirmar. O arquivo ainda não será baixado.") },
                confirmButton = { TextButton(onClick = {
                    siteDownloadRequest = null
                    confirmSiteDownload(request)
                }, colors = browserActionColors) { Text("Consultar fonte") } },
                dismissButton = { TextButton(onClick = { siteDownloadRequest = null }, colors = browserActionColors) { Text("Cancelar") } },
            )
        }
        val location = locationConsent
        if (location != null) VexAlertDialog(
            onDismissRequest = { cancelLocation() },
            title = { Text("Compartilhar localização aproximada?") },
            text = { Text("${location.verifiedOrigin} pediu acesso à sua localização aproximada. O ReiVex não salva essa autorização.") },
            confirmButton = {
                TextButton(onClick = {
                    if (locationConsent === location) {
                        locationConsent = null
                        val permission = Manifest.permission.ACCESS_COARSE_LOCATION
                        if (checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            finishLocation(location, true)
                        } else {
                            locationWaiting = location
                            locationRuntimeInFlight = true
                            locationRuntimePermission.launch(permission)
                        }
                    }
                }, colors = browserActionColors) { Text("Permitir nesta página") }
            },
            dismissButton = { TextButton(onClick = { cancelLocation() }, colors = browserActionColors) { Text("Negar") } },
        )
        val permission = mediaPermission
        if (permission != null) {
            val deny: () -> Unit = {
                if (mediaPermission === permission) {
                    mediaPermission = null
                    permission.finish(false)
                }
            }
            VexAlertDialog(
                onDismissRequest = deny,
                title = { Text("Permitir ${permission.description}?") },
                text = { Text("${permission.origin} pediu acesso. A autorização é para esta solicitação; o Android também pode pedir permissão.") },
                confirmButton = {
                    TextButton(onClick = confirm@{
                        if (mediaPermission !== permission || mediaRuntimeInFlight) return@confirm
                        mediaPermission = null
                        val needed = permission.androidPermissions.orEmpty().filter {
                            checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
                        }
                        if (needed.isEmpty()) resolveMediaRequest(true, permission)
                        else {
                            mediaWaiting = permission
                            mediaRuntimeInFlight = true
                            try {
                                mediaRuntimePermissions.launch(needed.toTypedArray())
                            } catch (failure: RuntimeException) {
                                mediaRuntimeInFlight = false
                                if (mediaWaiting === permission) {
                                    mediaWaiting = null
                                    permission.finish(false)
                                }
                                android.util.Log.w("ReiVexBrowser", "Não foi possível solicitar a permissão de mídia.")
                            }
                        }
                    }, colors = browserActionColors) { Text("Permitir desta vez") }
                },
                dismissButton = { TextButton(onClick = deny, colors = browserActionColors) { Text("Negar") } },
            )
        }
        pendingHttp?.let { pending ->
            val cancel = { pendingHttp = null; httpsConfirmation.clear() }
            VexAlertDialog(
                onDismissRequest = cancel,
                title = { Text("Continuar sem HTTPS?") },
                text = {
                    val host = runCatching { java.net.URI(pending.url).host }.getOrNull().orEmpty()
                    Text("O site redirecionou para $host por HTTP. A conexão não é criptografada. Não envie senhas nem dados pessoais.")
                },
                confirmButton = { TextButton(onClick = {
                    if (activeTabId == tab.id && currentBrowserWebView === browser &&
                        browser.isShown && httpsFirstEnabled && profileAvailable && !privateOpen) {
                        val authorized = httpsConfirmation.approve(pending, httpsScope(browser), android.os.SystemClock.elapsedRealtime())
                        if (authorized != null) navigate(approvedHttp = true) {
                            applySiteDisplayPreference(browser, authorized)
                            applySiteRestrictions(browser, authorized)
                            browser.loadUrl(authorized)
                        }
                        else cancel()
                    } else cancel()
                }, colors = browserActionColors) { Text("Continuar em HTTP") } },
                dismissButton = { TextButton(onClick = cancel, colors = browserActionColors) { Text("Voltar") } },
            )
        }
        if (showHttpsSettings) VexAlertDialog(
            onDismissRequest = { showHttpsSettings = false },
            title = { Text("Priorizar HTTPS") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Neste perfil: ${currentProfile.label}. Tenta HTTPS ao abrir endereços HTTP e pede confirmação para redirecionamentos HTTP identificados.")
                    Text("Não altera formulários ou a sessão privada, nem permite ignorar certificados inválidos.")
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Priorizar HTTPS", Modifier.weight(1f))
                        Switch(
                            checked = httpsFirstEnabled,
                            onCheckedChange = { enabled ->
                                httpsPrefs.enabled = enabled
                                httpsFirstEnabled = enabled
                                pendingHttp = null
                                httpsConfirmation.clear()
                            },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showHttpsSettings = false }, colors = browserActionColors) { Text("Fechar") } },
        )
        fun setSiteDetectionEnabled(origin: String, enabled: Boolean): Boolean {
            val update = BrowserDetectionRules.change(disabledDetectionOrigins, origin, enabled)
            if ((origin !in update) != enabled) return false
            if (update == disabledDetectionOrigins) return true
            disabledDetectionOrigins = update
            profileSessionPreferences.edit().putStringSet(BrowserDetectionRules.PREF, update).apply()
            if (runCatching { applyDetectionScriptRules?.invoke(update) }.isFailure) {
                error = "A regra foi salva. Reabra a guia para atualizar a detecção."
            }
            if (BrowserPrivacyPolicy.secureOrigin(browser.url.orEmpty()) == origin) {
                trackSmartRequests.set(enabled && !pageLoading && !tab.home && tab.id in committedNormalTabs &&
                    currentBrowserWebView === browser)
                candidateRefreshJob?.cancel()
                candidateRefreshJob = null
                discoveryGeneration++
                discoveryRequested = false
                hlsJobs.forEach { it.cancel() }
                hlsJobs.clear()
                inspectedHls.clear()
                discoveringHls = 0
                siteDownloadJob?.cancel()
                siteDownloadJob = null
                siteDownloadRequest = null
                preparingSiteDownload = false
                sitePromptSeen = false
                resetImageReview()
                showMedia = false
                candidates = emptyList()
                observed.clear()
                sourceOptions.clear()
                mediaRequests.clear()
            }
            return true
        }
        if (showDetectionRules) {
            val origin = BrowserPrivacyPolicy.secureOrigin(browser.url.orEmpty())
            if (origin != null && !tab.home && !pageLoading && currentBrowserWebView === browser &&
                tab.id in committedNormalTabs && browserDownloadsEnabled) {
                val enabled = origin !in disabledDetectionOrigins
                VexAlertDialog(
                    onDismissRequest = { showDetectionRules = false },
                    title = { Text("Detecção de downloads neste site") },
                    text = {
                        Text("$origin\n\nDesative para esconder sugestões de mídia e imagens neste perfil. Downloads iniciados diretamente pelo site ainda podem aparecer. Se você reativar a detecção, recarregue a página para que ela volte a funcionar.")
                    },
                    confirmButton = { TextButton(onClick = {
                        if (!setSiteDetectionEnabled(origin, !enabled)) error = "Limite de regras de detecção atingido."
                        showDetectionRules = false
                    }, colors = browserActionColors) { Text(if (enabled) "Desativar neste site" else "Ativar neste site") } },
                    dismissButton = { TextButton(onClick = { showDetectionRules = false }, colors = browserActionColors) { Text("Cancelar") } },
                )
            }
        }
        fun eligibleSiteAdOrigin(): String? {
            if (tab.home || privateOpen || !profileAvailable || pageLoading || mainFrameFailed ||
                activeTabId != tab.id || currentBrowserWebView !== browser || tab.id !in committedNormalTabs) return null
            return BrowserPrivacyPolicy.secureOrigin(browser.url.orEmpty())
        }
        fun setSiteAdException(origin: String, enabled: Boolean): Boolean {
            val next = BrowserSiteAdExceptionPolicy.change(siteAdExceptions, origin, enabled)
            if ((origin in next) != enabled) return false
            siteAdExceptions = next
            siteAdExceptionPreferences.edit().putStringSet(BrowserSiteAdExceptionPolicy.PREF, HashSet(next)).apply()
            BrowserAdBlock.updateSiteExceptions(activeProfileId, next)
            return true
        }
        if (showSiteAdExceptions && !privateOpen && profileAvailable) {
            val exceptionProfile = activeProfileId
            BrowserSiteAdExceptionSettings(
                currentOrigin = eligibleSiteAdOrigin(),
                exceptions = siteAdExceptions,
                onChange = change@{ origin, enabled ->
                    if (privateOpen || !profileAvailable || activeProfileId != exceptionProfile ||
                        BrowserPrivacyPolicy.secureOrigin(origin) != origin) return@change
                    if (enabled && eligibleSiteAdOrigin() != origin) return@change
                    if (!setSiteAdException(origin, enabled)) {
                        Toast.makeText(this@DownloadBrowserActivity, "Limite de exceções deste perfil atingido.", Toast.LENGTH_SHORT).show()
                    }
                },
                onClose = { showSiteAdExceptions = false },
            )
        }
        val currentSiteOrigin = siteDisplaySelection?.takeIf { selected ->
            !tab.home && !privateOpen && profileAvailable && !pageLoading && !mainFrameFailed &&
                activeTabId == tab.id && currentBrowserWebView === browser && tab.id in committedNormalTabs &&
                BrowserPrivacyPolicy.secureOrigin(browser.url.orEmpty()) == selected
        }
        if (currentSiteOrigin != null) {
            BrowserSiteDisplaySettings(
                origin = currentSiteOrigin,
                selectedMode = BrowserSitePreferences.forOrigin(siteDisplayPreferences, currentSiteOrigin),
                tabOverride = tab.desktopModeOverride,
                desktopAvailable = desktopUA != null,
                imagesDisabled = siteControls().forOrigin(currentSiteOrigin).blockImages,
                javaScriptBlocked = siteControls().forOrigin(currentSiteOrigin).blockJavaScript,
                thirdPartyCookiesBlocked = siteControls().forOrigin(currentSiteOrigin).blockThirdPartyCookies,
                profileBlocksThirdPartyCookies = blockThirdPartyCookies,
                onControlsChange = change@{ rules ->
                    if (siteDisplaySelection != currentSiteOrigin || privateOpen || !profileAvailable ||
                        profileRepository.selectedProfileOrNull()?.id != activeProfileId ||
                        pageLoading || mainFrameFailed || currentBrowserWebView !== browser ||
                        activeTabId != tab.id || tab.id !in committedNormalTabs ||
                        BrowserPrivacyPolicy.secureOrigin(browser.url.orEmpty()) != currentSiteOrigin) return@change
                    if (!saveSiteControls(currentSiteOrigin, rules))
                        Toast.makeText(this@DownloadBrowserActivity,
                            "Não foi possível salvar os controles deste site.", Toast.LENGTH_SHORT).show()
                },
                onOpenInNewTab = open@{
                    if (siteDisplaySelection != currentSiteOrigin || privateOpen || !profileAvailable ||
                        pageLoading || currentBrowserWebView !== browser || activeTabId != tab.id ||
                        tab.id !in committedNormalTabs) return@open
                    val current = browser.url.orEmpty()
                    if (BrowserPrivacyPolicy.secureOrigin(current) == currentSiteOrigin &&
                        current == tab.url && tab.headers.isEmpty() && !hasObservedExportCredential(current)) {
                        siteDisplaySelection = null
                        onOpenLinkTab(current)
                    } else Toast.makeText(this@DownloadBrowserActivity,
                        "Abra este endereço manualmente em uma nova guia para aplicar o padrão.",
                        Toast.LENGTH_SHORT).show()
                },
                selectedTextScale = BrowserSitePreferences.explicitTextScale(siteTextScalePreferences, currentSiteOrigin),
                onTextScaleChange = change@{ scale ->
                    if (siteDisplaySelection != currentSiteOrigin || privateOpen || pageLoading ||
                        currentBrowserWebView !== browser ||
                        BrowserPrivacyPolicy.secureOrigin(browser.url.orEmpty()) != currentSiteOrigin) return@change
                    if (!saveSiteTextScale(currentSiteOrigin, scale)) {
                        Toast.makeText(this@DownloadBrowserActivity,
                            "Não foi possível salvar o tamanho do texto deste site.", Toast.LENGTH_SHORT).show()
                    } else applySiteTextScale(browser, currentSiteOrigin)
                },
                onModeChange = change@{ mode ->
                    if (siteDisplaySelection != currentSiteOrigin || privateOpen || pageLoading ||
                        currentBrowserWebView !== browser ||
                        BrowserPrivacyPolicy.secureOrigin(browser.url.orEmpty()) != currentSiteOrigin) return@change
                    if (mode != BrowserSiteDisplayMode.DESKTOP || desktopUA != null) {
                        if (!saveSiteDisplayMode(currentSiteOrigin, mode)) {
                            Toast.makeText(this@DownloadBrowserActivity,
                                "Não foi possível salvar a preferência deste site.", Toast.LENGTH_SHORT).show()
                        } else if (tab.desktopModeOverride == null) {
                            browser.url?.takeIf { BrowserPrivacyPolicy.secureOrigin(it) == currentSiteOrigin }?.let { currentUrl ->
                                navigate { loadNormalPage(browser, currentUrl) }
                            }
                        }
                    }
                },
                onImagesDisabledChange = change@{ disabled ->
                    if (siteDisplaySelection != currentSiteOrigin || privateOpen || pageLoading ||
                        currentBrowserWebView !== browser ||
                        BrowserPrivacyPolicy.secureOrigin(browser.url.orEmpty()) != currentSiteOrigin) return@change
                    if (!saveSiteControls(currentSiteOrigin, siteControls().forOrigin(currentSiteOrigin).copy(blockImages = disabled))) {
                        Toast.makeText(this@DownloadBrowserActivity,
                            "Não foi possível salvar a preferência de imagens deste site.", Toast.LENGTH_SHORT).show()
                    }
                },
                onRefresh = refresh@{
                    val currentUrl = browser.url.orEmpty()
                    if (siteDisplaySelection != currentSiteOrigin || privateOpen || pageLoading ||
                        currentBrowserWebView !== browser ||
                        BrowserPrivacyPolicy.secureOrigin(currentUrl) != currentSiteOrigin) return@refresh
                    siteDisplaySelection = null
                    navigate {
                        applySiteDisplayPreference(browser, currentUrl)
                        reloadNormalPage(browser)
                    }
                },
                onClearTabOverride = clear@{
                    if (siteDisplaySelection != currentSiteOrigin || privateOpen || pageLoading ||
                        currentBrowserWebView !== browser ||
                        BrowserPrivacyPolicy.secureOrigin(browser.url.orEmpty()) != currentSiteOrigin) return@clear
                    tab.desktopModeOverride = null
                    browser.url?.takeIf { BrowserPrivacyPolicy.secureOrigin(it) == currentSiteOrigin }?.let { currentUrl ->
                        navigate { loadNormalPage(browser, currentUrl) }
                    }
                },
                onClose = { siteDisplaySelection = null },
            )
        }
        val currentConnectionSheet = connectionSheet?.takeIf { sheet ->
            BrowserConnectionDetailsPolicy.canInspect(BrowserConnectionState(
                normalProfile = !privateOpen && profileAvailable && activeProfileId.isNotBlank(),
                visibleWebView = sheet.viewToken === browser && currentBrowserWebView === browser && browser.isShown && activeTabId == tab.id,
                mainDocumentCommitted = !tab.home && !pageLoading && tab.id in committedNormalTabs,
                failed = mainFrameFailed || error.isNotBlank(),
                sameUrl = browser.url.orEmpty() == sheet.url && tab.url == sheet.url,
                sameEpoch = mainFrameEpoch == sheet.epoch,
            ))
        }
        currentConnectionSheet?.let { sheet ->
            BrowserConnectionDetailsDialog(sheet.details) {
                if (connectionSheet == sheet) connectionSheet = null
            }
        }
        if (popupSettings) {
            val site = BrowserPrivacyPolicy.secureOrigin(tab.url).takeUnless { tab.home }
            BrowserSitePopupSettings(
                current = site, allowed = popupSites, onClose = { popupSettings = false },
                onResetPage = {
                    popupSettings = false
                    tab.permissionRevision++
                },
                onChange = { origin, allow ->
                    savePopupSitePreferences(if (allow) (popupSites + origin).take(100).toSet() else popupSites - origin)
                },
            )
        }
        if (chooseSearchEngine) {
            var draftTemplate by remember { mutableStateOf(customSearchTemplate.orEmpty()) }
            val validatedTemplate = BrowserCustomSearchProvider.validate(draftTemplate.trim())
            VexAlertDialog(
            onDismissRequest = { chooseSearchEngine = false },
            title = { Text("Mecanismo de pesquisa") },
            text = {
                Column {
                    BrowserSearchEngine.entries.forEach { engine ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = !customSearchEnabled && engine == searchEngine, onClick = {
                                searchEngine = engine
                                customSearchEnabled = false
                                profileSessionPreferences.edit().putString("search_engine", engine.id)
                                    .putBoolean("custom_search_enabled", false).apply()
                                chooseSearchEngine = false
                            }, colors = androidx.compose.material3.RadioButtonDefaults.colors(
                                selectedColor = MaterialTheme.colorScheme.primary,
                            ))
                            Text(engine.label)
                        }
                    }
                    Text(if (customSearchEnabled) "Personalizado · ativo neste perfil" else "Mecanismo personalizado",
                        style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(
                        value = draftTemplate,
                        onValueChange = { draftTemplate = it.take(BrowserCustomSearchProvider.MAX_TEMPLATE_LENGTH) },
                        label = { Text("Endereço HTTPS com {query}") },
                        supportingText = { Text("Exemplo: https://busca.exemplo.com/?q={query}") },
                        singleLine = true,
                        isError = draftTemplate.isNotBlank() && validatedTemplate == null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextButton(enabled = validatedTemplate != null, onClick = {
                        val template = validatedTemplate
                        if (template != null) {
                            profileSessionPreferences.edit().putString("custom_search_template", template)
                                .putBoolean("custom_search_enabled", true).apply()
                            customSearchTemplate = template
                            customSearchEnabled = true
                            chooseSearchEngine = false
                        }
                    }, colors = browserActionColors) { Text("Salvar e usar neste perfil") }
                }
            },
            confirmButton = { TextButton(onClick = { chooseSearchEngine = false }, colors = browserActionColors) { Text("Fechar") } },
        )
        }
        fun imageReviewIsCurrent(): Boolean {
            val request = imageGalleryRequest ?: return false
            if (!detectionAllowed(browser.url)) return false
            return BrowserImageCapture.canReview(
                request, activeTabId, browser.url.orEmpty(), mainFrameEpoch,
                currentBrowserWebView === browser && browser.isShown && !pageLoading,
                privateOpen, activeProfileId == imageGalleryProfile && profileAvailable,
            )
        }
        fun startImageGallery() {
            val page = browser.url.orEmpty()
            if (!detectionAllowed(page) || pendingOffer != null || submitting ||
                currentBrowserWebView !== browser || privateOpen || tab.home || pageLoading ||
                tab.url != page || !BrowserReaderPolicy.isHttpDocument(page)) return
            val request = BrowserReaderRequest(tab.id, page, mainFrameEpoch)
            imageGalleryRequest = request
            imageGalleryProfile = activeProfileId
            BrowserImageCapture.capture(browser, page) { result ->
                if (imageGalleryRequest != request || !imageReviewIsCurrent() || pendingOffer != null) return@capture
                if (result == null) {
                    resetImageReview()
                    Toast.makeText(this@DownloadBrowserActivity, "Não foi possível buscar imagens nesta página.", Toast.LENGTH_SHORT).show()
                } else imageGallery = result
            }
        }
        fun reviewNextImage() {
            if (!imageReviewIsCurrent()) { resetImageReview(); return }
            val page = imageGalleryRequest?.pageUrl ?: return
            while (imageReviewQueue.isNotEmpty() && pendingOffer == null) {
                val item = imageReviewQueue.first()
                imageReviewQueue = imageReviewQueue.drop(1)
                offer(item.url, transferAgent(browser.settings.userAgentString), null, item.mimeType,
                    item.label, page)
                if (pendingOffer?.url == item.url) imageReviewOffer = item.url
            }
            if (pendingOffer == null) resetImageReview()
        }
        fun printCurrentPage() {
            val page = browser.url.orEmpty()
            if (privateOpen || tab.home || pageLoading || currentBrowserWebView !== browser ||
                tab.url != page || !BrowserReaderPolicy.isHttpDocument(page)) {
                Toast.makeText(this@DownloadBrowserActivity, "Aguarde uma página carregada para imprimir.", Toast.LENGTH_SHORT).show()
                return
            }
            val printManager = getSystemService(PRINT_SERVICE) as? PrintManager
            if (printManager == null) {
                Toast.makeText(this@DownloadBrowserActivity, "A impressão não está disponível neste dispositivo.", Toast.LENGTH_LONG).show()
                return
            }
            val jobName = "Página do ReiVex"
            runCatching { printManager.print(jobName, browser.createPrintDocumentAdapter(jobName), null) }.onFailure {
                Toast.makeText(this@DownloadBrowserActivity, "Não foi possível abrir a impressão da página.", Toast.LENGTH_LONG).show()
            }
        }

        fun offlineCaptureReady(): Boolean =
            !tab.home && !privateOpen && profileAvailable && !pageLoading && !mainFrameFailed &&
                currentBrowserWebView === browser && tab.id in committedNormalTabs

        fun launchVaultWork(block:suspend () -> Unit) {
            if (vaultJob != null) return
            val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                try { block() } finally { vaultJob = null }
            }
            vaultJob = job
            if (!job.start()) vaultJob = null
        }
        fun credentialPage(): BrowserCredentialFillRequest.Page? {
            if (Build.VERSION.SDK_INT < 30 || tab.home || privateOpen || !profileAvailable ||
                profileRepository.selectedProfileOrNull()?.id != activeProfileId || pageLoading ||
                mainFrameFailed || manuallyStopped || splitRequest != null || fullscreen.active ||
                pageFocus || showCredentialVault || translationUi.visible || !browser.isShown ||
                activeTabId != tab.id || currentBrowserWebView !== browser || tab.id !in committedNormalTabs ||
                !browser.settings.javaScriptEnabled ||
                !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return null
            val url = browser.url ?: return null
            if (url != tab.url || committedOrigin != BrowserPrivacyPolicy.secureOrigin(url)) return null
            return BrowserCredentialFillRequest.Page(activeProfileId, tab.id, browser, mainFrameEpoch, url, url, true)
        }
        vaultPending?.let { pending ->
            VexAlertDialog(
                onDismissRequest = ::cancelVaultFill,
                title = { Text("Preencher senha salva?") },
                text = { Text("Usar a credencial do cofre somente em ${pending.origin}. O login não será enviado automaticamente.") },
                confirmButton = { TextButton(onClick = {
                    if (vaultJob != null || vaultPending !== pending) return@TextButton
                    vaultPending = null
                    launchVaultWork {
                        val message = browserVaultFill.fill(this@DownloadBrowserActivity, pending, ::credentialPage)
                        Toast.makeText(this@DownloadBrowserActivity, message, Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Autenticar e preencher") } },
                dismissButton = { TextButton(onClick = ::cancelVaultFill) { Text("Cancelar") } },
            )
        }

        val managerScope = remember(activeProfileId, tab.id) { BrowserSiteManagerPolicy.Scope(activeProfileId, tab.id) }
        fun managerSessionCurrent() = managerScope.canEdit(
            activeProfileId, activeTabId, profileRepository.selectedProfileOrNull()?.id, profileAvailable, privateOpen,
        ) && !isFinishing && !isDestroyed &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)

        fun updateProfileCookies(next: Boolean): Boolean {
            if (!managerSessionCurrent() || currentBrowserWebView !== browser) return false
            val applied = runCatching {
                val manager = siteCookieManager(browser)
                val accept = siteControlPolicy.acceptsThirdPartyCookies(next)
                if (!accept || !pageLoading) {
                    manager.setAcceptThirdPartyCookies(browser, accept)
                    check(manager.acceptThirdPartyCookies(browser) == accept)
                }
                profileSessionPreferences.edit().putBoolean(BrowserThirdPartyCookies.BLOCK_PREF, next).apply()
            }.isSuccess
            if (applied) {
                blockThirdPartyCookies = next
                popupViews.toList().forEach { popup ->
                    if (popupViews.remove(popup)) releasePopup(popup)
                }
            }
            return applied
        }
        if (showManagerCookies && !privateOpen && profileAvailable) {
            VexAlertDialog(
                title = { Text("Política de cookies de terceiros") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (blockThirdPartyCookies) "Bloqueados neste perfil." else "Permitidos neste perfil, salvo as regras de cada site.")
                        Text("Esta opção muda o perfil atual. Não lê nem altera cookies do modo privado.")
                        siteManagerError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                },
                confirmButton = { TextButton(onClick = {
                    if (updateProfileCookies(!blockThirdPartyCookies)) {
                        siteManagerError = null
                    } else siteManagerError = "Não foi possível aplicar a preferência deste perfil."
                }) { Text(if (blockThirdPartyCookies) "Permitir" else "Bloquear") } },
                dismissButton = { TextButton(onClick = { showManagerCookies = false; siteManagerError = null }) { Text("Voltar") } },
                onDismissRequest = { showManagerCookies = false; siteManagerError = null },
            )
        }
        siteTransferRuleOrigin?.takeIf { !privateOpen && profileAvailable }?.let { editingOrigin ->
            BrowserSiteDownloadRulesEditor(activeProfileId, editingOrigin,
                canEdit = { managerSessionCurrent() && siteTransferRuleOrigin == editingOrigin },
                onSaved = { siteTransferRevision++; siteTransferRuleOrigin = null },
                onClose = { siteTransferRuleOrigin = null },
            )
        }
        if (showSiteManager && !showManagerCookies && siteTransferRuleOrigin == null && !privateOpen && profileAvailable) {
            val origin = siteManagerOrigin
            fun editSite(edit: (String) -> Boolean) {
                if (!managerSessionCurrent() || origin == null || origin != siteManagerOrigin) return
                siteManagerError = if (edit(origin)) null else "Não foi possível salvar esta regra. Confira o site e o limite de regras do perfil."
            }
            BrowserSiteManagerDialog(
                profile = currentProfile.label,
                currentOrigin = eligibleSiteAdOrigin(),
                savedOrigins = remember(siteDisplayPreferences, siteTextScalePreferences, siteJavaScriptOrigins,
                    siteImagePreferences, siteThirdPartyCookieOrigins, popupSites, siteAdExceptions, disabledDetectionOrigins,
                    activeProfileId, siteTransferRevision) {
                    BrowserSiteManagerPolicy.savedOrigins(siteDisplayPreferences, siteTextScalePreferences,
                        siteJavaScriptOrigins, siteImagePreferences, siteThirdPartyCookieOrigins, popupSites,
                        siteAdExceptions, disabledDetectionOrigins, siteDownloadRules.savedOrigins(activeProfileId))
                },
                selectedOrigin = origin,
                selected = origin?.let {
                    BrowserSiteManagerEntry(BrowserSitePreferences.forOrigin(siteDisplayPreferences, it),
                        BrowserSitePreferences.explicitTextScale(siteTextScalePreferences, it), siteControls().forOrigin(it),
                        it in popupSites, it in siteAdExceptions, it in disabledDetectionOrigins)
                },
                profileBlocksCookies = blockThirdPartyCookies,
                desktopAvailable = desktopUA != null,
                detectionAvailable = browserDownloadsEnabled,
                message = siteManagerError,
                onChoose = { target ->
                    if (managerSessionCurrent()) {
                        siteManagerOrigin = target?.let(BrowserSiteManagerPolicy::addressOrigin)
                        siteManagerError = null
                    }
                },
                onDisplayChange = { mode ->
                    editSite { site -> (mode != BrowserSiteDisplayMode.DESKTOP || desktopUA != null) && saveSiteDisplayMode(site, mode) }
                },
                onTextScale = { scale -> editSite { saveSiteTextScale(it, scale) } },
                onRestrictions = { rules -> editSite { saveSiteControls(it, rules) } },
                onPopup = { enabled -> editSite { site ->
                    if (!BrowserSiteManagerPolicy.mayChangeException(site, enabled, eligibleSiteAdOrigin()) ||
                        (enabled && site !in popupSites && popupSites.size >= BrowserSitePreferences.MAX_SITES)) false
                    else {
                        savePopupSitePreferences(if (enabled) popupSites + site else popupSites - site)
                        true
                    }
                } },
                onAd = { enabled -> editSite { site ->
                    BrowserSiteManagerPolicy.mayChangeException(site, enabled, eligibleSiteAdOrigin()) &&
                        setSiteAdException(site, enabled)
                } },
                onDetectionDisabled = { disabled ->
                    editSite { browserDownloadsEnabled && setSiteDetectionEnabled(it, !disabled) }
                },
                onProfiles = { if (managerSessionCurrent()) { showSiteManager = false; showProfileDialog = true } },
                onProfileDisplay = { if (managerSessionCurrent()) { showSiteManager = false; showAppearance = true } },
                onBrowserCredentials = { if (managerSessionCurrent()) { showSiteManager = false; showCredentialVault = true } },
                onDownloadAuthentication = { if (managerSessionCurrent()) { showSiteManager = false; showManagerLinkAuth = true } },
                onTransferRules = { site ->
                    if (managerSessionCurrent() && browserDownloadsEnabled && site == siteManagerOrigin)
                        siteTransferRuleOrigin = site
                },
                onCookies = { if (managerSessionCurrent()) { siteManagerError = null; showManagerCookies = true } },
                onClose = { showSiteManager = false; siteManagerOrigin = null; siteManagerError = null },
            )
        }

        var pageCaptureRequest by remember(tab.id, activeProfileId) { mutableStateOf<PageCaptureDocument?>(null) }
        val pageCaptureBlocked by rememberUpdatedState(
            pageFocus || fullscreen.active || keyboardVisible || addressFocused || showPageFind || showAutoScroll ||
                autoScrollRunning || autoScrollPending != null || pendingOffer != null ||
                showMedia || imageGallery != null || mediaPackageRequest != null || siteDownloadRequest != null ||
                mediaPermission != null || locationConsent != null || pendingHttp != null ||
                showProfileDialog || editToolbar || readerDocument != null || showSettings ||
                browsingLibrary != null || showAppearance || linkActions != null || translationUi.visible ||
                browserActionMode != null || showCredentialVault || vaultPending != null || vaultJob?.isActive == true || privacyNotice || showWebViewDiagnostics || popupSettings ||
                siteDisplaySelection != null || showDetectionRules || showSiteAdExceptions || showSiteManager || showManagerCookies ||
                historySheet != null || connectionSheet != null || blockedRequestSnapshot != null ||
                pageQrRequest != null || pinSiteRequest != null || showRecentlyClosed || searchWorkspace != null,
        )
        fun pageCaptureDocument(): PageCaptureDocument? {
            val url = browser.url ?: return null
            if (isFinishing || isDestroyed || tab.home || privateOpen || !profileAvailable ||
                activeTabId != tab.id || currentBrowserWebView !== browser || url != tab.url ||
                !BrowserReaderPolicy.isHttpDocument(url)) return null
            return PageCaptureDocument(activeProfileId, tab.id, mainFrameEpoch, url, browser)
        }
        fun pageCaptureAllowed(): Boolean = offlineCaptureReady() && error.isBlank() && !manuallyStopped &&
            splitRequest == null && !pageCaptureBlocked &&
            (window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE) == 0
        fun pageCaptureForeground(): Boolean = pageCaptureAllowed() && !menu &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
            browser.hasWindowFocus() && browser.isAttachedToWindow && browser.isShown
        val pageCapturePicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
            val request = pageCaptureRequest
            pageCaptureRequest = null
            if (uri == null || request == null || Build.VERSION.SDK_INT < 26) return@rememberLauncherForActivityResult
            pageCaptureJob = scope.launch {
                val destination = BrowserPagePngDestination(applicationContext, uri)
                var bitmap: Bitmap? = null
                try {
                    if (!destination.verifyNew())
                        throw BrowserPageCaptureAbort("Escolha um novo documento PNG em um destino compatível.")
                    val resumed = kotlinx.coroutines.withTimeoutOrNull(1_500L) {
                        while (request.matches(pageCaptureDocument()) && !pageCaptureForeground())
                            kotlinx.coroutines.delay(25)
                        true
                    } == true
                    if (!resumed || !request.matches(pageCaptureDocument()) || !pageCaptureForeground())
                        throw BrowserPageCaptureAbort("A página mudou ou saiu da tela antes da captura.")
                    val operation = BrowserPageCapture(browser, window,
                        sameDocument = { request.matches(pageCaptureDocument()) },
                        canCapture = ::pageCaptureForeground,
                    )
                    pageCaptureRun = operation
                    val image = operation.capture()
                    bitmap = image
                    if (!request.matches(pageCaptureDocument()) || !pageCaptureForeground())
                        throw BrowserPageCaptureAbort("A página mudou antes de salvar a captura.")
                    if (!destination.save(image))
                        throw BrowserPageCaptureAbort("Não foi possível gravar o PNG neste destino.")
                    if (!request.matches(pageCaptureDocument()) || !pageCaptureForeground())
                        throw BrowserPageCaptureAbort("A página saiu da tela antes de concluir a gravação.")
                    destination.acceptSaved()
                    Toast.makeText(this@DownloadBrowserActivity, "Página salva em PNG.", Toast.LENGTH_SHORT).show()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (aborted: BrowserPageCaptureAbort) {
                    Toast.makeText(this@DownloadBrowserActivity, aborted.message, Toast.LENGTH_LONG).show()
                } catch (_: OutOfMemoryError) {
                    Toast.makeText(this@DownloadBrowserActivity, "Memória insuficiente para capturar a página inteira.", Toast.LENGTH_LONG).show()
                } catch (_: Exception) {
                    Toast.makeText(this@DownloadBrowserActivity, "Não foi possível capturar ou salvar a página.", Toast.LENGTH_LONG).show()
                } finally {
                    bitmap?.recycle()
                    pageCaptureRun = null
                    val cleanupComplete = withContext(kotlinx.coroutines.NonCancellable) { destination.discard() }
                    pageCaptureJob = null
                    if (!cleanupComplete) Toast.makeText(applicationContext,
                        "Pode ter restado um PNG incompleto na pasta escolhida. O destino não permitiu removê-lo.",
                        Toast.LENGTH_LONG).show()
                }
            }
        }
        LaunchedEffect(pageCaptureBlocked, menu, mainFrameEpoch, activeTabId, activeProfileId) {
            if ((pageCaptureBlocked || menu) && pageCaptureRun != null) stopPageCapture()
        }

        fun webHistorySnapshot(): Pair<Int, List<BrowserTabHistoryItem>> {
            val history = browser.copyBackForwardList()
            val current = history.currentIndex
            if (current < 0 || history.size <= 0) return current to emptyList()
            val first = (current - BrowserTabHistoryPolicy.MAX_ENTRIES_PER_DIRECTION).coerceAtLeast(0)
            val last = (current + BrowserTabHistoryPolicy.MAX_ENTRIES_PER_DIRECTION).coerceAtMost(history.size - 1)
            val items = (first..last).mapNotNull { index ->
                val item = history.getItemAtIndex(index) ?: return@mapNotNull null
                BrowserTabHistoryItem(index, item.url.orEmpty(), item.title.orEmpty())
            }
            return current to items
        }

        fun showTabHistory(direction: BrowserTabHistoryDirection) {
            if (privateOpen || !profileAvailable || tab.home || pageLoading || mainFrameFailed ||
                activeTabId != tab.id || currentBrowserWebView !== browser || !browser.isShown ||
                tab.id !in committedNormalTabs) return
            val (currentIndex, items) = webHistorySnapshot()
            val currentUrl = browser.url?.takeIf { url -> items.any { it.index == currentIndex && it.url == url } } ?: return
            val entries = BrowserTabHistoryPolicy.entries(items, currentIndex, direction, httpsOnly = httpsFirstEnabled)
            historySheet = BrowserTabHistorySheetState(
                activeProfileId, tab.id, browser, mainFrameEpoch, currentIndex, currentUrl, direction, entries,
            )
        }

        fun chooseTabHistoryEntry(sheet: BrowserTabHistorySheetState, entry: BrowserTabHistoryEntry) {
            if (historySheet !== sheet || entry !in sheet.entries) return
            val current = activeTabId == sheet.tabId && activeProfileId == sheet.profileId &&
                currentBrowserWebView === sheet.webView && sheet.webView === browser &&
                mainFrameEpoch == sheet.epoch && !privateOpen && profileAvailable && !pageLoading &&
                !mainFrameFailed && !tab.home && tab.id in committedNormalTabs && browser.isShown && browser.url == sheet.currentUrl
            if (!current) { historySheet = null; return }
            val (currentIndex, items) = webHistorySnapshot()
            if (currentIndex != sheet.currentIndex || items.none { it.index == currentIndex && it.url == sheet.currentUrl } ||
                (httpsFirstEnabled && entry.origin.startsWith("http://"))) {
                historySheet = null
                return
            }
            val delta = BrowserTabHistoryPolicy.resolve(entry, items, currentIndex)
            historySheet = null
            if (delta != null && browser.canGoBackOrForward(delta)) navigate {
                applySiteDisplayPreference(browser, entry.expectedUrl)
                applySiteRestrictions(browser, entry.expectedUrl)
                browser.goBackOrForward(delta)
            }
        }

        val visibleHistorySheet = historySheet?.takeIf { sheet ->
            activeProfileId == sheet.profileId && activeTabId == sheet.tabId && currentBrowserWebView === sheet.webView &&
                sheet.webView === browser && mainFrameEpoch == sheet.epoch && !privateOpen && profileAvailable &&
                !pageLoading && !mainFrameFailed && !tab.home && tab.id in committedNormalTabs && browser.isShown &&
                browser.url == sheet.currentUrl
        }
        visibleHistorySheet?.let { sheet ->
            BrowserTabHistoryDialog(sheet.direction, sheet.entries,
                onChoose = { chooseTabHistoryEntry(sheet, it) },
                onDismiss = { if (historySheet == sheet) historySheet = null })
        }

        fun canRetainOfflineSource(url: String): Boolean =
            offlineCaptureReady() && tab.headers.isEmpty() && !hasObservedExportCredential(url)

        fun toolbarBack() {
            if (tab.home) { tab.home = false; address = tab.url; browser.onResume() }
            else navigate {
                val history = browser.copyBackForwardList()
                history.getItemAtIndex(history.currentIndex - 1)?.url?.let {
                    applySiteDisplayPreference(browser, it)
                    applySiteRestrictions(browser, it)
                }
                browser.goBack()
            }
        }
        fun toolbarForward() = navigate {
            val history = browser.copyBackForwardList()
            history.getItemAtIndex(history.currentIndex + 1)?.url?.let {
                    applySiteDisplayPreference(browser, it)
                    applySiteRestrictions(browser, it)
                }
            browser.goForward()
        }
        fun toolbarHome() {
            captureTab()
            val home = browserHomeUrl
            if (!tab.home && tab.url != home) onOpenLinkTab(home.orEmpty())
        }
        fun toolbarTabs() { captureTab(); onTabs() }
        fun toolbarPrimary() {
            if (tab.home) {
                startReiVexPane(this@DownloadBrowserActivity, Intent(this@DownloadBrowserActivity, DownloadsActivity::class.java))
            } else if (pageLoading) {
                manuallyStopped = true
                committedNormalTabs.remove(tab.id)
                browser.stopLoading()
                pageLoading = false
                progress = 0
            } else {
                error = ""
                navigate {
                    applySiteDisplayPreference(browser, browser.url.orEmpty())
                    reloadNormalPage(browser)
                }
            }
        }
        if (editToolbar && !privateOpen && profileAvailable) {
            val actions = BrowserToolbarCustomization.Action.entries
            BrowserToolbarEditDialog(
                actions.map { action ->
                    val label = when (action) {
                        BrowserToolbarCustomization.Action.BACK -> "Voltar"
                        BrowserToolbarCustomization.Action.FORWARD -> "Avançar"
                        BrowserToolbarCustomization.Action.HOME -> "Início"
                        BrowserToolbarCustomization.Action.TABS -> "Guias"
                        BrowserToolbarCustomization.Action.PRIMARY -> "Atualizar, parar ou Downloads"
                    }
                    BrowserToolbarEditEntry(action.id, label, action.mandatory)
                },
                initialOrder = toolbarLayout.visible.map { it.id },
                defaultOrder = BrowserToolbarCustomization.reset().visible.map { it.id },
                onSave = { order ->
                    editToolbar = false
                    if (!privateOpen && profileAvailable) {
                        toolbarLayout = BrowserToolbarCustomization.layout(order.mapNotNull { id -> actions.firstOrNull { it.id == id } })
                        profileSessionPreferences.edit().putString(BrowserToolbarCustomization.STORAGE_KEY,
                            BrowserToolbarCustomization.encode(toolbarLayout)).apply()
                    }
                },
                onDismiss = { editToolbar = false },
            )
        }

        val actionableCandidates = remember(candidates, captureDismissalUi, tab.url, mainFrameEpoch, privateOpen,
            activeTabId, activeProfileId) {
            if (captureDismissalUi == null) candidates else candidates.mapNotNull { choice ->
                // Hiding one source of a grouped rendition promotes the
                // next source instead of hiding the whole quality.
                val sources = (listOf(choice) + choice.alternates)
                    .filterNot { isCaptureHidden(tab.url, it.url) }
                sources.firstOrNull()?.copy(alternates = sources.drop(1))
            }
        }
        fun autoScrollContext() = BrowserAutoScroll.Context(
            tabId = activeTabId,
            profileId = activeProfileId,
            navigationEpoch = mainFrameEpoch.toLong(),
            visible = offlineCaptureReady() && browser.isAttachedToWindow && browser.isShown &&
                browser.hasWindowFocus() && !menu && !tab.home,
            resumed = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED),
            privateMode = privateOpen,
            fullscreen = fullscreen.active,
            scrollY = browser.scrollY,
            maxScrollY = if (browser.canScrollVertically(1)) browser.maxViewScrollY() else browser.scrollY,
        )
        fun pageJumpContext() = BrowserPageJumpPolicy.Context(
            activeTabId = activeTabId,
            activeProfileNormal = !privateOpen && profileAvailable,
            currentPageUrl = browser.url.orEmpty(),
            currentPageEpoch = mainFrameEpoch,
            liveWebView = offlineCaptureReady() && browser.isAttachedToWindow && browser.isShown &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED),
            isHome = tab.home,
            fullscreen = fullscreen.active,
            pageLoading = pageLoading,
            scrollY = browser.scrollY,
            maxScrollY = if (browser.canScrollVertically(1)) browser.maxViewScrollY() else browser.scrollY,
        )
        fun jumpPage(request: BrowserPageJumpPolicy.Request, destination: BrowserPageJumpPolicy.Destination) {
            val target = BrowserPageJumpPolicy.decide(request, pageJumpContext(), destination).targetY ?: return
            stopAutoScroll(BrowserAutoScroll.StopReason.USER_STOP)
            browser.scrollTo(browser.scrollX, target)
        }
        SideEffect {
            browser.onUserTouchStart = {
                if (pageCaptureJob?.isActive == true) stopPageCapture()
                if (autoScrollRunning || autoScrollPending != null) stopAutoScroll(BrowserAutoScroll.StopReason.USER_TOUCH)
            }
        }
        LaunchedEffect(autoScrollPending) {
            val requestedSpeed = autoScrollPending ?: return@LaunchedEffect
            // The speed dialog briefly owns window focus. Wait for the page to receive it again.
            repeat(8) {
                if (!browser.hasWindowFocus()) withFrameNanos { }
            }
            if (autoScrollPending != requestedSpeed) return@LaunchedEffect
            autoScrollPending = null
            autoScrollRunning = autoScroll.start(requestedSpeed, browser.resources.displayMetrics.density, autoScrollContext())
            if (!autoScrollRunning) {
                Toast.makeText(this@DownloadBrowserActivity, "Não há mais espaço para rolar nesta página.",
                    Toast.LENGTH_SHORT).show()
            }
        }
        LaunchedEffect(autoScrollRunning, mainFrameEpoch, activeTabId, activeProfileId) {
            if (!autoScrollRunning) return@LaunchedEffect
            var previous = withFrameNanos { it }
            while (autoScrollRunning && autoScroll.state == BrowserAutoScroll.State.RUNNING) {
                val now = withFrameNanos { it }
                val delta = autoScroll.advanceFrame((now - previous) / 1_000_000L, autoScrollContext())
                if (delta > 0) browser.scrollBy(0, delta)
                previous = now
            }
            autoScrollRunning = false
        }
        if (showAutoScroll && !privateOpen && activeProfileId == DEFAULT_BROWSER_PROFILE_ID) {
            BrowserAutoScrollDialog(autoScrollSpeed,
                BrowserAutoScroll.MIN_SPEED_DP_PER_SECOND..BrowserAutoScroll.MAX_SPEED_DP_PER_SECOND,
                onStart = { speed ->
                    showAutoScroll = false
                    autoScrollSpeed = speed
                    autoScrollPending = speed
                },
                onDismiss = { showAutoScroll = false },
            )
        }

        fun selectedTextCurrentPage() = BrowserSelectedTextSearch.CurrentPage(
            activeTabId, activeProfileId, mainFrameEpoch.toLong(),
            browser.url.takeIf { offlineCaptureReady() }, privateOpen,
        )

        SideEffect {
            browser.requestSelectedTextSearch = capture@{ mode ->
                if (selectedTextCaptureActive || selectedTextPreview != null) return@capture
                val current = selectedTextCurrentPage()
                val stamp = BrowserSelectedTextSearch.beginRequest(
                    current.tabId, current.profileId, current.navigationEpoch,
                    current.documentUrl, current.privateMode, explicitUserAction = true,
                ) ?: return@capture
                selectedTextCaptureActive = true
                browser.evaluateJavascript(BrowserSelectedTextSearch.extractionScript) { result ->
                    selectedTextCaptureActive = false
                    if (mainRenderer.gone || !BrowserSelectedTextSearch.isCurrentRequest(stamp, selectedTextCurrentPage())) return@evaluateJavascript
                    val selected = BrowserSelectedTextSearch.decodeWebViewResult(result)
                    if (selected == null) {
                        Toast.makeText(this@DownloadBrowserActivity, "Não há um trecho de texto compatível selecionado.",
                            Toast.LENGTH_SHORT).show()
                    } else {
                        mode.finish()
                        selectedTextPreview = stamp to selected
                    }
                }
            }
        }

        fun preparedPinSite(url: String?): BrowserHomeScreenShortcut.Prepared? {
            if (!pinSiteSupported || url == null || browser.url != url || activeTabId != tab.id ||
                !canRetainOfflineSource(url) ||
                DownloadAdvancedPreferences(this@DownloadBrowserActivity).enabled(AdvancedDownloadFlag.DISABLE_BROWSER_URLS)) return null
            return (BrowserHomeScreenShortcut.prepare(url, loaded = true, privateMode = privateOpen,
                profileId = activeProfileId, directDownload = false) as? BrowserHomeScreenShortcut.Eligibility.Eligible)?.prepared
        }

        fun offlineRevision(url: String, articleOnly: Boolean): OfflineRefreshNavigation? {
            val normalized = OfflinePageVersionPolicy.validatedSourceUrl(url)
            return offlineRefresh?.takeIf { pending ->
                pending.canCapture(activeProfileId, activeTabId, normalized,
                    !privateOpen && profileAvailable, canRetainOfflineSource(url), articleOnly)
            }
        }

        fun startReader() {
            val pageUrl = browser.url.orEmpty()
            val eligible = !privateOpen && !tab.home && !pageLoading &&
                tab.id == activeTabId && tab.url == pageUrl &&
                currentBrowserWebView === browser &&
                BrowserReaderPolicy.isHttpDocument(pageUrl)
            if (!eligible) {
                Toast.makeText(this@DownloadBrowserActivity,
                    "O modo de leitura só está disponível para páginas HTTP ou HTTPS carregadas.",
                    Toast.LENGTH_SHORT).show()
                return
            }
            val request = BrowserReaderRequest(tab.id, pageUrl, mainFrameEpoch)
            browser.evaluateJavascript(BrowserReaderExtractor.script) { raw ->
                if (!BrowserReaderPolicy.isCurrent(
                        request = request,
                        tabId = activeTabId,
                        pageUrl = browser.url.orEmpty(),
                        pageEpoch = mainFrameEpoch,
                        activeWebView = currentBrowserWebView === browser,
                        privateMode = privateOpen,
                    )) return@evaluateJavascript
                val extracted = BrowserReaderExtractor.decode(raw)
                if (extracted == null) {
                    Toast.makeText(this@DownloadBrowserActivity,
                        "Esta página não tem texto suficiente para o modo de leitura.",
                        Toast.LENGTH_SHORT).show()
                } else {
                    offlineArticleRequest = request
                    readerDocument = extracted
                }
            }
        }
        if (showAddressBarPlacement && !privateOpen && profileAvailable) {
            BrowserAddressBarPlacementDialog(
                placement = addressBarPlacement,
                onSelect = { placement ->
                    if (!privateOpen && profileAvailable) {
                        addressBarPlacement = placement
                        profileSessionPreferences.edit()
                            .putString(BrowserAddressBarPlacement.PREF, placement.preferenceValue).apply()
                    }
                    showAddressBarPlacement = false
                },
                onClose = { showAddressBarPlacement = false },
            )
        }
        fun splitSessionCurrent(session: BrowserSplitSession): Boolean =
            session.isCurrent(activeProfileId, activeTabId, currentBrowserWebView,
                !tab.home && !privateOpen && profileAvailable && !isFinishing && !isDestroyed) &&
                profileRepository.selectedProfileOrNull()?.id == session.profileId

        fun splitCanOpen(): Boolean =
            offlineCaptureReady() && error.isBlank() && !pageFocus && !fullscreen.active &&
                pendingOffer == null && pageCaptureJob == null &&
                profileRepository.selectedProfileOrNull()?.id == activeProfileId &&
                (activeProfileId == DEFAULT_BROWSER_PROFILE_ID || supportsNamedProfiles())

        splitAddressPrompt?.let { (owner, epoch) ->
            if (splitSessionCurrent(owner) && epoch == mainFrameEpoch && splitCanOpen()) {
                BrowserSplitAddressDialog(onDismiss = { splitAddressPrompt = null }) { address ->
                    splitAddressPrompt = null
                    if (splitSessionCurrent(owner) && epoch == mainFrameEpoch && splitCanOpen()) {
                        splitUsedServiceWorkers.set(true)
                        splitRequest = BrowserSplitRequest(owner, address)
                    }
                }
            }
        }
        LaunchedEffect(mainFrameEpoch) {
            if (splitAddressPrompt?.second != mainFrameEpoch) splitAddressPrompt = null
        }
        val activeSplit = splitRequest?.takeIf {
            splitSessionCurrent(it.session) && !pageFocus && !fullscreen.active
        }
        val openSmartDownloads: () -> Unit = openSmartDownloads@{
            if (!protectionReady || preparingSiteDownload) return@openSmartDownloads

                        if (tab.home) {
                            startReiVexPane(this@DownloadBrowserActivity, Intent(this@DownloadBrowserActivity, DownloadsActivity::class.java))
                            return@openSmartDownloads
                        }
                        if (!browserDownloadsEnabled) {
                            Toast.makeText(this@DownloadBrowserActivity,
                                "Captura, consulta e encaminhamento de downloads só estão disponíveis no perfil padrão.",
                                Toast.LENGTH_LONG).show()
                            return@openSmartDownloads
                        }
                    if (!detectionAllowed(browser.url)) {
                        menu = false
                        showDetectionRules = true
                        return@openSmartDownloads
                    }
                    refreshCandidates(immediate = true)
                    discoveryGeneration++
                    hlsJobs.forEach {it.cancel()};hlsJobs.clear();inspectedHls.clear();discoveringHls=0
                    discoveryRequested=true
                    val generation=discoveryGeneration
                    cancelDelayedMediaScans()
                    discoverHls()
                    browser.evaluateJavascript("""
                        (() => {
                          window.__reiScanPlayers && window.__reiScanPlayers(true);
                          const headings=Array.from(document.querySelectorAll('h1,h2,.entry-title,.post-title')).slice(0,30);
                          const episode=/(?:epis[oó]dio|episode|ep)[\s._-]*\d+|(?:dublado|legendado)\s+\d+\s*$/i;
                          const heading=headings.find(h=>h.getClientRects().length && episode.test(h.textContent||''));
                          return heading ? heading.textContent.trim().slice(0,240) : document.title;
                        })()
                    """.trimIndent()) { raw ->
                        val detected=runCatching {JSONArray("[$raw]").optString(0)}.getOrDefault("")
                        if(mainRenderer.gone || web !== browser || generation!=discoveryGeneration || !detectionAllowed(browser.url)) return@evaluateJavascript
                        if(detected.isNotBlank())title=detected
                        delayedMediaScans += scope.launch {
                            delay(700)
                            if (web === browser && !mainRenderer.gone && generation == discoveryGeneration) {
                                discoverHls(); refreshCandidates(immediate = true); showMedia = true
                            }
                        }
                        // Update the open list if a same-origin HLS master finishes later.
                        delayedMediaScans += scope.launch {
                            delay(2600)
                            if (web === browser && !mainRenderer.gone && showMedia && generation == discoveryGeneration) {
                                discoverHls(); refreshCandidates(immediate = true)
                            }
                        }
                    }
        }
        val appCanvas = MaterialTheme.colorScheme.background
        DisposableEffect(tab.home, appCanvas) {
            val bars = if (tab.home) WindowCompat.getInsetsController(window, window.decorView) else null
            val previous = bars?.isAppearanceLightStatusBars
            if (bars != null) bars.isAppearanceLightStatusBars = false
            onDispose { if (bars != null && previous != null) bars.isAppearanceLightStatusBars = previous }
        }
        Surface(Modifier.fillMaxSize(), color = if (tab.home) androidx.compose.ui.graphics.Color.Black
            else MaterialTheme.colorScheme.background) {
            // Move the existing chrome, not the WebView or a second address field.
            val addressSlot = remember { movableContentOf<@Composable () -> Unit> { content -> content() } }
            val addressChrome: @Composable () -> Unit = {
                BrowserAddressBar(
                    address = address,
                    onAddressChange = { address = it },
                    onGo = {
                        val destination = BrowserAddress.resolve(address, searchEngine, customSearchTemplate.takeIf { customSearchEnabled })
                        if (destination == null) error = "Endereço inválido"
                        else {
                            error = ""
                            tab.home = false
                            focusManager.clearFocus()
                            browser.onResume()
                            navigate { loadNormalPage(browser, destination) }
                        }
                    },
                    onAddressFocus = { addressFocused = it },
                    centeredHome = tab.home,
                    httpsLoaded = !tab.home && committedOrigin != null &&
                        committedOrigin == BrowserPrivacyPolicy.secureOrigin(tab.url) && error.isBlank(),
                ) {
                    BadgedBox(badge = {
                        if (!tab.home) BrowserDiscoveryBadge.text(actionableCandidates.size)?.let { count ->
                            Badge { Text(count) }
                        }
                    }) { IconButton(enabled=protectionReady && !preparingSiteDownload,onClick = openSmartDownloads) { if(preparingSiteDownload)CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp)
                    else Icon(Icons.Outlined.Download, BrowserDiscoveryBadge.description(tab.home, actionableCandidates.size)) } }
                    Box {
                        IconButton(onClick={
                            menuSection = BrowserApprovedMenuSection.ROOT; menu = true
                        }) {
                            Icon(Icons.Outlined.MoreVert,"Menu do navegador")
                        }
                        BrowserApprovedDropdown(expanded = menu, onDismissRequest = {
                            menu = false
                            menuSection = BrowserApprovedMenuSection.ROOT
                        }) {
                            if (menuSection == BrowserApprovedMenuSection.ROOT) {
                                if (tab.home && !privateOpen && profileAvailable) DropdownMenuItem(
                                    text = { Text("Recentes") },
                                    leadingIcon = { Icon(Icons.Outlined.History, null) },
                                    onClick = { menu = false; browsingLibrary = BrowserLibrarySection.HISTORY },
                                )
                                BrowserMenuLabel("PÁGINA ATUAL")
                                DropdownMenuItem(text = { Text(if (pageLoading) "Parar carregamento" else "Atualizar") },
                                    enabled = !tab.home,
                                    leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                                    onClick = { menu = false; toolbarPrimary() })
                                if (!tab.home) validatedBrowserPage(tab.url)?.let { url ->
                                    DropdownMenuItem(text = { Text("Compartilhar") },
                                        leadingIcon = { Icon(Icons.Outlined.Share, null) },
                                        onClick = { menu = false; shareWebAddress(url) })
                                }
                                if (!tab.home && tab.url.startsWith("http")) {
                                    val saved = favorites.any { it.url == tab.url }
                                    DropdownMenuItem(text = { Text(if (saved) "Remover dos favoritos" else "Adicionar aos favoritos") },
                                        leadingIcon = { Icon(Icons.Outlined.Star, null) },
                                        onClick = {
                                            menu = false
                                            startPageStore.toggleFavorite(BrowserStartLink(tab.url, tab.title))
                                            favorites = startPageStore.favorites()
                                        })
                                }
                                if (desktopUA != null) DropdownMenuItem(
                                    text = { Text(if (tab.desktopMode) "Versão móvel" else "Versão para computador") },
                                    leadingIcon = { Icon(Icons.Outlined.DesktopWindows, null) },
                                    enabled = !pageLoading,
                                    onClick = {
                                        menu = false
                                        val wasLoading = pageLoading
                                        tab.desktopModeOverride = !tab.desktopMode
                                        applySiteDisplayPreference(browser, browser.url.orEmpty())
                                        if (!tab.home && !wasLoading && browser.url != null) navigate { reloadNormalPage(browser) }
                                    },
                                )
                                HorizontalDivider()
                                DropdownMenuItem(text = { Text("Download Inteligente") },
                                    leadingIcon = { Icon(Icons.Outlined.Download, null) },
                                    trailingIcon = { Icon(Icons.Outlined.ChevronRight, null) },
                                    enabled = !tab.home && protectionReady && !preparingSiteDownload,
                                    onClick = { menu = false; openSmartDownloads() })
                                HorizontalDivider()
                                BrowserApprovedMenuSectionItem("Guias e histórico", Icons.Outlined.Layers) {
                                    menuSection = BrowserApprovedMenuSection.TABS
                                }
                                BrowserApprovedMenuSectionItem("Sessão privada", Icons.Outlined.VisibilityOff) {
                                    menu = false
                                    if (privateSupported) {
                                        activeBlockToken.set(null)
                                        blockCounter.activate(null)
                                        captureTab()
                                        clearGuideCollection()
                                        privateOpen = true
                                    } else privacyNotice = true
                                }
                                if (!tab.home) BrowserApprovedMenuSectionItem("Ferramentas da página", Icons.Outlined.Build) {
                                    menuSection = BrowserApprovedMenuSection.PAGE
                                }
                                BrowserApprovedMenuSectionItem("Configurações", Icons.Outlined.Settings) {
                                    menuSection = BrowserApprovedMenuSection.PREFERENCES
                                }
                            }
                            if (menuSection == BrowserApprovedMenuSection.TABS) {
                            BrowserApprovedMenuBack("Guias e histórico") { menuSection = BrowserApprovedMenuSection.ROOT }
                            BrowserMenuLabel("Navegação")
                            DropdownMenuItem(text={Text("Nova guia")},leadingIcon={Icon(Icons.Filled.Add,null)},
                                onClick={menu=false;captureTab();onNewTab()})
                            if (!privateOpen && profileAvailable) DropdownMenuItem(
                                text = { Text("Duplicar guia") },
                                onClick = {
                                    menu = false
                                    duplicatePlan = prepareDuplicate()
                                    if (duplicatePlan == null) duplicateUnavailable()
                                },
                            )
                            if (!privateOpen && profileAvailable) DropdownMenuItem(
                                text = { Text("Ler endereço de QR code") },
                                enabled = activeTabId == tab.id && currentBrowserWebView === browser &&
                                    qrCaptureContext == null && !qrDecoding,
                                onClick = { menu = false; startQrReader() },
                            )
                            DropdownMenuItem(
                                text = { Text("Perfil: ${currentProfile.label}") },
                                onClick = { menu = false; showProfileDialog = true },
                            )
                            if (!privateOpen && profileAvailable) DropdownMenuItem(
                                text = { Text("Credenciais do perfil atual") },
                                onClick = { menu = false; showCredentialVault = true },
                            )
                            if (!browserDownloadsEnabled) DropdownMenuItem(
                                text = { Text("Downloads desativados neste perfil") },
                                onClick = {
                                    menu = false
                                    Toast.makeText(this@DownloadBrowserActivity,
                                        "Captura, consulta e encaminhamento autenticado só estão disponíveis no perfil padrão.",
                                        Toast.LENGTH_LONG).show()
                                },
                            )
                            if (canReopenTab) {
                                DropdownMenuItem(text={Text("Reabrir guia fechada")},onClick={menu=false;captureTab();onReopenTab()})
                                DropdownMenuItem(text = { Text("Guias fechadas recentemente") },
                                    onClick = { menu = false; showRecentlyClosed = true })
                            }
                            if (!privateOpen && profileAvailable) DropdownMenuItem(
                                text = { Text("Buscar neste navegador") },
                                onClick = { menu = false; searchWorkspace = activeProfileId },
                            )
                            DropdownMenuItem(text={Text("Histórico")},onClick={menu=false;browsingLibrary=BrowserLibrarySection.HISTORY})
                                if (!privateOpen && profileAvailable) {
                                    DropdownMenuItem(text = { Text("Voltar no histórico desta guia") },
                                        enabled = !tab.home && backAvailable && !pageLoading && !mainFrameFailed,
                                        onClick = { menu = false; showTabHistory(BrowserTabHistoryDirection.BACK) })
                                    DropdownMenuItem(text = { Text("Avançar no histórico desta guia") },
                                        enabled = !tab.home && forwardAvailable && !pageLoading && !mainFrameFailed,
                                        onClick = { menu = false; showTabHistory(BrowserTabHistoryDirection.FORWARD) })
                                }
                            DropdownMenuItem(text={Text("Favoritos")},onClick={menu=false;browsingLibrary=BrowserLibrarySection.FAVORITES})
                            DropdownMenuItem(text={Text("Biblioteca offline")}, onClick={
                                menu = false
                                onOpenOffline(null)
                            })
                            }
                            if (menuSection == BrowserApprovedMenuSection.PREFERENCES) {
                            BrowserApprovedMenuBack("Configurações") { menuSection = BrowserApprovedMenuSection.ROOT }
                            BrowserMenuLabel("Preferências")
                            if (!privateOpen && profileAvailable) {
                                DropdownMenuItem(text = { Text("Personalizar barra inferior") }, onClick = {
                                    menu = false
                                    editToolbar = true
                                })
                                toolbarLayout.hidden.forEach { action ->
                                    when (action) {
                                        BrowserToolbarCustomization.Action.FORWARD -> DropdownMenuItem(
                                            text = { Text("Avançar página") }, enabled = forwardAvailable && !tab.home,
                                            onClick = { menu = false; toolbarForward() },
                                        )
                                        BrowserToolbarCustomization.Action.HOME -> DropdownMenuItem(
                                            text = { Text("Início do navegador") }, onClick = { menu = false; toolbarHome() },
                                        )
                                        BrowserToolbarCustomization.Action.TABS -> DropdownMenuItem(
                                            text = { Text("Abrir guias") }, onClick = { menu = false; toolbarTabs() },
                                        )
                                        BrowserToolbarCustomization.Action.PRIMARY -> DropdownMenuItem(
                                            text = { Text(when {
                                                tab.home -> "Downloads"
                                                pageLoading -> "Parar carregamento"
                                                else -> "Atualizar página"
                                            }) },
                                            onClick = { menu = false; toolbarPrimary() },
                                        )
                                        BrowserToolbarCustomization.Action.BACK -> Unit
                                    }
                                }
                            }
                            if (!privateOpen && profileAvailable) DropdownMenuItem(
                                text = { Text(if (toolbarSwipeEnabled) "Desativar deslize entre guias" else "Ativar deslize entre guias") },
                                onClick = {
                                    menu = false
                                    toolbarSwipeEnabled = !toolbarSwipeEnabled
                                    profileSessionPreferences.edit().putBoolean(BROWSER_TOOLBAR_SWIPE_PREF, toolbarSwipeEnabled).apply()
                                },
                            )
                            if (!privateOpen && profileAvailable) DropdownMenuItem(
                                text = { Text("Gerenciador de sites") },
                                onClick = {
                                    menu = false
                                    siteManagerOrigin = null
                                    siteManagerError = null
                                    showSiteManager = true
                                },
                            )
                            DropdownMenuItem(text={Text("Visualização de sites")},onClick={menu=false;showAppearance=true})
                            if (!privateOpen && profileAvailable) DropdownMenuItem(
                                text = { Text("Posição da barra de endereço") },
                                onClick = { menu = false; showAddressBarPlacement = true },
                            )
                            DropdownMenuItem(text={Text("Bloqueio de anúncios")},onClick={menu=false;showSettings=true})
                            if (!privateOpen && profileAvailable) DropdownMenuItem(
                                text = { Text("Filtros de anúncios deste site") },
                                onClick = { menu = false; showSiteAdExceptions = true },
                            )
                            DropdownMenuItem(text={Text("Mecanismo de pesquisa")},onClick={menu=false;chooseSearchEngine=true})
                            DropdownMenuItem(text={Text("Página inicial")},onClick={menu=false;chooseHome=true})
                            if (!privateOpen && profileAvailable) DropdownMenuItem(
                                text = { Text(if (blockThirdPartyCookies) "Permitir cookies de terceiros" else "Bloquear cookies de terceiros") },
                                onClick = {
                                    menu = false
                                    val applied = updateProfileCookies(!blockThirdPartyCookies)
                                    Toast.makeText(this@DownloadBrowserActivity,
                                        if (applied) "Preferência deste perfil atualizada. Recarregue se necessário."
                                        else "Não foi possível aplicar a preferência deste perfil.", Toast.LENGTH_SHORT).show()
                                },
                            )
                            DropdownMenuItem(text={Text("Priorizar HTTPS")},onClick={menu=false;showHttpsSettings=true})
                            DropdownMenuItem(text={Text("Permissões de sites")},onClick={menu=false;popupSettings=true})
                            DropdownMenuItem(
                                text = { Text("Compatibilidade do WebView") },
                                onClick = { menu = false; showWebViewDiagnostics = true },
                            )
                            if (browserHomeUrl != null) DropdownMenuItem(text={Text("Abrir ferramentas do navegador")},onClick={
                                menu=false;captureTab();onOpenLinkTab("")
                            })
                            }
                            if (menuSection == BrowserApprovedMenuSection.PAGE) {
                            BrowserApprovedMenuBack("Ferramentas da página") { menuSection = BrowserApprovedMenuSection.ROOT }
                            if (!tab.home) {
                                BrowserMenuLabel("Página atual")
                                if (!privateOpen && profileAvailable && activeBlockToken.get() != null) DropdownMenuItem(
                                    text = { Text("Pedidos bloqueados nesta página") },
                                    enabled = currentBrowserWebView === browser,
                                    onClick = {
                                        menu = false
                                        blockedRequestSnapshot = blockCounter.count(activeBlockToken.get())
                                    },
                                )
                                val connectionUrl = browser.url.orEmpty()
                                val connectionEligible = BrowserConnectionDetailsPolicy.origin(connectionUrl) != null
                                if (!privateOpen) DropdownMenuItem(
                                    text = { Text("Informações da conexão") },
                                    enabled = connectionEligible && profileAvailable &&
                                        !pageLoading && !mainFrameFailed && error.isBlank() &&
                                        currentBrowserWebView === browser && browser.isShown &&
                                        activeTabId == tab.id && tab.id in committedNormalTabs &&
                                        tab.url == connectionUrl,
                                    onClick = {
                                        menu = false
                                        if (!privateOpen && connectionEligible && profileAvailable &&
                                            !pageLoading && !mainFrameFailed && error.isBlank() &&
                                            currentBrowserWebView === browser && browser.isShown &&
                                            activeTabId == tab.id && tab.id in committedNormalTabs &&
                                            tab.url == connectionUrl && browser.url == connectionUrl) {
                                            val url = connectionUrl
                                            val certificate = if (BrowserPrivacyPolicy.secureOrigin(url) != null)
                                                runCatching { browser.certificate }.getOrNull() else null
                                            fun date(value: java.util.Date?): String? = value?.let {
                                                java.text.DateFormat.getDateTimeInstance().format(it)
                                            }
                                            val facts = certificate?.let { cert -> BrowserCertificateFacts(
                                                subject = runCatching { cert.issuedTo?.dName }.getOrNull(),
                                                issuer = runCatching { cert.issuedBy?.dName }.getOrNull(),
                                                validFrom = runCatching { date(cert.validNotBeforeDate) }.getOrNull(),
                                                validUntil = runCatching { date(cert.validNotAfterDate) }.getOrNull(),
                                            ) }
                                            BrowserConnectionDetailsPolicy.inspect(url, facts)?.let { details ->
                                                connectionSheet = BrowserConnectionSheet(url, mainFrameEpoch, browser, details)
                                            }
                                        }
                                    },
                                )
                                if (browserDownloadsEnabled && BrowserPrivacyPolicy.secureOrigin(tab.url) != null) DropdownMenuItem(
                                    text = { Text("Detecção de downloads neste site") },
                                    enabled = !pageLoading && currentBrowserWebView === browser && tab.id in committedNormalTabs,
                                    onClick = { menu = false; showDetectionRules = true },
                                )
                                if (browserVaultFill.ready(credentialPage())) DropdownMenuItem(
                                    text = { Text("Preencher senha do cofre") },
                                    enabled = vaultJob == null && vaultPending == null && pageCaptureJob == null,
                                    onClick = {
                                        menu = false
                                        if (vaultJob == null && vaultPending == null && pageCaptureJob == null) {
                                            val requested = credentialPage()
                                            launchVaultWork {
                                                vaultPending = browserVaultFill.probe(::credentialPage)
                                                if (vaultPending == null && requested != null && credentialPage() == requested)
                                                    Toast.makeText(this@DownloadBrowserActivity,
                                                        "Não há um formulário de login compatível visível neste site.", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    },
                                )
                                BrowserPrivacyPolicy.secureOrigin(tab.url)?.let { site ->
                                    DropdownMenuItem(
                                        text = { Text("Controles deste site") },
                                        enabled = !pageLoading && !mainFrameFailed && !privateOpen && profileAvailable &&
                                            currentBrowserWebView === browser && tab.id in committedNormalTabs &&
                                            BrowserPrivacyPolicy.secureOrigin(browser.url.orEmpty()) == site,
                                        onClick = {
                                            menu = false
                                            siteDisplaySelection = site
                                        },
                                    )
                                }
                                if (detectionAllowed(tab.url)) DropdownMenuItem(
                                    text = { Text("Selecionar imagens") },
                                    enabled = !pageLoading && currentBrowserWebView === browser &&
                                        BrowserReaderPolicy.isHttpDocument(browser.url.orEmpty()),
                                    onClick = { menu = false; startImageGallery() },
                                )
                                if (activeProfileId == DEFAULT_BROWSER_PROFILE_ID && activeGuideDocument() != null)
                                    DropdownMenuItem(
                                        text = { Text(if (collectingGuideLinks) "Coletando links…" else "Coletar links desta guia") },
                                        enabled = !collectingGuideLinks,
                                        onClick = { menu = false; collectCurrentGuideLinks() },
                                    )
                                DropdownMenuItem(
                                    text = { Text(if (translationUi.translated) "Voltar ao original" else "Traduzir página") },
                                    enabled = !pageLoading && !mainFrameFailed && !privateOpen &&
                                        currentBrowserWebView === browser && tab.url == browser.url.orEmpty() &&
                                        BrowserTranslationPolicy.isEligibleUrl(browser.url.orEmpty()),
                                    onClick = {
                                        menu = false
                                        if (translationUi.translated) {
                                            translationController.restoreOriginal()
                                        } else {
                                            val request = BrowserTranslationRequest(tab.id, activeProfileId,
                                                browser.url.orEmpty(), mainFrameEpoch)
                                            browser.evaluateJavascript("(document.documentElement.lang || '').slice(0, 35)") { raw ->
                                                if (BrowserTranslationPolicy.isCurrent(
                                                        request, activeTabId, activeProfileId, browser.url.orEmpty(),
                                                        mainFrameEpoch, currentBrowserWebView === browser,
                                                        privateOpen || tab.home, pageLoading || mainFrameFailed,
                                                    )
                                                ) {
                                                    val lang = runCatching { JSONArray("[$raw]").optString(0) }.getOrDefault("")
                                                    translationController.open(request, lang)
                                                }
                                            }
                                        }
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Modo de leitura") },
                                    enabled = !pageLoading && currentBrowserWebView === browser &&
                                        BrowserReaderPolicy.isHttpDocument(browser.url.orEmpty()),
                                    onClick = { menu = false; startReader() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Imprimir ou salvar PDF") },
                                    enabled = !pageLoading && currentBrowserWebView === browser &&
                                        BrowserReaderPolicy.isHttpDocument(browser.url.orEmpty()),
                                    onClick = { menu = false; printCurrentPage() },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (activeSplit == null) "Abrir tela dividida" else "Fechar tela dividida") },
                                    enabled = activeSplit != null || splitCanOpen(),
                                    onClick = {
                                        menu = false
                                        if (activeSplit != null) closeSplit()
                                        else if (splitCanOpen()) {
                                            splitAddressPrompt = BrowserSplitSession(activeProfileId, tab.id, browser) to mainFrameEpoch
                                        }
                                    },
                                )
                                if (Build.VERSION.SDK_INT >= 26) DropdownMenuItem(
                                    text = { Text(if (pageCaptureJob?.isActive == true)
                                        "Capturando a página…" else "Salvar página inteira em PNG") },
                                    enabled = pageCaptureAllowed() && pageCaptureJob == null &&
                                        pageCaptureRequest == null && pageCaptureDocument() != null,
                                    onClick = {
                                        val request = pageCaptureDocument()
                                        menu = false
                                        if (request != null && pageCaptureAllowed() &&
                                            pageCaptureRequest == null && pageCaptureJob == null) {
                                            pageCaptureRequest = request
                                            try {
                                                pageCapturePicker.launch("Página-ReiVex.png")
                                            } catch (_: Exception) {
                                                pageCaptureRequest = null
                                                Toast.makeText(this@DownloadBrowserActivity,
                                                    "Não foi possível abrir o seletor de destino.", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(when {
                                        savingOfflinePage -> "Salvando para ler offline…"
                                        offlineRevision(browser.url.orEmpty(), false) != null -> "Salvar nova versão offline"
                                        else -> "Salvar para ler offline"
                                    }) },
                                    enabled = !pageLoading && !savingOfflinePage && offlineSite(tab.url) != null,
                                    onClick = {
                                        menu = false
                                        if (!savingOfflinePage) {
                                            val sourceUrl = browser.url.orEmpty()
                                            val workspace = browserWorkspaceKey
                                            val version = offlineRevision(sourceUrl, false)
                                            val retainSource = canRetainOfflineSource(sourceUrl)
                                            val epoch = mainFrameEpoch
                                            savingOfflinePage = true
                                            scope.launch {
                                                try {
                                                    saveBrowserOfflinePage(browser, workspace, retainSource, version?.parentPageId) {
                                                        currentBrowserWebView === browser && browser.url == sourceUrl &&
                                                            mainFrameEpoch == epoch && activeProfileId == workspace &&
                                                            (version == null || (offlineRefresh == version && offlineCaptureReady()))
                                                    }
                                                    if (version != null && offlineRefresh == version) offlineRefresh = null
                                                    Toast.makeText(this@DownloadBrowserActivity,
                                                        if (version == null) "Página salva na biblioteca offline" else "Nova versão salva. A cópia anterior foi mantida.",
                                                        Toast.LENGTH_SHORT).show()
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (_: OfflineLimitException) {
                                                    Toast.makeText(this@DownloadBrowserActivity,
                                                        "Página grande demais ou biblioteca offline cheia.", Toast.LENGTH_LONG).show()
                                                } catch (_: Exception) {
                                                    Toast.makeText(this@DownloadBrowserActivity,
                                                        "Não foi possível salvar esta página.", Toast.LENGTH_LONG).show()
                                                } finally {
                                                    savingOfflinePage = false
                                                }
                                            }
                                        }
                                    },
                                )
                                if (!privateOpen && profileAvailable) {
                                    val request = BrowserPageJumpPolicy.Request(tab.id, tab.url, mainFrameEpoch)
                                    DropdownMenuItem(
                                        text = { Text("Ir ao início da página") },
                                        enabled = BrowserPageJumpPolicy.decide(request, pageJumpContext(), BrowserPageJumpPolicy.Destination.TOP).allowed,
                                        onClick = { menu = false; jumpPage(request, BrowserPageJumpPolicy.Destination.TOP) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Ir ao fim da página") },
                                        enabled = BrowserPageJumpPolicy.decide(request, pageJumpContext(), BrowserPageJumpPolicy.Destination.BOTTOM).allowed,
                                        onClick = { menu = false; jumpPage(request, BrowserPageJumpPolicy.Destination.BOTTOM) },
                                    )
                                }
                                if (activeProfileId == DEFAULT_BROWSER_PROFILE_ID && !privateOpen) {
                                    DropdownMenuItem(
                                        text = { Text("Rolagem automática") },
                                        enabled = offlineCaptureReady() && browser.canScrollVertically(1),
                                        onClick = {
                                            menu = false
                                            stopAutoScroll(BrowserAutoScroll.StopReason.USER_STOP)
                                            if (offlineCaptureReady()) showAutoScroll = true
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Encontrar na página") },
                                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                                    onClick = { menu = false; showPageFind = true },
                                )
                            }
                            if (!tab.home) {
                                DropdownMenuItem(
                                    text = { Text("Abrir Downloads") },
                                    onClick = { menu = false; startReiVexPane(this@DownloadBrowserActivity, Intent(this@DownloadBrowserActivity, DownloadsActivity::class.java)) },
                                )
                                validatedBrowserPage(tab.url)?.let { url ->
                                    if (!pageFocus) DropdownMenuItem(
                                        text = { Text("Foco na página") },
                                        enabled = BrowserPageFocusPolicy.canEnter(
                                            privateMode = privateOpen,
                                            profileAvailable = profileAvailable,
                                            tabIsActive = activeTabId == tab.id && currentBrowserWebView === browser,
                                            pageCommitted = tab.id in committedNormalTabs,
                                            pageUrl = browser.url?.takeIf { it == url },
                                            loading = pageLoading,
                                            failed = mainFrameFailed || error.isNotBlank(),
                                            videoFullscreen = fullscreen.active,
                                        ),
                                        onClick = {
                                            menu = false
                                            if (BrowserPageFocusPolicy.canEnter(
                                                    privateMode = privateOpen,
                                                    profileAvailable = profileAvailable,
                                                    tabIsActive = activeTabId == tab.id && currentBrowserWebView === browser,
                                                    pageCommitted = tab.id in committedNormalTabs,
                                                    pageUrl = browser.url?.takeIf { it == url },
                                                    loading = pageLoading,
                                                    failed = mainFrameFailed || error.isNotBlank(),
                                                    videoFullscreen = fullscreen.active,
                                                )
                                            ) {
                                                stopAutoScroll(BrowserAutoScroll.StopReason.USER_STOP)
                                                pageFocusEpoch = mainFrameEpoch
                                                pageFocus = true
                                            }
                                        },
                                    )
                                    DropdownMenuItem(text={Text("Copiar endereço")},onClick={
                                        menu=false
                                        copyWebAddress(url)
                                    })
                                    if (BrowserPageQrPolicy.canReveal(url, privateOpen)) DropdownMenuItem(
                                        text = { Text("QR code da página") },
                                        enabled = !pageLoading && !mainFrameFailed && currentBrowserWebView === browser &&
                                            browser.url == url && tab.id in committedNormalTabs,
                                        onClick = {
                                            menu = false
                                            if (!privateOpen && profileAvailable && !tab.home && !pageLoading &&
                                                !mainFrameFailed && activeTabId == tab.id && currentBrowserWebView === browser &&
                                                browser.url == url && tab.id in committedNormalTabs
                                            ) pageQrRequest = BrowserPageQrRequest(tab.id, activeProfileId, mainFrameEpoch, url)
                                        },
                                    )
                                    if (preparedPinSite(url) != null) DropdownMenuItem(
                                        text = { Text("Adicionar à tela inicial") },
                                        enabled = !pinSiteInFlight,
                                        onClick = {
                                            menu = false
                                            if (!pinSiteInFlight && preparedPinSite(url) != null) {
                                                pinSiteRequest = BrowserReaderRequest(tab.id, url, mainFrameEpoch)
                                            }
                                        },
                                    )
                                    val cleanLink = BrowserSharePrivacy.stripTrackingParameters(url)
                                    if (cleanLink != url) DropdownMenuItem(text={Text("Compartilhar link limpo")},onClick={
                                        menu=false
                                        shareWebAddress(cleanLink)
                                    })
                                }
                            }
                            }
                        }
                    }
                }
                if (showPageFind && !tab.home) {
                    LaunchedEffect(Unit) { findFocus.requestFocus() }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = findQuery,
                            onValueChange = { findQuery = it.take(256) },
                            label = { Text("Encontrar na página") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                            keyboardActions = KeyboardActions(onSearch = {
                                stepPageFind(true)
                            }),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                                focusedLabelColor = MaterialTheme.colorScheme.primary,
                                cursorColor = MaterialTheme.colorScheme.primary,
                            ),
                            modifier = Modifier.weight(1f).focusRequester(findFocus),
                        )
                        IconButton(enabled = findReady && findCount > 0, onClick = { stepPageFind(false) }) {
                            Icon(Icons.Filled.KeyboardArrowUp,"Ocorrência anterior")
                        }
                        IconButton(enabled = findReady && findCount > 0, onClick = { stepPageFind(true) }) {
                            Icon(Icons.Filled.KeyboardArrowDown,"Próxima ocorrência")
                        }
                        IconButton(onClick = ::closePageFind) { Icon(Icons.Filled.Close,"Fechar busca na página") }
                    }
                    if (findReady) Text(
                        if (findCount == 0) "Nenhuma ocorrência" else "${findActive + 1} de $findCount",
                        Modifier.padding(start = 16.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                BrowserPageProgress(progress, loading = progress in 1..99 && !tab.home)
                if (error.isNotBlank()) Text(
                    error, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                )
                if (!browserDownloadsEnabled && !tab.home) Text(
                    "Downloads indisponíveis: a sessão deste perfil não pôde ser aberta.",
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                if (!tab.home && !pageFocus && addressBarPlacement == BrowserAddressBarPlacement.TOP) addressSlot(addressChrome)
                // Use one movable address field; only the initial page overrides its saved position.
                if (tab.home) {
                    BrowserCenteredHome(modifier = Modifier.weight(1f)) { addressSlot(addressChrome) }
                } else if (!protectionReady) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else Box(Modifier.weight(1f).fillMaxWidth()) {
                    BrowserSplitViewport(
                        modifier = Modifier.fillMaxSize(),
                        secondary = activeSplit?.let { split ->
                            {
                                BrowserSplitPanel(
                                    request = split,
                                    preferences = BrowserSplitPreferences(blockThirdPartyCookies, defaultDesktop, mobileUA,
                                        desktopUA, pageTextScale, siteDisplayPreferences, siteImagePreferences,
                                        siteTextScalePreferences, pageDarkening, siteJavaScriptOrigins, siteThirdPartyCookieOrigins,
                                        customUserAgent = customBrowserUserAgent.takeIf { tab.headers.isEmpty() }),
                                    sessionCurrent = { splitSessionCurrent(split.session) },
                                    bindProfile = bind@{ secondary ->
                                        if (!splitSessionCurrent(split.session)) return@bind null
                                        val name = if (split.session.profileId == DEFAULT_BROWSER_PROFILE_ID) null
                                            else profileRepository.profile(split.session.profileId)?.webViewName
                                                ?: return@bind null
                                        bindBrowserSplitProfile(browser, secondary, name)
                                    },
                                    onClose = ::closeSplit,
                                )
                            }
                        },
                    ) {
                        Column(Modifier.fillMaxSize()) {
                            if (activeSplit != null) Text(
                                "Painel principal",
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelLarge,
                            )
                            AndroidView(factory = { browser }, modifier = Modifier.weight(1f).fillMaxWidth())
                        }
                    }
                    if (pageFocus) Button(
                        onClick = { pageFocus = false },
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                    ) { Text("Sair do foco") }
                }
                if (autoScrollRunning && !pageFocus) {
                    TextButton(
                        onClick = { stopAutoScroll(BrowserAutoScroll.StopReason.USER_STOP) },
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    ) { Text("Parar rolagem") }
                }
                if (!tab.home && !pageFocus && addressBarPlacement == BrowserAddressBarPlacement.BOTTOM) addressSlot(addressChrome)
                if (!pageFocus && toolbarSwipeEnabled && !privateOpen && profileAvailable && !keyboardVisible &&
                    !addressFocused && tabs.size > 1 && !menu && !editToolbar && !showPageFind &&
                    !fullscreen.active && pendingOffer == null) {
                    BrowserToolbarSwipeStrip(tabs.map(BrowserTab::id), tab.id, onSwitch = { target ->
                        if (toolbarSwipeEnabled && !keyboardVisible && !addressFocused && !menu &&
                            !editToolbar && !showPageFind && pendingOffer == null && !fullscreen.active) {
                            captureTab()
                            onSwitchAdjacentTab(target)
                        }
                    })
                }
                if (!pageFocus && !keyboardVisible) ReiVexPreservedBrowserNavigationChrome {
                    BrowserNavigationBar(
                        canBack = backAvailable || (tab.home && tab.url.isNotBlank()),
                        canForward = forwardAvailable && !tab.home,
                        tabCount = tabs.size,
                        home = tab.home,
                        loading = pageLoading,
                        onBack = ::toolbarBack,
                        onForward = ::toolbarForward,
                        onHome = ::toolbarHome,
                        onTabs = ::toolbarTabs,
                        onAction = ::toolbarPrimary,
                        layout = toolbarLayout,
                        onBackLongClick = if (!privateOpen && profileAvailable && !tab.home) ({ showTabHistory(BrowserTabHistoryDirection.BACK) }) else null,
                        onForwardLongClick = if (!privateOpen && profileAvailable && forwardAvailable) ({ showTabHistory(BrowserTabHistoryDirection.FORWARD) }) else null,
                    )
                }
            }
        }
        val offer=pendingOffer
        if(offer!=null) key(offer.url,offer.filename) {
            var choosingReplacement by remember { mutableStateOf(false) }
            var replacementChoice by remember { mutableStateOf<DownloadItem?>(null) }
            var eligibleTasks by remember { mutableStateOf<List<DownloadItem>?>(null) }
            var listError by remember { mutableStateOf(false) }
            LaunchedEffect(choosingReplacement) {
                if(choosingReplacement) {
                    eligibleTasks=null
                    listError=false
                    try {
                        eligibleTasks=withContext(Dispatchers.IO) {
                            downloadStore.all().filter { task ->
                                BrowserLinkRenewalPolicy.canReplace(task.state) &&
                                    (runCatching { downloadStore.sessionBinding(task) }.getOrNull()
                                        ?.let { binding -> binding.workspaceId == offer.workspaceId &&
                                            (offer.workspaceId == DEFAULT_BROWSER_PROFILE_ID || binding.browserProfileBound) } == true)
                            }
                                .sortedByDescending { it.name.equals(offer.filename,true) }
                        }
                    } catch(c: CancellationException) { throw c }
                    catch(_: Exception) { listError=true }
                }
            }
            if(choosingReplacement) VexAlertDialog(
                onDismissRequest={choosingReplacement=false},
                title={Text("Escolher download existente")},
                text={
                    val ready=eligibleTasks
                    when {
                        listError -> Text("Não foi possível carregar os downloads.")
                        ready==null -> CircularProgressIndicator()
                        ready.isEmpty() -> Text("Nenhum download pausado ou com falha.")
                        else -> LazyColumn(Modifier.heightIn(max=300.dp)) {
                            items(ready,key={it.id}) { task ->
                                TextButton(onClick={
                                    replacementChoice=task
                                    choosingReplacement=false
                                },modifier=Modifier.fillMaxWidth()) {
                                    Column(Modifier.fillMaxWidth()) {
                                        Text(task.name,maxLines=2)
                                        Text(DownloadState.labels[task.state].orEmpty(),
                                            style=MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton={TextButton(onClick={choosingReplacement=false}){Text("Voltar")}},
            ) else key(replacementChoice?.id) { DownloadDialog(
                initialUrl=offer.url,
                initialHeaders=offer.headers,
                initialTitle=offer.title,
                initialName=offer.filename,
                sessionWorkspaceId=offer.workspaceId,
                editing=replacementChoice,
                replaceWithInitialSource=replacementChoice!=null,
                onChooseExisting=if(replacementChoice!=null || imageReviewOffer == offer.url) null else ({ choosingReplacement=true }),
                busy=submitting,
                submissionError=offerError,
                onDismiss={
                    if (!submitting) {
                        if (imageReviewOffer == offer.url) resetImageReview() else pendingOffer = null
                        offerError = ""
                    }
                },
                onSubmit={url,name,destination,hash,hashType,headers,autoName,detected ->
                    if(!submitting) {
                        if (imageReviewOffer == offer.url && !imageReviewIsCurrent()) {
                            resetImageReview()
                        } else {
                        val reviewingGallery = imageReviewOffer == offer.url
                        submitting=true
                        offerError=""
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    val task=replacementChoice
                                    if(task==null) downloadStore.enqueue(
                                        url=url,name=name,destination=destination,
                                        expectedHash=hash,hashType=hashType,headers=headers,
                                        automaticName=autoName,
                                        playerCapture=offer.capture?.evidence()?.takeIf {
                                            it.optString("url")==url
                                        },
                                        hlsHint=offer.hlsHint && url==offer.url,
                                        detectedSize=detected?.bytes,detectedExact=detected?.exact==true,
                                        sessionWorkspaceId=offer.workspaceId,
                                    )
                                    else downloadStore.updateSource(task.id,url,headers,hash,hashType,destination,
                                        newHlsHint=offer.hlsHint && url==offer.url,selectedTask=task,
                                        sessionWorkspaceId=offer.workspaceId)
                                    DownloadSnapshots.refresh(applicationContext)
                                }
                                DownloadScheduling.schedule(applicationContext)
                                if (Build.VERSION.SDK_INT >= 33 && (!reviewingGallery || imageReviewQueue.isEmpty()))
                                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                pendingOffer=null
                                Toast.makeText(this@DownloadBrowserActivity,
                                    if(replacementChoice==null) "Download adicionado à fila" else "Link atualizado na mesma tarefa",Toast.LENGTH_SHORT).show()
                                if (reviewingGallery) {
                                    imageReviewOffer = null
                                    reviewNextImage()
                                }
                            } catch(e: Exception) {
                                offerError=e.message ?: "Não foi possível iniciar este download"
                            } finally { submitting=false }
                        }
                        }
                    }
                },
                hlsHint=offer.hlsHint,
                initialKnownSize=offer.browserLength,
                initialEstimatedSize=offer.providerEstimatedSize,
                fromBrowser=true,
            ) }
        }
        fun dismissalPage(): BrowserReaderRequest? {
            val page = browser.url ?: return null
            return BrowserReaderRequest(tab.id, page, mainFrameEpoch).takeIf {
                browserDownloadsEnabled && detectionAllowed(page) && !privateOpen && profileAvailable &&
                    !tab.home && !pageLoading && !mainFrameFailed && activeTabId == tab.id &&
                    currentBrowserWebView === browser && tab.id in committedNormalTabs &&
                    browser.isShown && tab.url == page &&
                    lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
            }
        }
        fun currentDismissalUi(page: BrowserReaderRequest?): CaptureDismissalUi? =
            captureDismissalUi?.takeIf { page != null && it.page == page && it.profileId == activeProfileId }
        fun hideDetectedChoice(page: BrowserReaderRequest, selected: BrowserDownloadChoice) {
            if (dismissalPage() != page || selected.page != page.pageUrl) return
            refreshCandidates(immediate = true)
            val current = candidates.firstOrNull { it.url == selected.url && it.page == page.pageUrl } ?: return
            if (!BrowserDownloadTargetPolicy.allows(current.url, current.mimeHint, current.disposition,
                    current.confirmedResponse, current.capture != null, current.declaredAudio)) return
            val binding = captureDismissals.bindScope(BrowserCaptureDismissals.Scope(
                page.tabId, activeProfileId, page.pageUrl, page.pageEpoch.toLong(), dismissalViewIdentity,
            )) ?: return
            when (val outcome = captureDismissals.hide(binding, selected.url, userGesture = true, eligibleSelection = true)) {
                is BrowserCaptureDismissals.HideResult.Hidden ->
                    captureDismissalUi = CaptureDismissalUi(page, activeProfileId, binding, outcome.undoToken)
                BrowserCaptureDismissals.HideResult.AtCapacity -> Toast.makeText(this@DownloadBrowserActivity,
                    "Limite de links ocultos nesta página. Mostre os links ocultos para continuar.", Toast.LENGTH_SHORT).show()
                else -> Unit
            }
        }
        if(showMedia) {
            val pageForDismissal = dismissalPage()
            val dismissalUi = currentDismissalUi(pageForDismissal)
            val hiddenCount = dismissalUi?.let { captureDismissals.hiddenCount(it.token) } ?: 0
            var requestedFilter by remember { mutableStateOf(BrowserFileFilter.ALL) }
            var expandedSources by remember { mutableStateOf<Set<String>>(emptySet()) }
            val totalByFilter = remember(actionableCandidates) {
                BrowserFileFilter.entries.associateWith { filter ->
                    actionableCandidates.count { filter.accepts(it.format) }
                }
            }
            val presentFilters = BrowserFileFilter.entries.filter {
                it != BrowserFileFilter.ALL && totalByFilter.getValue(it) > 0
            }
            val activeFilter = requestedFilter.takeIf { it in presentFilters } ?: BrowserFileFilter.ALL
            val visible = remember(actionableCandidates, activeFilter) {
                actionableCandidates.filter { activeFilter.accepts(it.format) }
            }
            BrowserAuxiliaryDialog(
                onDismissRequest = { showMedia = false },
                title = { Text("Download Inteligente") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Arquivos detectados na página",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (actionableCandidates.isNotEmpty()) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ) {
                                val totalSources = actionableCandidates.sumOf { it.sourceCount }
                                Text(
                                    when {
                                        actionableCandidates.size == 1 && totalSources == 1 ->
                                            "1 arquivo detectado"
                                        totalSources > actionableCandidates.size ->
                                            "${actionableCandidates.size} opções detectadas " +
                                                "($totalSources fontes; duplicados agrupados por qualidade)"
                                        else -> "${actionableCandidates.size} arquivos detectados"
                                    },
                                    modifier = Modifier.padding(12.dp),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                            }
                        }
                        if (dismissalUi != null && hiddenCount > 0) {
                            Text("$hiddenCount links ocultos nesta página", style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (dismissalUi.undo != null) TextButton(onClick = {
                                    if (dismissalPage() == dismissalUi.page && captureDismissalUi === dismissalUi &&
                                        captureDismissals.undoLast(dismissalUi.token, dismissalUi.undo, userGesture = true)
                                    ) {
                                        captureDismissalUi = dismissalUi.copy(undo = null)
                                        refreshCandidates(immediate = true)
                                    }
                                }) { Text("Desfazer") }
                                TextButton(onClick = {
                                    if (dismissalPage() == dismissalUi.page && captureDismissalUi === dismissalUi &&
                                        captureDismissals.reset(dismissalUi.token, userGesture = true)
                                    ) {
                                        clearCaptureDismissals()
                                        refreshCandidates(immediate = true)
                                    }
                                }) { Text("Mostrar ocultos") }
                            }
                        }
                        if(actionableCandidates.isEmpty()) {
                            if (candidates.isNotEmpty() && hiddenCount > 0) {
                                Text("Todos os links detectados nesta página foram ocultados.")
                            } else if(discoveringHls>0) Row(verticalAlignment=Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp)
                                Spacer(Modifier.width(12.dp))
                                Text("Buscando qualidades disponíveis…")
                            } else Text("Nenhum arquivo detectado nesta página. Abra a mídia ou mantenha um link pressionado para revisar o download.")
                        } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (presentFilters.size > 1) Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                (listOf(BrowserFileFilter.ALL) + presentFilters).forEach { filter ->
                                    FilterChip(
                                        selected = activeFilter == filter,
                                        onClick = { requestedFilter = filter },
                                        label = { Text("${filter.label} (${totalByFilter.getValue(filter)})") },
                                    )
                                }
                            }
                            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                                items(visible,key={it.url}) { item ->
                                    val supported=true // DASH VOD now uses Media3 MP4 export when supported
                                    val formatLabel=when(item.format) {
                                        "hls" -> "HLS"
                                        "dash" -> "DASH"
                                        "audio" -> "Áudio"
                                        "file" -> "Arquivo"
                                        else -> "Vídeo"
                                    }
                                    Column {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        TextButton(
                                            modifier = Modifier.weight(1f),
                                            enabled=supported,
                                            onClick=pickDetected@{
                                                if (isCaptureHidden(tab.url, item.url)) return@pickDetected
                                                showMedia=false
                                                offer(item.downloadUrl,transferAgent(browser.settings.userAgentString),item.disposition.takeIf {it.isNotBlank()},
                                                    when(item.format) {
                                                        "hls" -> "application/vnd.apple.mpegurl"
                                                        "dash" -> "application/dash+xml"
                                                        else -> item.mimeHint.takeIf {it.isNotBlank()}
                                                    },
                                                    title,item.page,item.capture,
                                                    providerEstimatedSize=item.estimatedBytes ?: DownloadSizeIntelligence
                                                        .fromSharedMetadata(item.quality)?.bytes,
                                                    responseObserved=item.confirmedResponse,declaredAudio=item.declaredAudio)
                                            },
                                        ) {
                                            Column(Modifier.fillMaxWidth()) {
                                                val mediaKind=DownloadSourceSelection.kind(item.url)
                                                val sourceLabel=when {
                                                    item.capture!=null -> "Player confirmado"
                                                    item.origin=="range-media" -> "Mídia reconhecida por tipo e intervalo"
                                                    item.confirmedResponse -> "Identificado na resposta"
                                                    item.format=="audio" -> "Fonte de áudio"
                                                    item.format=="subtitle" -> "Legenda"
                                                    item.format=="file" -> "Link de arquivo"
                                                    mediaKind in setOf(DownloadSourceSelection.Kind.DIRECT_FILE, DownloadSourceSelection.Kind.ORDINARY_FILE) -> "Arquivo direto"
                                                    else -> "Fonte encontrada"
                                                }
                                                val quality = item.quality.takeUnless {item.format in setOf("file", "audio")}
                                                Text(listOfNotNull(quality, formatLabel, sourceLabel,
                                                    "${item.sourceCount} fontes".takeIf { item.alternates.isNotEmpty() },
                                                ).joinToString(" • "), maxLines=2)
                                                if(item.format in setOf("file", "audio") || quality=="Qualidade não informada" ||
                                                    item.alternates.isNotEmpty()) {
                                                    val displayName=DownloadResourceIdentity.bestName(
                                                        item.disposition.takeIf {it.isNotBlank()}, item.url,
                                                        item.mimeHint.takeIf {it.isNotBlank()},
                                                    ) ?: runCatching {java.net.URI(item.url).host}.getOrNull().orEmpty()
                                                    if(displayName.isNotBlank()) Text(displayName, maxLines=1,
                                                        overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                                        style=MaterialTheme.typography.bodySmall)
                                                }
                                                if(item.separateAudio && item.masterUrl.isNotBlank() && item.masterUrl!=item.url) Text(
                                                    "Áudio separado incluído (qualidade máxima do master)",
                                                    style=MaterialTheme.typography.bodySmall,
                                                ) else if(!supported) Text(
                                                    "DASH ainda não é compatível com o downloader",
                                                    style=MaterialTheme.typography.bodySmall,
                                                )
                                            }
                                        }
                                        if (pageForDismissal != null && item.page == pageForDismissal.pageUrl) {
                                            TextButton(onClick = { hideDetectedChoice(pageForDismissal, item) }) { Text("Ocultar") }
                                        }
                                    }
                                    if (item.alternates.isNotEmpty()) {
                                        val expanded = item.url in expandedSources
                                        TextButton(onClick = {
                                            expandedSources = if (expanded) expandedSources - item.url
                                                else expandedSources + item.url
                                        }) {
                                            Text(if (expanded) "Ocultar fontes alternativas"
                                                else "Ver ${item.alternates.size} fonte(s) alternativa(s) desta qualidade")
                                        }
                                        if (expanded) item.alternates.forEach { alternate ->
                                            TextButton(
                                                modifier = Modifier.fillMaxWidth().padding(start = 24.dp),
                                                onClick = pickAlternate@{
                                                    if (isCaptureHidden(tab.url, alternate.url)) return@pickAlternate
                                                    showMedia = false
                                                    // A separate-audio variant alone would
                                                    // publish a silent video; enqueue its master.
                                                    val alternateUrl = if (alternate.separateAudio &&
                                                        alternate.masterUrl.isNotBlank() &&
                                                        alternate.masterUrl != alternate.url
                                                    ) alternate.masterUrl else alternate.url
                                                    offer(alternateUrl, transferAgent(browser.settings.userAgentString),
                                                        alternate.disposition.takeIf { it.isNotBlank() },
                                                        when (alternate.format) {
                                                            "hls" -> "application/vnd.apple.mpegurl"
                                                            "dash" -> "application/dash+xml"
                                                            else -> alternate.mimeHint.takeIf { it.isNotBlank() }
                                                        },
                                                        title, alternate.page, alternate.capture,
                                                        providerEstimatedSize = alternate.estimatedBytes ?:
                                                            DownloadSizeIntelligence
                                                                .fromSharedMetadata(alternate.quality)?.bytes,
                                                        responseObserved = alternate.confirmedResponse,
                                                        declaredAudio = alternate.declaredAudio)
                                                },
                                            ) {
                                                Column(Modifier.fillMaxWidth()) {
                                                    val host = runCatching { java.net.URI(alternate.url).host }
                                                        .getOrNull().orEmpty()
                                                    Text(listOfNotNull(
                                                        alternate.quality.takeUnless {
                                                            it.isBlank() || it == "Qualidade não informada"
                                                        },
                                                        formatLabel, host.takeIf { it.isNotBlank() },
                                                        "áudio separado".takeIf { alternate.separateAudio },
                                                    ).joinToString(" • "), maxLines = 1,
                                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                                        style = MaterialTheme.typography.bodySmall)
                                                }
                                            }
                                        }
                                    }
                                    }
                                }
                            }
                        }
                    }
                },
                dismissButton = {
                    if (visible.isNotEmpty() && !privateOpen && browserDownloadsEnabled && tab.headers.isEmpty()) TextButton(
                        onClick = prepare@{
                            val page = browser.url.orEmpty()
                            if (privateOpen || tab.home || currentBrowserWebView !== browser ||
                                activeTabId != tab.id || pageLoading || tab.url != page ||
                                !BrowserReaderPolicy.isHttpDocument(page)) return@prepare
                            val entries = visible.take(DetectedLinkExport.MAX_CANDIDATES).map {
                                DetectedLinkExportCandidate(it.url, it.format, it.quality, hasObservedExportCredential(it.url))
                            }
                            showMedia = false
                            detectedExportSelection = DetectedExportSelection(
                                BrowserReaderRequest(tab.id, page, mainFrameEpoch), activeProfileId, entries,
                            )
                        },
                    ) { Text("Exportar links") }
                },
                confirmButton={
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)) {
                        TextButton(onClick = packageClick@{
                            val page = browser.url.orEmpty()
                            if (privateOpen || !browserDownloadsEnabled || tab.home || pageLoading || mainFrameFailed ||
                                tab.id !in committedNormalTabs || !browser.isShown ||
                                currentBrowserWebView !== browser || activeTabId != tab.id || tab.url != page ||
                                !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                            ) return@packageClick
                            val capturedAt = System.nanoTime() / 1_000_000
                            val packageOptions = sourceOptions.available(capturedAt)
                            // Grouped duplicate sources stay individually
                            // selectable in the package; only preselection
                            // collapses them to the best quality/source.
                            val packageChoices = visible.flatMap { listOf(it) + it.alternates }
                            // Candidates may come from an embedded-player
                            // iframe: their source page differs from the top
                            // page. Vouch exactly the frame pages behind the
                            // choices already listed for this document, and
                            // scope name/HLS evidence to each source page so
                            // evidence never crosses page boundaries.
                            val sourcePages = packageChoices.mapTo(linkedSetOf()) { it.page }
                            val namingBySource = sourcePages.flatMap { sourcePage ->
                                BrowserMediaPackagePolicy.capturedNames(sourcePage, packageOptions)
                                    .map { (url, evidence) -> (url to sourcePage) to evidence }
                            }.toMap()
                            val hlsPeaksBySource = sourcePages.flatMap { sourcePage ->
                                BrowserMediaPackagePolicy.capturedHlsPeaks(sourcePage, packageOptions, capturedAt)
                                    .map { (url, peak) -> (url to sourcePage) to peak }
                            }.toMap()
                            val hlsMetadataBySource = sourcePages.flatMap { sourcePage ->
                                BrowserHlsVariantMetadata.captured(sourcePage, packageOptions, capturedAt)
                                    .map { (url, hints) -> (url to sourcePage) to hints }
                            }.toMap()
                            val inputs = packageChoices.map { item -> BrowserMediaPackagePolicy.Candidate(
                                item.url, item.page, item.format,
                                item.estimatedBytes ?: DownloadSizeIntelligence.fromSharedMetadata(item.quality)?.bytes,
                                observedCredential = hasObservedExportCredential(item.url),
                                sizeEstimated = true, // Bitrate extrapolation and page label are not HTTP lengths.
                                mime = item.reportedMime,
                                durationSeconds = item.capture?.duration,
                                captureEvidence = item.captureEvidence,
                                namingEvidence = namingBySource[item.url to item.page],
                                hlsPeakBitsPerSecond = hlsPeaksBySource[item.url to item.page]
                                    .takeIf { item.format == "hls" },
                                hlsVariantMetadata = hlsMetadataBySource[item.url to item.page]
                                    .takeIf { item.format == "hls" },
                                targetAllowed = BrowserDownloadTargetPolicy.allows(
                                    item.url, item.mimeHint, item.disposition, item.confirmedResponse,
                                    item.capture != null, item.declaredAudio,
                                ),
                                quality = item.quality,
                                masterUrl = item.masterUrl,
                                separateAudio = item.separateAudio,
                                playerConfirmed = item.capture != null,
                            ) }
                            BrowserMediaPackagePolicy.review(
                                inputs, page, eligible = true,
                                candidatesMayBeTruncated = candidates.count { activeFilter.accepts(it.format) } >= 96,
                                sourcePages = sourcePages,
                            )?.let { review ->
                                mediaPackageRequest = BrowserMediaPackageRequest(
                                    review, packageChoices.associateBy { it.url }, activeProfileId, mainFrameEpoch, tab.id, browser,
                                    filter = activeFilter,
                                )
                                showMedia = false
                            }
                        }, enabled = (visible.isNotEmpty() || BrowserPrivacyPolicy.secureOrigin(browser.url.orEmpty()) != null) &&
                            detectionAllowed(browser.url) && !submitting) {
                            Text("Adicionar pacote")
                        }
                        TextButton(onClick={showMedia=false}){Text("Fechar")}
                    }
                },
            )
        }
        mediaPackageRequest?.let { request ->
            fun requestStillCurrent(): Boolean =
                profileAvailable && detectionAllowed(request.review.page) &&
                    activeTabId == request.tabId && currentBrowserWebView === request.webView &&
                    !tab.home && !pageLoading && !mainFrameFailed && request.tabId in committedNormalTabs &&
                    request.webView.isShown && tab.url == request.review.page &&
                    BrowserMediaPackagePolicy.isCurrent(
                        request.review, request.webView.url.orEmpty(), activeProfileId, request.profile,
                        mainFrameEpoch, request.pageEpoch,
                        lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED), privateOpen,
                    )

            val pager = remember(request.reviewId) { BrowserPackageLinkPaging() }
            var cursor by remember(request.reviewId) { mutableStateOf<BrowserPackageLinkPaging.Cursor?>(null) }
            var pagingBusy by remember(request.reviewId) { mutableStateOf(false) }
            var pagingDone by remember(request.reviewId) { mutableStateOf(false) }
            var pagingStatus by remember(request.reviewId) { mutableStateOf<String?>(null) }
            var pagingJob by remember(request.reviewId) { mutableStateOf<Job?>(null) }
            fun closePagingCursor() {
                val old = cursor ?: return
                pager.invalidate(old)
                cursor = null
                // Never run cleanup against an unrelated or destroyed WebView.
                if (currentBrowserWebView === request.webView && request.webView.url == request.review.page) {
                    runCatching { request.webView.evaluateJavascript(pager.cleanupScript(old), null) }
                }
            }
            DisposableEffect(request.reviewId) {
                onDispose {
                    pagingJob?.cancel()
                    closePagingCursor()
                }
            }
            fun pagingContext(): BrowserPackageLinkPaging.Context = BrowserPackageLinkPaging.Context(
                request.webView.url.orEmpty(), activeProfileId, mainFrameEpoch, request.webView,
                isMainFrame = true, privateMode = privateOpen,
            )
            fun localReadBlock(): BrowserPackageLinkPaging.ReadBlock? {
                if (mediaPackageRequest?.reviewId != request.reviewId || !requestStillCurrent()) {
                    return BrowserPackageLinkPaging.ReadBlock.CONTEXT
                }
                return pager.readBlock(pagingContext(), tab.headers.isNotEmpty(), request.webView.settings.javaScriptEnabled)
                    ?: BrowserPackageLinkPaging.ReadBlock.HTTPS.takeIf {
                        BrowserPrivacyPolicy.secureOrigin(request.review.page) == null
                    }
            }
            fun loadMorePackageLinks(replaceDraft: Boolean = false) {
                if (pagingBusy || (pagingDone && !replaceDraft)) return
                localReadBlock()?.let { pagingStatus = it.description; return }
                if (replaceDraft) {
                    // Rotate the pager session. An old callback cannot publish into the new cursor.
                    closePagingCursor()
                }
                val context = pagingContext()
                val start = cursor ?: pager.begin(context, userGesture = true) ?: return
                val script = pager.script(context, start, userGesture = true) ?: return
                cursor = start
                pagingBusy = true
                pagingStatus = null
                pagingJob = scope.launch {
                    try {
                        // Pair distinguishes a completed callback containing null from the timeout itself.
                        val result = withTimeoutOrNull(2_500L) {
                            val raw = suspendCancellableCoroutine<String?> { waiter ->
                                try {
                                    request.webView.evaluateJavascript(script) { value ->
                                        if (waiter.isActive) waiter.resume(value)
                                    }
                                } catch (_: RuntimeException) {
                                    if (waiter.isActive) waiter.resume(null)
                                }
                            }
                            Pair(Unit, raw)
                        }
                        fun discardIfBlocked(): Boolean {
                            val block = localReadBlock() ?: return false
                            closePagingCursor()
                            if (mediaPackageRequest?.reviewId == request.reviewId) pagingStatus = block.description
                            return true
                        }
                        if (discardIfBlocked()) return@launch
                        if (result == null) {
                            closePagingCursor()
                            pagingStatus = "A leitura local demorou demais. A lista e a seleção foram mantidas."
                            return@launch
                        }
                        val page = withContext(Dispatchers.Default) {
                            pager.decode(context, start, userGesture = true, rawResult = result.second)
                        }
                        if (discardIfBlocked()) return@launch
                        if (page == null || page.invalidated) {
                            closePagingCursor()
                            pagingStatus = if (page?.invalidated == true) "O documento mudou durante a leitura. Você pode recomeçar."
                                else "Não foi possível ler este bloco. A lista e a seleção foram mantidas."
                            return@launch
                        }
                        cursor = page.next
                        pagingDone = page.finished
                        val latest = mediaPackageRequest ?: return@launch
                        val entries = page.links.filter {
                            latest.filter.accepts(it.format) && !isCaptureHidden(latest.review.page, it.url) &&
                                !hasObservedExportCredential(it.url)
                        }
                        val incoming = entries.map {
                            BrowserMediaPackagePolicy.Candidate(it.url, latest.review.page, it.format,
                                captureEvidence = BrowserCaptureSourceEvidence.fromCapture(null, null, validatedPagedLink = true))
                        }
                        val updated = if (replaceDraft) {
                            BrowserMediaPackagePolicy.replaceWithLocalRead(latest.review, incoming, page.finished)
                        } else BrowserMediaPackagePolicy.appendReviewed(latest.review, incoming)
                        val newCount = if (replaceDraft) updated.candidates.size
                            else updated.candidates.size - latest.review.candidates.size
                        if (replaceDraft || newCount > 0) {
                            val newChoices = updated.candidates.takeLast(newCount).associate { item ->
                                item.url to BrowserDownloadChoice(
                                    url = item.url, page = item.page, quality = "",
                                    format = item.format, separateAudio = false, capture = null,
                                    captureEvidence = item.captureEvidence,
                                )
                            }
                            mediaPackageRequest = latest.copy(
                                review = updated,
                                choices = if (replaceDraft) newChoices else latest.choices + newChoices,
                                selectionRevision = latest.selectionRevision + if (replaceDraft) 1L else 0L,
                            )
                        }
                        pagingStatus = pager.completionMessage(replaceDraft, page.finished, newCount)
                    } finally {
                        pagingBusy = false
                    }
                }
            }

            val lookupLinks = remember(request.review) {
                request.review.candidates.take(BrowserPackageDuplicateAdvisory.MAX_LINKS).map { it.url }
            }
            var exactExistingLinks by remember(request.reviewId, request.selectionRevision, lookupLinks) {
                mutableStateOf(emptySet<String>())
            }
            LaunchedEffect(request.reviewId, request.selectionRevision, lookupLinks) {
                if (lookupLinks.isEmpty() || !requestStillCurrent()) return@LaunchedEffect
                try {
                    val matches = downloadStore.existingPackageLinks(
                        lookupLinks.filterNot(::hasObservedExportCredential), request.profile,
                    )
                    val latest = mediaPackageRequest
                    if (latest != null && latest.reviewId == request.reviewId &&
                        latest.selectionRevision == request.selectionRevision && requestStillCurrent() &&
                        latest.review.candidates.take(BrowserPackageDuplicateAdvisory.MAX_LINKS)
                            .map { it.url } == lookupLinks
                    ) exactExistingLinks = matches.filterNotTo(linkedSetOf(), ::hasObservedExportCredential)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A failed read cannot certify a new link. Do not change selection
                    // or skip the final queue transaction if the advisory is unavailable.
                }
            }
            val localReadBlock = localReadBlock()
            val canReadLocalLinks = localReadBlock == null
            BrowserMediaPackageDialog(
                request.review,
                reviewId = request.reviewId,
                selectionRevision = request.selectionRevision,
                preselectInitialLinks = request.selectionRevision == 0L,
                pagingLabel = if (!pagingDone && canReadLocalLinks) "Carregar mais links" else null,
                pagingStatus = localReadBlock?.description ?: pagingStatus,
                pagingBusy = pagingBusy,
                exactExistingLinks = if (requestStillCurrent()) exactExistingLinks else emptySet(),
                existingLookupLimited = request.review.candidates.size > BrowserPackageDuplicateAdvisory.MAX_LINKS,
                presetProfileId = request.profile.takeIf { requestStillCurrent() },
                presetScopeCurrent = {
                    mediaPackageRequest?.reviewId == request.reviewId && requestStillCurrent()
                },
                onLoadMore = { loadMorePackageLinks() },
                onRereadLocalLinks = if (canReadLocalLinks) ({ loadMorePackageLinks(replaceDraft = true) }) else null,
                onDismiss = { if (mediaPackageRequest?.reviewId == request.reviewId) mediaPackageRequest = null },
                onConfirm = confirm@{ selection, action ->
                    if (submitting || pagingBusy || mediaPackageRequest !== request) return@confirm
                    mediaPackageRequest = null
                    if (!requestStillCurrent()) {
                        mediaPackageMessage = "A página mudou. Abra os downloads detectados novamente."
                        return@confirm
                    }
                    val selected = BrowserMediaPackagePolicy.selected(request.review, selection.map { it.url }.toSet())
                        ?: return@confirm
                    // Snapshot only lightweight references on Main. Names and player
                    // evidence are prepared in bounded chunks on a worker dispatcher.
                    val packageUserAgent = transferAgent(request.webView.settings.userAgentString).orEmpty()
                        .takeIf { it.length in 1..4096 && it.none(Char::isISOControl) }
                    submitting = true
                    scope.launch(Dispatchers.Main.immediate) {
                        var group: DownloadQueueGroup? = null
                        var added = 0
                        var duplicates = 0
                        var skipped = 0
                        var failed = 0
                        var packageError = false
                        var cleanupFailed = false
                        var packageQueueReleased = false
                        try {
                            val destination = withContext(Dispatchers.IO) {
                                ReiVexPreferences(applicationContext)
                                    .getPreference(DOWNLOAD_DEFAULT_DESTINATION, "").orEmpty()
                            }
                            packageLoop@ for (chunkStart in selected.indices step 64) {
                                currentCoroutineContext().ensureActive()
                                val chunkEnd = minOf(chunkStart + 64, selected.size)
                                for (index in chunkStart until chunkEnd) {
                                    currentCoroutineContext().ensureActive()
                                    val item = selected[index]
                                    if (!requestStillCurrent()) break@packageLoop
                                    val choice = request.choices[item.url]
                                    // A separate-audio variant alone would publish
                                    // a silent video; its master carries every
                                    // rendition. Other items enqueue as detected.
                                    val enqueueUrl = if (item.separateAudio && item.masterUrl.isNotBlank() &&
                                        item.masterUrl != item.url
                                    ) item.masterUrl else item.url
                                    if (choice == null || choice.page != item.page ||
                                        hasObservedExportCredential(item.url) ||
                                        hasObservedExportCredential(enqueueUrl)
                                    ) {
                                        skipped++
                                        continue
                                    }
                                    // Referer is the frame page that exposed the
                                    // item (embedded player included), as in the
                                    // single-download offer; observed custom
                                    // headers/credentials are never copied here.
                                    val itemHeaders = buildMap {
                                        packageUserAgent?.let { put("User-Agent", it) }
                                        if (item.page.isNotBlank()) put("Referer", item.page)
                                    }
                                    val input = withContext(Dispatchers.Default) {
                                        val filename = BrowserMediaPackagePolicy.enqueueFileName(item)
                                        val evidence = choice.capture?.takeIf { it.url == item.url }?.evidence()?.toString()
                                        BrowserMediaPackageInput(item, filename, evidence)
                                    }
                                    if (group == null) {
                                        withContext(Dispatchers.IO) {
                                            val suffix = java.util.UUID.randomUUID().toString().take(8)
                                            // Keep the ID even if cancellation occurs on return to Main.
                                            group = downloadStore.createRegisteringPackageQueue("Mídia $suffix")
                                        }
                                    }
                                    try {
                                        downloadStore.enqueue(
                                            url = enqueueUrl, name = input.filename, destination = destination,
                                            expectedHash = "", hashType = "SHA-256", headers = itemHeaders,
                                            automaticName = true,
                                            playerCapture = input.evidence?.let { org.json.JSONObject(it) },
                                            hlsHint = item.format == "hls", detectedSize = item.knownBytes,
                                            initialQueueGroupId = checkNotNull(group).id,
                                            recordQueueActivity = false,
                                            sessionWorkspaceId = request.profile,
                                            beforePackageInsert = {
                                                withContext(Dispatchers.Main.immediate) {
                                                    if (!requestStillCurrent()) throw BrowserMediaPackageContextChanged()
                                                    if (hasObservedExportCredential(item.url) ||
                                                        hasObservedExportCredential(enqueueUrl)
                                                    ) throw BrowserMediaPackageItemUnavailable()
                                                }
                                            },
                                        )
                                        added++
                                    } catch (_: BrowserMediaPackageContextChanged) {
                                        break@packageLoop
                                    } catch (_: BrowserMediaPackageItemUnavailable) {
                                        skipped++
                                    } catch (_: DownloadPackageDuplicateException) {
                                        duplicates++
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        failed++
                                    }
                                }
                            }
                            group?.let { queue ->
                                val canRelease = BrowserMediaPackagePolicy.shouldReleaseQueue(
                                    action, added, failed == 0 && requestStillCurrent(),
                                )
                                withContext(Dispatchers.IO) {
                                    val stillCurrent = canRelease && withContext(Dispatchers.Main.immediate) {
                                        requestStillCurrent()
                                    }
                                    currentCoroutineContext().ensureActive()
                                    packageQueueReleased = downloadStore.finishPackageQueueRegistration(queue.id, stillCurrent)
                                    if (packageQueueReleased) DownloadScheduling.schedule(applicationContext)
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            packageError = true
                        } finally {
                            try {
                                withContext(NonCancellable + Dispatchers.IO) {
                                    group?.let { queue ->
                                        downloadStore.abandonPackageQueueRegistration(queue.id)
                                        if (added == 0) {
                                            cleanupFailed = runCatching {
                                                downloadStore.removeEmptyHeldDownloadQueue(queue.id)
                                            }.isFailure
                                        } else {
                                            LocalActivityLog.record(applicationContext, ActivityKind.DOWNLOAD,
                                                "Pacote de mídia registrado na fila")
                                        }
                                        DownloadSnapshots.refresh(applicationContext)
                                    }
                                }
                            } finally {
                                submitting = false
                            }
                        }
                        val unprocessed = selected.size - added - duplicates - skipped - failed
                        if (packageError) failed += unprocessed else skipped += unprocessed
                        mediaPackageMessage = buildString {
                            append("Adicionados: $added · Duplicados: $duplicates · Ignorados: $skipped · Falhas: $failed.")
                            if (added > 0 && !packageQueueReleased) append(" Os itens permanecem retidos; confira a fila antes de liberá-la.")
                            else if (added > 0 && packageQueueReleased && !packageError)
                                append(" A fila do pacote foi liberada e enviada à agenda; início depende das regras globais, rede e horários configurados.")
                            if (packageError) append(" Não foi possível concluir a operação do pacote.")
                            if (cleanupFailed) append(" Não foi possível remover a fila vazia.")
                        }
                    }
                },
            )
        }
        mediaPackageMessage?.let { message -> VexAlertDialog(
            onDismissRequest = { mediaPackageMessage = null }, title = { Text("Pacote de downloads") },
            text = { Text(message) }, confirmButton = { TextButton(onClick = { mediaPackageMessage = null }) { Text("Fechar") } },
        ) }
        detectedExportSelection?.takeIf {
            !privateOpen && profileAvailable && activeProfileId == it.profile && currentBrowserWebView === browser &&
                activeTabId == it.request.tabId && mainFrameEpoch == it.request.pageEpoch && browser.url == it.request.pageUrl
        }?.let { selection ->
            DetectedLinksExportDialog(selection.candidates,
                onExport = export@{ preview, format ->
                    if (!preview.canExport || pendingDetectedExport != null || privateOpen ||
                        selection.profile != activeProfileId || activeTabId != selection.request.tabId ||
                        currentBrowserWebView !== browser || mainFrameEpoch != selection.request.pageEpoch ||
                        browser.url != selection.request.pageUrl) return@export
                    detectedExportSelection = null
                    pendingDetectedExport = PendingDetectedExport(selection, preview, format)
                    try {
                        when (format) {
                            DetectedExportFormat.TXT -> detectedTxt.launch(format.filename)
                            DetectedExportFormat.CSV -> detectedCsv.launch(format.filename)
                        }
                    } catch (_: RuntimeException) {
                        pendingDetectedExport = null
                        Toast.makeText(this@DownloadBrowserActivity, "Não foi possível abrir o seletor de arquivos.",
                            Toast.LENGTH_SHORT).show()
                    }
                },
                onClose = { detectedExportSelection = null },
            )
        }
        imageGallery?.let { snapshot ->
            BrowserImagesDialog(
                snapshot.candidates,
                onDismiss = ::resetImageReview,
                onConfirm = { items ->
                    imageGallery = null
                    imageReviewQueue = items.take(20)
                    reviewNextImage()
                },
            )
        }
        BrowserTranslationDialog(
            state = translationUi,
            onSource = translationController::setSource,
            onTarget = translationController::setTarget,
            onTranslate = translationController::translate,
            onAskSettings = translationController::askOpenSettings,
            onConfirmSettings = translationController::confirmOpenSettings,
            onDismissSettings = translationController::dismissSettingsConfirmation,
            onCheckAgain = translationController::retryAvailability,
            onClose = translationController::close,
        )
        blockedRequestSnapshot?.takeIf { !privateOpen && !tab.home && currentBrowserWebView === browser }?.let { count ->
            VexAlertDialog(
                onDismissRequest = { blockedRequestSnapshot = null },
                title = { Text("Pedidos bloqueados nesta página") },
                text = { Text(
                    "${if (count == 1) "1 pedido bloqueado" else "$count pedidos bloqueados"} desde o início do último carregamento. " +
                        "Conta só os pedidos de recursos que o filtro de rede impediu. " +
                        "Não inclui elementos ocultos, nem todos os pedidos internos do WebView.",
                ) },
                confirmButton = { TextButton(onClick = { blockedRequestSnapshot = null }) { Text("Fechar") } },
            )
        }
        if (showRecentlyClosed && !privateOpen && profileAvailable) {
            ClosedNormalBrowserTabsDialog(
                entries = recentlyClosed.snapshot(privateSession = false),
                privateSession = false,
                onReopen = reopen@{ id ->
                    if (privateOpen || !profileAvailable || activeTabId != tab.id) return@reopen false
                    captureTab()
                    val opened = recentlyClosed.reopen(id, privateOpen) {
                        addNormalTab(it.address, desktop = it.desktop, desktopOverride = it.desktopOverride)
                    }
                    canReopenTab = recentlyClosed.hasEntries
                    opened
                },
                onDismiss = { showRecentlyClosed = false },
            )
        }
        searchWorkspace?.takeIf { it == activeProfileId && !privateOpen && profileAvailable }?.let { workspace ->
            val session = remember(workspace) { BrowserWorkspaceSearchSession(workspace) }
            fun stillInWorkspace() = searchWorkspace == workspace && profileAvailable && activeTabId == tab.id &&
                session.isCurrent(activeProfileId, profileRepository.selectedProfileOrNull()?.id, privateOpen)
            BrowserWorkspaceResultsDialog(
                session = session,
                tabs = tabs.filterNot { it.home }.map { WorkspaceTabSearchInput(it.id, it.title, it.url) },
                readSources = load@{
                    if (!stillInWorkspace()) return@load null
                    val sources = withContext(Dispatchers.IO) {
                        try {
                            BrowserWorkspaceSearchSession.Sources(
                                workspace,
                                startPageStore.favorites().take(BrowserWorkspaceSearch.MAX_SOURCE_ITEMS)
                                    .map { WorkspaceLinkSearchInput(it.title, it.url) },
                                startPageStore.recents().take(BrowserWorkspaceSearch.MAX_SOURCE_ITEMS)
                                    .map { WorkspaceLinkSearchInput(it.title, it.url) },
                                browserOfflineStore(applicationContext, workspace).list()
                                    .map { WorkspaceOfflineSearchInput(it.id, it.title, it.sourceUrl ?: it.site) },
                            )
                        } catch (_: java.io.IOException) {
                            null
                        } catch (_: SecurityException) {
                            null
                        }
                    }
                    sources.takeIf { stillInWorkspace() }
                },
                onSelect = select@{ result, shownTab ->
                    if (!stillInWorkspace()) return@select false
                    val valid = withContext(Dispatchers.IO) {
                        when (result) {
                            is BrowserWorkspaceSearchTarget.ExistingTab -> true
                            is BrowserWorkspaceSearchTarget.Favorite -> startPageStore.favorites().any {
                                BrowserWorkspaceSearchSession.webAddress(it.url) == result.url
                            }
                            is BrowserWorkspaceSearchTarget.Recent -> startPageStore.recents().any {
                                BrowserWorkspaceSearchSession.webAddress(it.url) == result.url
                            }
                            is BrowserWorkspaceSearchTarget.OfflinePage -> try {
                                browserOfflineStore(applicationContext, workspace).file(result.pageId) != null
                            } catch (_: SecurityException) {
                                false
                            }
                        }
                    }
                    if (!valid || !stillInWorkspace() ||
                        !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                    ) return@select false
                    when (result) {
                        is BrowserWorkspaceSearchTarget.ExistingTab -> {
                            val current = tabs.firstOrNull { it.id == result.tabId && !it.home }
                            if (current == null || shownTab?.id != current.id || shownTab.url != current.url) {
                                return@select false
                            }
                            if (activeTabId != current.id) {
                                captureTab()
                                activeTabId = current.id
                            }
                        }
                        is BrowserWorkspaceSearchTarget.Favorite -> {
                            val address = BrowserWorkspaceSearchSession.webAddress(result.url) ?: return@select false
                            captureTab()
                            onOpenLinkTab(address)
                        }
                        is BrowserWorkspaceSearchTarget.Recent -> {
                            val address = BrowserWorkspaceSearchSession.webAddress(result.url) ?: return@select false
                            captureTab()
                            onOpenLinkTab(address)
                        }
                        is BrowserWorkspaceSearchTarget.OfflinePage -> onOpenOffline(result.pageId)
                    }
                    searchWorkspace = null
                    true
                },
                onDismiss = { searchWorkspace = null },
            )
        }
        selectedTextPreview?.let { (stamp, selected) ->
            val searchTarget = if (customSearchEnabled) customSearchTemplate?.let {
                BrowserCustomSearchProvider.search(it, selected)
            } else searchEngine.search(selected)
            val searchHost = searchTarget?.let { BrowserPrivacyPolicy.secureOrigin(it) }
            if (!BrowserSelectedTextSearch.isCurrentRequest(stamp, selectedTextCurrentPage()) || searchHost == null) {
                LaunchedEffect(stamp) { if (selectedTextPreview?.first == stamp) selectedTextPreview = null }
            } else VexAlertDialog(
                onDismissRequest = { selectedTextPreview = null },
                title = { Text("Pesquisar em outra guia?") },
                text = {
                    Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                        Text(selected)
                        Text("O texto será enviado a $searchHost.", style = MaterialTheme.typography.bodySmall)
                    }
                },
                confirmButton = { TextButton(onClick = {
                    selectedTextPreview = null
                    val confirmed = BrowserSelectedTextSearch.confirmedQuery(stamp, selectedTextCurrentPage(),
                        selected, selectionCollapsed = false, previewConfirmed = true)
                    // Use the search provider directly: selected text that looks like a URL
                    // must remain a search query, not navigate to an arbitrary page.
                    val address = confirmed?.let { query ->
                        if (customSearchEnabled) customSearchTemplate?.let {
                            BrowserCustomSearchProvider.search(it, query)
                        } else searchEngine.search(query)
                    }
                    if (address == searchTarget && address != null &&
                        BrowserPrivacyPolicy.secureOrigin(address) == searchHost) onOpenLinkTab(address)
                }) { Text("Pesquisar") } },
                dismissButton = { TextButton(onClick = { selectedTextPreview = null }) { Text("Cancelar") } },
            )
        }
        pinSiteRequest?.let { request ->
            fun currentPin() = if (request.tabId == activeTabId && request.pageEpoch == mainFrameEpoch)
                preparedPinSite(request.pageUrl) else null
            if (currentPin() == null) {
                LaunchedEffect(request) { if (pinSiteRequest == request) pinSiteRequest = null }
            } else BrowserPinSiteDialog(request.pageUrl, onDismiss = { pinSiteRequest = null }, onConfirm = {
                pinSiteRequest = null
                val prepared = currentPin()
                if (!pinSiteInFlight && prepared != null) {
                    pinSiteInFlight = true
                    BrowserHomeScreenShortcut.requestPin(this@DownloadBrowserActivity, prepared, true, pinExecutor) { result ->
                        pinSiteInFlight = false
                        val message = when (result) {
                            BrowserHomeScreenShortcut.PinResult.REQUEST_ACCEPTED_AWAITING_LAUNCHER ->
                                "Pedido enviado ao Android. A tela inicial decide se adiciona o atalho."
                            BrowserHomeScreenShortcut.PinResult.LAUNCHER_UNSUPPORTED,
                            BrowserHomeScreenShortcut.PinResult.API_UNSUPPORTED -> "Este dispositivo não aceita atalhos de sites."
                            else -> "Não foi possível solicitar o atalho."
                        }
                        if (!isFinishing && !isDestroyed) Toast.makeText(this@DownloadBrowserActivity, message, Toast.LENGTH_LONG).show()
                    }
                }
            })
        }
        pageQrRequest?.let { request ->
            if (request.isCurrent(activeTabId, activeProfileId, mainFrameEpoch, browser.url,
                    !privateOpen && profileAvailable && !tab.home && !pageLoading &&
                        !mainFrameFailed && currentBrowserWebView === browser && tab.id in committedNormalTabs,
                )
            ) {
                BrowserPageQrDialog(request.url, privateMode = false, onDismiss = { pageQrRequest = null })
            } else {
                LaunchedEffect(request) { if (pageQrRequest == request) pageQrRequest = null }
            }
        }
        readerDocument?.let { document ->
            BrowserReaderDialog(
                document, saving = savingOfflinePage, onClose = { readerDocument = null },
                saveEnabled = offlineArticleRequest?.let { request ->
                    request.pageUrl == browser.url && request.pageEpoch == mainFrameEpoch &&
                        request.tabId == activeTabId && !privateOpen && currentBrowserWebView === browser
                } == true,
                savingRevision = offlineRevision(browser.url.orEmpty(), true) != null,
                exporting = exportingReaderEpub || pendingEpubArticle != null,
                onExport = export@{
                    if (privateOpen || !profileAvailable || activeTabId != tab.id ||
                        currentBrowserWebView !== browser || readerDocument !== document ||
                        document.blocks.isEmpty() || exportingReaderEpub || pendingEpubArticle != null) return@export
                    pendingEpubArticle = document
                    try {
                        epubDestination.launch("artigo.epub")
                    } catch (_: RuntimeException) {
                        pendingEpubArticle = null
                        Toast.makeText(this@DownloadBrowserActivity, "Não foi possível abrir o local de exportação.", Toast.LENGTH_SHORT).show()
                    }
                },
                onSave = saveArticle@{
                    val site = offlineSite(tab.url) ?: return@saveArticle
                    if (privateOpen || !profileAvailable || savingOfflinePage ||
                        activeTabId != tab.id || currentBrowserWebView !== browser) return@saveArticle
                    val workspace = browserWorkspaceKey
                    val loaded = browser.url.orEmpty()
                    val origin = offlineArticleRequest
                    val currentOrigin = origin?.pageUrl == loaded && origin?.pageEpoch == mainFrameEpoch
                    if (!currentOrigin || readerDocument !== document) return@saveArticle
                    val version = offlineRevision(loaded, true)
                    savingOfflinePage = true
                    scope.launch {
                        val notice = try {
                            saveBrowserOfflineArticle(applicationContext, workspace, site, document,
                                loaded.takeIf { canRetainOfflineSource(loaded) }, version?.parentPageId)
                            if (version != null && offlineRefresh == version) offlineRefresh = null
                            if (version == null) "Artigo salvo na biblioteca offline."
                            else "Nova versão do artigo salva. A cópia anterior foi mantida."
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: OfflineLimitException) {
                            "A biblioteca offline chegou ao limite. Libere espaço e tente novamente."
                        } catch (_: Exception) {
                            "Não foi possível salvar este artigo."
                        } finally {
                            savingOfflinePage = false
                        }
                        Toast.makeText(this@DownloadBrowserActivity, notice, Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
    }
    private fun offer(url: String,agent: String?,disposition: String?,mime: String?,title: String,page: String,
        capture: PlayerMediaCandidate? = null,browserLength:Long?=null,
        providerEstimatedSize:Long?=null,responseObserved:Boolean=false,declaredAudio:Boolean=false) {
        if (!BrowserProfileDownloadPolicy.forwardingEnabled(activeProfileId, profileAvailable)) {
            Toast.makeText(this,
                "A sessão deste perfil não está disponível. Feche e reabra o navegador no mesmo perfil para proteger o download.",
                Toast.LENGTH_LONG).show()
            return
        }
        if(!BrowserDownloadTargetPolicy.allows(url,mime,disposition,responseObserved,capture!=null,declaredAudio)) return
        try {
            DownloadSessionHeaders.flush(applicationContext, activeProfileId)
        } catch (_: Exception) {
            Toast.makeText(this, "Não foi possível preparar a sessão deste perfil para baixar.",
                Toast.LENGTH_LONG).show()
            return
        }
        val headers=Bundle().apply {
            if(!agent.isNullOrBlank())putString("User-Agent",agent)
            if(page.isNotBlank())putString("Referer",page)
            // Only use headers actually observed for this exact URL, never those of another CDN.
            mediaRequests[mediaRequestKey(url)]?.takeIf {android.os.SystemClock.elapsedRealtime()-it.first<120000}?.second?.forEach { (key,value) ->
                if(key.equals("Cookie",true))return@forEach
                val canonical=when(key.lowercase()) {"origin"->"Origin";"referer"->"Referer";"user-agent"->"User-Agent";"authorization"->"Authorization";else->key}
                putString(canonical,value)
            }
            val sameSource=runCatching {
                DownloadHttp.sameOrigin(java.net.URL(tabs.firstOrNull {it.id==activeTabId}?.initialUrl.orEmpty()),java.net.URL(url))
            }.getOrDefault(false)
            if(sameSource)tabs.firstOrNull {it.id==activeTabId}?.headers.orEmpty().forEach {(key,value)->
                if(key.equals("Cookie",true))return@forEach
                // Observed WebView request headers take precedence for their
                // exact resource; Nuvio's headers fill missing values.
                if(!keySet().any{it.equals(key,true)})putString(key,value)
            }
        }
        // Prefer the actual page (top frame) when the video URL belongs to an
        // embedded player or an opaque CDN. Only explicit episode evidence from
        // the page title/URL may supply an automatic anime filename.
        val pageTitle=DownloadIdentity.episodeTitleFromPage(title, web?.url.orEmpty())
            .ifBlank { DownloadIdentity.episodeTitleFromPage(title, page) }
        val filename=DownloadIdentity.browserOfferName(pageTitle,url,disposition,mime,capture!=null)
        offerError=""
        pendingOffer=BrowserDownloadOffer(
            url=url,headers=headers.keySet().associateWith {headers.getString(it).orEmpty()},
            workspaceId=activeProfileId,title=pageTitle.ifBlank { title },filename=filename,capture=capture,
            hlsHint=mime?.contains("mpegurl",ignoreCase=true)==true,
            browserLength=browserLength?.takeIf{
                val extension=url.substringBefore('?').lowercase()
                it>0 && mime?.contains("mpegurl",true)!=true &&
                    mime?.contains("dash+xml",true)!=true &&
                    !listOf(".m3u8",".mpd",".meta4",".metalink",".torrent")
                        .any{suffix -> extension.endsWith(suffix)}
            },
            providerEstimatedSize=providerEstimatedSize?.takeIf {it>0},
        )
    }
    override fun onPause() {
        guideCollectionForeground = false
        guideCollection.cancelPending()
        offlineBatch?.cancel()
        web?.onPause()
        super.onPause()
    }
    override fun onActionModeStarted(mode: android.view.ActionMode) {
        super.onActionModeStarted(mode)
        browserActionMode = mode
    }
    override fun onActionModeFinished(mode: android.view.ActionMode) {
        if (browserActionMode === mode) browserActionMode = null
        super.onActionModeFinished(mode)
    }
    override fun onResume() {
        super.onResume()
        guideCollectionForeground = true
        loadPagePreferences()
        web?.onResume()
    }
    override fun onDestroy() {
        clearGuideCollection()
        offlineBatch?.cancel()
        mediaRequests.clear()
        super.onDestroy()
    }
    companion object {
        private val browserServiceWorkerOwner = java.util.concurrent.atomic.AtomicReference<Any?>(null)
        internal const val EXTRA_OPEN_SITE_MANAGER = "profile.site.manager.open"
        internal const val EXTRA_OPEN_PROFILE_SETTINGS = "profile.settings.open"
        internal const val EXTRA_OPEN_HTTPS_SETTINGS = "browser.https.settings.open"
        fun isVideoLink(url: String): Boolean {
            val path=Uri.parse(url).path.orEmpty().lowercase()
            return listOf(".mp4",".mkv",".webm",".m4v",".mov",".avi",".ts",".m2ts",".flv",".wmv",".3gp",".m3u8",".mpd").any {path.endsWith(it)}
        }
    }
}

@Composable
internal fun BrowserMenuLabel(title: String) {
    Text(
        title,
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        style = MaterialTheme.typography.labelLarge,
        color = vexSectionAccent(),
    )
}
