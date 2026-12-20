package com.reivex.browser.downloads

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Base64
import androidx.documentfile.provider.DocumentFile
import com.reivex.browser.proxy.DownloadProxyFailure
import com.reivex.browser.proxy.DownloadProxySettingsStore
import com.reivex.browser.proxy.DownloadTransferProxy
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.json.JSONObject
import java.io.*
import java.net.HttpURLConnection
import java.security.MessageDigest

/** Single transfer runner shared by UIDT and WorkManager; never two writers for a partial. */
class DownloadEngine internal constructor(private val context: Context, private val store: DownloadStore) {
    constructor(context: Context) : this(context, DownloadStore(context))
    private val limiter=DownloadGlobalLimiter { android.os.SystemClock.elapsedRealtime() }
    private val liveItemPacers = java.util.concurrent.ConcurrentHashMap<String, DownloadDomainRatePacerFactory>()
    private val liveConnections = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val scopedSiteLimiters = java.util.concurrent.ConcurrentHashMap<String, DownloadGlobalLimiter>()
    private val scopedSiteConnections = java.util.concurrent.ConcurrentHashMap<String, DownloadHostConnections>()
    private val queueWindowFinalization = DownloadQueueFinalizationGate()
    suspend fun run(
        onProgress: (String)->Unit, budgetMs: Long = Long.MAX_VALUE, serviceRevision: Long? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val expectedRevision = serviceRevision ?: DownloadManualService.read(context).revision
        if (!DownloadManualService.admits(context, expectedRevision)) return@withContext false
        runner.lock()
        val guards = DownloadPowerGuards(context)
        val bodyHistory = DownloadBodyStats.local(context)
        try {
            if (!DownloadManualService.admits(context, expectedRevision)) return@withContext false
            val advancedRequirements = DownloadAdvancedPreferences(context)
            store.ready()
            // No transfer starts before this pass: the shared runner lock is held.
            store.all().forEach { store.recoverInterruptedTransfer(it) }
            val started=android.os.SystemClock.elapsedRealtime()
            var bodyCheckpoint = started
            var waitingForRequirement=false
            coroutineScope {
                val active=mutableMapOf<String,Job>()
                val activeQueueIds = mutableMapOf<String, String>()
                val queueRateLimiters = mutableMapOf<String, DownloadGlobalLimiter>()
                val preferences=ReiVexPreferences(context)
                var domainRateBatch = DownloadDomainRateBatch(null)
                var hostConnections: DownloadHostConnections? = null
                var idleSince: Long? = null
                while(isActive && DownloadManualService.admits(context, expectedRevision) &&
                    android.os.SystemClock.elapsedRealtime()-started < budgetMs) {
                    val elapsed = android.os.SystemClock.elapsedRealtime()
                    if (elapsed - bodyCheckpoint >= DownloadBodyStats.CHECKPOINT_MILLIS) {
                        bodyCheckpoint = elapsed
                        DownloadBodyStats.checkpoint(bodyHistory)
                    }
                    active.entries.removeAll { it.value.isCompleted }
                    activeQueueIds.keys.retainAll(active.keys)
                    if (active.isEmpty()) {
                        scopedSiteConnections.clear()
                        scopedSiteLimiters.clear()
                        domainRateBatch = domainRateBatch.atIdle(preferences.getPreference(DOWNLOAD_DOMAIN_RATE_RULES, ""))
                        val cap = parseDownloadHostConnectionLimit(preferences.getPreference(DOWNLOAD_MAX_CONNECTIONS_PER_HOST, "0"))
                        hostConnections = cap.takeIf { it > 0 }?.let { DownloadHostConnections(it) }
                    }
                    if (active.isNotEmpty()) idleSince = null
                    val jobs=store.all()
                    for (job in jobs) if (job.id in active) {
                        liveItemPacers[job.id]?.updateItemRate(job.json.optInt(DOWNLOAD_ITEM_RATE))
                        liveConnections[job.id] = job.json.optInt(DOWNLOAD_ITEM_CONNECTIONS)
                    }
                    val groups = store.downloadQueues()
                    // Newly opted-in strict windows pause payload reads through the
                    // same recoverable checkpoint path as constraints/network loss.
                    // A file already being verified or exported must not be interrupted.
                    val windowNow = System.currentTimeMillis()
                    if (active.isNotEmpty() && groups.any { it.window?.strictEnd == true }) {
                        val strictById = groups.mapNotNull { group ->
                            group.window?.takeIf { it.shouldSuspendActive(windowNow) }?.let { group.id }
                        }.toHashSet()
                        jobs.forEach { job ->
                            if (job.state == "DOWNLOADING" && job.queueGroupId in strictById) {
                                queueWindowFinalization.cancelPayload(job.id) { active[job.id]?.cancel() }
                            }
                        }
                    }
                    val queueRates = groups.associate { it.id to it.rateKiB }
                    val queueRateIterator = queueRateLimiters.iterator()
                    while (queueRateIterator.hasNext()) {
                        val (id, rateLimiter) = queueRateIterator.next()
                        val rate = queueRates[id]
                        if (rate != null) rateLimiter.setLimit(rate * 1024L)
                        else if (id !in activeQueueIds.values) queueRateIterator.remove()
                    }
                    val configuredLimit = readDownloadLimit(preferences.getPreference(DOWNLOAD_GLOBAL_RATE,"0"))
                    val backgroundCap = readBackgroundDownloadLimit(preferences.getPreference(DOWNLOAD_BACKGROUND_RATE,"1024"))
                    val backgroundCapEnabled = preferences.getPreference(DOWNLOAD_BACKGROUND_RATE_ENABLED,"false") == "true"
                    val wifiRate = readDownloadNetworkRate(preferences.getPreference(DOWNLOAD_WIFI_RATE, "0"))
                    val cellularRate = readDownloadNetworkRate(preferences.getPreference(DOWNLOAD_CELLULAR_RATE, "0"))
                    val hasNetworkRate = wifiRate > 0L || cellularRate > 0L
                    val unmeteredOnly=preferences.getPreference("downloads.wifi_only","false")=="true"
                    val chargingOnly=preferences.getPreference(DOWNLOAD_CHARGING_ONLY,"false")=="true"
                    val scope = DownloadConnectionScope.read(preferences.getPreference(DOWNLOAD_NETWORK_SCOPE, "LEGACY"))
                    val wifiOnly = scope == DownloadConnectionScope.WIFI ||
                        scope == DownloadConnectionScope.LEGACY &&
                        preferences.getPreference(DOWNLOAD_WIFI_TRANSPORT_ONLY,"false")=="true"
                    val cellularOnly = scope == DownloadConnectionScope.CELLULAR
                    val pauseOnLowBattery=preferences.getPreference(DOWNLOAD_PAUSE_LOW_BATTERY,"false")=="true"
                    val requireVpn=preferences.getPreference(DOWNLOAD_REQUIRE_VPN,"false")=="true"
                    val batteryThreshold = if (pauseOnLowBattery)
                        readDownloadBatteryThreshold(preferences.getPreference(DOWNLOAD_BATTERY_THRESHOLD, ""))
                        else DOWNLOAD_LOW_BATTERY_PERCENT
                    val network = if (unmeteredOnly || wifiOnly || cellularOnly || requireVpn || hasNetworkRate ||
                        scope != DownloadConnectionScope.LEGACY)
                        context.getSystemService(android.net.ConnectivityManager::class.java)
                            ?.let { it.getNetworkCapabilities(it.activeNetwork) } else null
                    val unmetered=network?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)==true
                    val wifi=network?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)==true
                    val vpnActive=network?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)==true
                    val cellular=network?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)==true
                    limiter.setLimit(effectiveDownloadNetworkLimit(
                        existingLimit = effectiveDownloadLimit(
                            configuredLimit, backgroundCap, backgroundCapEnabled, DownloadForegroundTracker.isForeground,
                        ),
                        wifiLimit = wifiRate,
                        cellularLimit = cellularRate,
                        wifi = wifi,
                        cellular = cellular,
                        transportUnknown = hasNetworkRate && (network == null || vpnActive && !wifi && !cellular),
                    ))
                    val batteryManager = if (chargingOnly || pauseOnLowBattery)
                        context.getSystemService(android.os.BatteryManager::class.java) else null
                    val charging=batteryManager?.isCharging==true
                    val batteryPercent = if (pauseOnLowBattery && !charging) runCatching {
                        batteryManager?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
                            ?.takeIf { it in 0..100 }
                    }.getOrNull() else null
                    val blocked=blockedDownloadRequirement(
                        unmeteredOnly=unmeteredOnly, unmetered=unmetered,
                        chargingOnly=chargingOnly, charging=charging,
                        wifiOnly=wifiOnly, wifi=wifi, cellularOnly=cellularOnly, cellular=cellular,
                        wifiOrCellularOnly=scope == DownloadConnectionScope.BOTH,
                        pauseOnLowBattery=pauseOnLowBattery, batteryPercent=batteryPercent,
                        requireVpn=requireVpn, vpnActive=vpnActive, lowBatteryThreshold=batteryThreshold,
                    )
                    if(blocked!=null) {
                        val hadActive=active.isNotEmpty()
                        active.values.forEach {it.cancel()};active.values.joinAll();active.clear()
                        guards.update(false)
                        val current=if(hadActive)store.all() else jobs
                        DownloadSnapshots.publish(current)
                        val now = System.currentTimeMillis()
                        val groupById = groups.associateBy { it.id }
                        val eligibleUnderTarget = current.filteredForHttpTarget(downloadTrafficBudgetStatus(context, now))
                        if(eligibleUnderTarget.none { groupById[it.queueGroupId].allowsQueueStart(now) &&
                            downloadQueueEligible(it.json, now) })break
                        // Release the worker rather than polling while any opt-in transfer
                        // requirement is unmet. Durable scheduling retries when conditions change.
                        onProgress(if (blocked == DownloadRequirement.LOW_BATTERY)
                            "Aguardando bateria chegar a $batteryThreshold%" else blocked.message)
                        waitingForRequirement=true
                        break
                    }
                    val globalParallel=(preferences.getPreference("downloads.parallel","2").toIntOrNull() ?: 2)
                        .coerceIn(1, MAX_QUEUE_SIMULTANEOUS)
                    val limit = if (scope == DownloadConnectionScope.LEGACY) globalParallel else
                        downloadConnectionProfileValue(wifi, cellular,
                            downloadedPositiveNetworkChoice(preferences.getPreference(DOWNLOAD_WIFI_PARALLEL, ""), 1..MAX_QUEUE_SIMULTANEOUS),
                            downloadedPositiveNetworkChoice(preferences.getPreference(DOWNLOAD_CELLULAR_PARALLEL, ""), 1..MAX_QUEUE_SIMULTANEOUS),
                            globalParallel)
                    val queueTime = System.currentTimeMillis()
                    val trafficBudget = downloadTrafficBudgetStatus(context, queueTime)
                    val mobileSizeLimit = readDownloadMobileFileLimit(preferences.getPreference(DOWNLOAD_MOBILE_FILE_LIMIT, "0"))
                    val mobileSizeRestricted = mobileSizeLimit > 0 && mobileFileSizeRestricted(context)
                    val admissible = jobs.filteredForHttpTarget(trafficBudget)
                        .filterNot { it.json.isWaitingForMobileFileSize(mobileSizeLimit, mobileSizeRestricted) }
                    val plannedAdmissions = chooseDownloadQueueAdmissions(admissible, groups, activeQueueIds, limit, queueTime)
                    val thermalAdmission = thermalDownloadAdmission(
                        enabled = advancedRequirements.enabled(AdvancedDownloadFlag.DEFER_THERMAL),
                        sdk = Build.VERSION.SDK_INT, hasCandidate = plannedAdmissions.isNotEmpty(), hasActive = active.isNotEmpty(),
                    ) { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) readDownloadThermalStatus(context) else null }
                    if (thermalAdmission == ThermalDownloadAdmission.DEFER_IDLE) {
                        guards.update(false)
                        DownloadSnapshots.publish(jobs)
                        onProgress("Aguardando o aparelho esfriar para iniciar downloads")
                        // Keep eligibility and server deadlines intact. Use the existing
                        // OS backoff instead of creating a thermal polling worker.
                        waitingForRequirement=true
                        break
                    }
                    val admissions = if (thermalAdmission == ThermalDownloadAdmission.ALLOW) plannedAdmissions else emptyList()
                    for (planned in admissions) {
                        val itemDomainBatch = domainRateBatch
                        val itemHostConnections = hostConnections
                        val itemQueueLimiter = queueRateLimiters.getOrPut(planned.groupId) {
                            DownloadGlobalLimiter { android.os.SystemClock.elapsedRealtime() }.apply {
                                setLimit((queueRates[planned.groupId] ?: 0) * 1024L)
                            }
                        }
                        activeQueueIds[planned.id] = planned.groupId
                        active[planned.id]=launch {
                            try {
                                if (DownloadManualService.admits(context, expectedRevision))
                                    transfer(planned, itemDomainBatch, itemHostConnections, itemQueueLimiter, bodyHistory)
                            } finally {
                                queueWindowFinalization.end(planned.id)
                            }
                        }
                    }
                    // Don't keep a user-initiated foreground notification alive
                    // indefinitely with "0 downloads" while all retryable jobs
                    // are sleeping. WorkManager/JobScheduler will resume the queue.
                    if (active.isEmpty()) {
                        val groupById = groups.associateBy { it.id }
                        if (admissible.none { groupById[it.queueGroupId].allowsQueueStart(queueTime) &&
                                downloadQueueEligible(it.json, queueTime) }) {
                            if (trafficBudget.deferUntil != null && jobs.any {
                                    it.isSubjectToHttpTarget() && groupById[it.queueGroupId].allowsQueueStart(queueTime) &&
                                        downloadQueueEligible(it.json, queueTime)
                                }) onProgress("Meta de downloads HTTP atingida")
                            if (jobs.any { groupById[it.queueGroupId].allowsQueueStart(queueTime) &&
                                    downloadQueueEligible(it.json, queueTime) &&
                                    it.json.isWaitingForMobileFileSize(mobileSizeLimit, mobileSizeRestricted) }
                            ) onProgress("Downloads aguardando Wi-Fi ou Ethernet pelo limite de tamanho")
                            // Release power locks while idle. Do not delay a future scheduled
                            // retry when the service is configured to stop immediately.
                            guards.update(false)
                            val idleAt = idleSince ?: elapsed.also { idleSince = it }
                            val stopNow = DownloadManualService.stopAsSoonAsDrained(context) &&
                                jobs.none { it.state in DownloadState.pending || it.state == "PAUSED" }
                            if (!stopNow && elapsed - idleAt < DownloadManualService.idleDelay(context).milliseconds) {
                                DownloadSnapshots.publish(jobs)
                                onProgress("Fila ociosa • serviço será encerrado")
                                delay(1_000L)
                                continue
                            }
                            break
                        }
                    }
                    guards.update(active.isNotEmpty())
                    DownloadSnapshots.publish(jobs)
                    onProgress("${active.size} download(s) • ${android.text.format.Formatter.formatFileSize(context,jobs.filter { it.state in DownloadState.pending }.sumOf { DownloadLiveProgress.bytesFor(it) })} recebidos")
                    delay(1000)
                }
                active.values.forEach { it.cancel() }
                active.values.joinAll()
            }
            val groupById = store.downloadQueues().associateBy { it.id }
            val now = System.currentTimeMillis()
            DownloadManualService.admits(context, expectedRevision) && (waitingForRequirement || store.all().filteredForHttpTarget(downloadTrafficBudgetStatus(context, now)).any {
                groupById[it.queueGroupId].allowsQueueStart(now) && downloadQueueEligible(it.json, now)
            })
        } finally {
            try {
                DownloadBodyStats.checkpoint(bodyHistory)
                DownloadSnapshots.refresh(context)
                runCatching {DownloadScheduling.publish(context)}
                runCatching {DownloadScheduling.scheduleWakes(context)}
            } finally {guards.close();runner.unlock()}
        }
    }
    private suspend fun preferredProfileConnections(prefs: ReiVexPreferences, item: Int): Int {
        val configured = downloadConnectionCount(prefs.getPreference("downloads.connections", "4"), item)
        if (item in downloadConnectionChoices ||
            DownloadConnectionScope.read(prefs.getPreference(DOWNLOAD_NETWORK_SCOPE, "LEGACY")) == DownloadConnectionScope.LEGACY
        ) return configured
        return readDownloadNetworkOverrides(context, prefs, DOWNLOAD_WIFI_PARTS, DOWNLOAD_CELLULAR_PARTS,
            downloadConnectionChoices, configured)
    }

    private suspend fun preferredProfileRetries(prefs: ReiVexPreferences): Int {
        val configured = readDownloadRetryLimit(prefs.getPreference(DOWNLOAD_RETRY_LIMIT, "0"))
        if (DownloadConnectionScope.read(prefs.getPreference(DOWNLOAD_NETWORK_SCOPE, "LEGACY")) == DownloadConnectionScope.LEGACY)
            return configured
        return readDownloadNetworkOverrides(context, prefs, DOWNLOAD_WIFI_RETRIES, DOWNLOAD_CELLULAR_RETRIES,
            listOf(0, 3, 5, 10), configured)
    }

    private suspend fun transfer(
        planned: DownloadQueueAdmission, domainRateBatch: DownloadDomainRateBatch,
        hostConnections: DownloadHostConnections?, queueLimiter: DownloadGlobalLimiter,
        bodyHistory: DownloadBodyByteHistory,
    ) {
        val id = planned.id
        val advanced = DownloadAdvancedPreferences(context)
        var connection: HttpURLConnection?=null
        var httpResponse: DownloadHttpResponse? = null
        var transferProxy: DownloadTransferProxy? = null
        var progressiveSession: ProgressiveDownloadSession? = null
        var phase=DownloadFailureMessage.Phase.DESTINATION
        var mirrorPieces: MetalinkPieces? = null
        var interruptedBody = false
        var externalTrace: DownloadExternalTransferTrace? = null
        val target = DownloadTransferFile(context, store, id)
        activeTransfers.add(id)
        var rateAttempt: DownloadAttemptMeasurements.Token? = null
        try {
            val claimNow = System.currentTimeMillis()
            val claimBudget = downloadTrafficBudgetStatus(context, claimNow)
            var item=store.claimPending(id, claimNow, planned, liveClock = System::currentTimeMillis,
                canAdmit = { row -> claimBudget.deferUntil == null || !DownloadItem(row).isSubjectToHttpTarget() },
            ) ?: return
            rateAttempt = downloadAttemptMeasurements.begin(id, item.generation, item.bytes)
            val prefs=ReiVexPreferences(context)
            val elapsed = { android.os.SystemClock.elapsedRealtime() }
            val secret=store.secret(item); val headers=secret.optJSONObject("headers") ?: JSONObject()
            val sources = secret.optJSONArray("metalinkSources")
            val metalinkTransfer = sources != null
            if (sources != null && sources.length() > 1) {
                mirrorPieces = secret.optJSONObject(METALINK_PIECES)?.let(MetalinkPieces::fromJson)
            }
            val pieces = mirrorPieces
            val webDavTransfer = secret.has(DOWNLOAD_WEBDAV_SCOPE)
            // Use the isolated client for WebDAV and piece-verified mirrors so
            // system CookieHandler or Authenticator state stays out of these requests.
            val useOkHttp = webDavTransfer || pieces != null || advanced.enabled(AdvancedDownloadFlag.OKHTTP)
            val ordinaryOnly = metalinkTransfer || webDavTransfer
            val mirrorIndex = item.json.optInt("metalinkMirrorIndex")
            val sourceUrl = if (sources != null) sources.getString(mirrorIndex) else secret.getString("url")
            val binding=downloadSessionBinding(secret, item.json.optBoolean(DOWNLOAD_EXTERNAL_INITIAL_GET))
            externalTrace = if (binding.externalSessionIsolated && !ordinaryOnly) DownloadExternalTransferTrace() else null
            val workspaceId=binding.workspaceId
            val browserProfileBound=binding.browserProfileBound
            val siteRule = if (browserProfileBound) BrowserSiteDownloadRulesStore(context).read(workspaceId, sourceUrl) else null
            val siteKey = siteRule?.let { "$workspaceId|${siteTransferOrigin(sourceUrl)}" }
            val siteLimiter = siteRule?.rateKiB?.let { rate -> scopedSiteLimiters.computeIfAbsent(checkNotNull(siteKey)) {
                DownloadGlobalLimiter(elapsed).apply { setLimit(rate * 1024L) }
            } }
            val hostAdmission = siteRule?.connections?.let { cap ->
                val scoped = scopedSiteConnections.computeIfAbsent(checkNotNull(siteKey)) { DownloadHostConnections(cap) }
                DownloadSiteHostAdmission(hostConnections, scoped, DownloadHttp.validateUrl(sourceUrl).host)
            } ?: hostConnections
            val pacerFactory=DownloadDomainRatePacerFactory(
                limiter,item.json.optInt(DOWNLOAD_ITEM_RATE),domainRateBatch.rules,domainRateBatch.limiters,elapsed,
                queueLimiter,siteLimiter,liveItemRate = true,
            )
            liveItemPacers[id] = pacerFactory
            val pacer=pacerFactory.forHost(null)
            val profileCookieProvider = isolatedDownloadCookieProvider(ordinaryOnly || binding.externalSessionIsolated) {
                DownloadSessionHeaders.cookieProviderSuspending(context, workspaceId, browserProfileBound)
            }
            val siteOrigin = if (siteRule?.omitProfileCookies == true) siteTransferOrigin(sourceUrl) else null
            val cookieProvider: DownloadCookieProvider = { targetUrl ->
                if (siteOrigin != null && siteTransferApplies(browserProfileBound, targetUrl, siteOrigin)) null
                else profileCookieProvider(targetUrl)
            }
            val sourcePath=android.net.Uri.parse(sourceUrl).path.orEmpty()
            val hls=!ordinaryOnly && (item.json.optBoolean("hls") || sourcePath.endsWith(".m3u8",true))
            val dash=!ordinaryOnly && (item.json.optBoolean("adaptiveDash") || sourcePath.endsWith(".mpd",true))
            val mediaDowngradeAllowed = !ordinaryOnly && DownloadHttp.isLikelyMediaResource(
                sourceUrl, item.name, item.mime,
                managedMedia = item.json.has("playerCapture") || hls || dash,
            )
            transferProxy = DownloadProxySettingsStore(context)
                .openAttempt(workspaceId.takeIf { browserProfileBound }, siteRule?.proxy)
            val directFile = !ordinaryOnly && !item.json.optBoolean("hls") && !item.json.optBoolean("adaptiveDash") &&
                !sourcePath.endsWith(".m3u8", true) && !sourcePath.endsWith(".mpd", true)
            val configuredMobileLimit = if (!ordinaryOnly)
                readDownloadMobileFileLimit(prefs.getPreference(DOWNLOAD_MOBILE_FILE_LIMIT, "0")) else 0L
            val streamMobileGuard = configuredMobileLimit.takeIf { it > 0 }?.let {
                MobileFileSizeGuard(it, elapsed) { mobileFileSizeRestricted(context) }
            }
            val observedMobileLimit = if (directFile) configuredMobileLimit else 0L
            val mobileGuard = observedMobileLimit.takeIf { it > 0 }?.let {
                MobileFileSizeGuard(it, elapsed) { mobileFileSizeRestricted(context) }
            }
            // When a file-size cap applies, a requested restart must first
            // prove a usable whole response. Keep old bytes during negotiation.
            val requestedRestart = item.json.optBoolean("restart")
            // Do not truncate a saved HLS checkpoint on restricted mobile
            // before a usable replacement is admitted. Resume over Wi-Fi first.
            if (requestedRestart && (hls || dash)) streamMobileGuard?.check(null, immediately = true)
            val deferredExplicitRestart = mobileGuard != null && requestedRestart
            target.prepare(adaptiveSource = !webDavTransfer && (sourcePath.endsWith(".m3u8", true) || sourcePath.endsWith(".mpd", true)))
            progressiveSession = item.takeIf(::isProgressiveMediaCandidate)
                ?.let { ProgressiveTransferRegistry.forDownload(context, it) }
            progressiveSession?.bind(item.generation)
            val file=store.partial(id) // Only used for previously started legacy transfers.
            if(item.json.optBoolean("restart") && !deferredExplicitRestart) {
                target.open().use { it.setLength(0); it.sync() }
                item=store.mutate(id) {
                    it.put("generation",it.optLong("generation")+1).put("bytes",0).put("total",-1).put("restart",false).remove("validator")
                    it.remove("weakEtag"); it.remove("lastModified")
                    it.remove(ADAPTIVE_OUTPUT_FORMAT)
                    it.remove(METALINK_RECHECK_PREFIX)
                    it.remove("serverHash"); it.put("hlsIndex",0); it.remove("hlsFingerprint"); it.remove("progressiveRanges"); it.remove(SPARSE_HTTP_CHECKPOINT); it.put("episodeCommittedBytes",0)
                    if(it.has("playerCapture"))it.put("captureApproved",false).put("captureProbeStage",0)
                }
                progressiveSession?.reset(item.generation)
            }
            // A crash can leave uncommitted bytes. Only persisted, fsynced bytes are reusable.
            var offset=minOf(item.bytes,target.size())
            val recheckMirror = pieces != null && item.json.optBoolean(METALINK_RECHECK_PREFIX)
            if (pieces != null && recheckMirror && offset > 0) {
                // Validators belong to their origin. Only complete pieces that
                // still match the approved manifest may seed the next response.
                val expectedGeneration = item.generation
                val coroutine = currentCoroutineContext()
                val statePoller = DownloadStatePoller({ isDownloading(id) }, elapsed)
                offset = target.inputStream().use { input ->
                    pieces.verifiedPrefix(input, offset) {
                        coroutine.ensureActive()
                        statePoller.isDownloading()
                    }
                } ?: return
                if (!isDownloading(id)) return
                item = store.mutate(id) {
                    if (it.optLong("generation") == expectedGeneration && it.optString("state") == "DOWNLOADING") {
                        it.put("bytes", offset).put("total", pieces.size)
                    }
                }
                if (item.generation != expectedGeneration || item.state != "DOWNLOADING") return
            }
            // Keep candidate sparse bytes physically present until negotiation and
            // digest validation. Neither the player nor progress sees them yet.
            val savedSparse = item.json.optJSONObject(SPARSE_HTTP_CHECKPOINT)?.takeIf {
                progressiveSession != null && !item.json.optBoolean("parallelDisabled") &&
                    !item.json.optBoolean("hls") && !item.json.optBoolean("adaptiveDash") &&
                    offset == item.bytes && SparseHttpCheckpoint.canKeep(item.json)
            }
            if (savedSparse == null && !deferredExplicitRestart) {
                target.open().use { it.setLength(offset); it.sync() }
                if (item.json.has(SPARSE_HTTP_CHECKPOINT)) store.mutate(id) { it.remove(SPARSE_HTTP_CHECKPOINT) }
            }
            progressiveSession?.reset(item.generation)
            val requestHeaders=DownloadSessionHeaders.resolve(
                context,sourceUrl,headers.keys().asSequence().associateWith {headers.getString(it)},
                cookieProvider,browserProfileBound,
            )
            store.mutate(id) {
                it.put("requestHeaderNames",requestHeaders.keys.sorted().joinToString(",").take(512))
                externalTrace?.save(it)
            }
            phase=DownloadFailureMessage.Phase.CONNECTION
            var resume=if (deferredExplicitRestart) 0L else offset
            val connectionOverride = item.json.optInt(DOWNLOAD_ITEM_CONNECTIONS)
            val configuredConnections = minOf(preferredProfileConnections(prefs, connectionOverride), siteRule?.connections ?: DOWNLOAD_MAX_HTTP_CONNECTIONS)
            val execution = DownloadHttpExecution.from(prefs.getPreference(DOWNLOAD_HTTP_EXECUTION, ""))
            val adaptiveConnections = execution == DownloadHttpExecution.TURBO ||
                advanced.enabled(AdvancedDownloadFlag.ADAPTIVE_HTTP_CONNECTIONS)
            val connections = effectiveAdaptiveConnections(configuredConnections,
                item.json.optInt(DOWNLOAD_ADAPTIVE_CONNECTION_CAP), adaptiveConnections, connectionOverride)
            val storedIdentity = if (deferredExplicitRestart || recheckMirror) DownloadResumeIdentity()
                else storedDownloadResumeIdentity(
                    item.json.optString("validator"),
                    item.json.optString("weakEtag"),
                    item.json.optString("lastModified"),
                )
            val validator = storedIdentity.ifRangeValidator
            val externalHandoff = !ordinaryOnly && !browserProfileBound && item.json.optBoolean(EXTERNAL_HTTP_HANDOFF)
            val streamOutput=preferredStreamOutputFormat(item.json.optString(DOWNLOAD_STREAM_OUTPUT_FORMAT))
            // Without a strong validator the prefix is not discarded up
            // front: the resume range is requested anyway (weak ETag is
            // never sent as If-Range) and confirmedDownloadResume checks
            // the 206, Content-Range, total and any identity evidence
            // before appending. Only a prefix with no identity evidence
            // and no known total has nothing to confirm against, so it is
            // replaced after a usable whole response is confirmed.
            val replaceUnvalidatedPrefix = resume > 0 && storedIdentity.isEmpty &&
                item.total <= 0L && !recheckMirror && !hls && !dash
            if(!isDownloading(id)) return
            if ((hls || dash) && DownloadPublicationPolicy.assembledAdaptiveCanBeSaved(
                    item.json.optString(ADAPTIVE_OUTPUT_FORMAT),streamOutput.name,resume,item.bytes,item.total)) {
                phase=DownloadFailureMessage.Phase.FINISHING
                verifyAndSave(id,target)
                return
            }
            if(hls) {
                progressiveSession?.setAssessment(ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.ADAPTIVE_MANIFEST))
                phase=DownloadFailureMessage.Phase.TRANSFER
                if(receiveHls(id,sourceUrl,requestHeaders,target,pacer,
                        cookieProvider,browserProfileBound,streamOutput,streamMobileGuard,transferProxy)) {
                    phase=DownloadFailureMessage.Phase.FINISHING
                    verifyAndSave(id,target)
                }
                return
            }
            if(dash) {
                progressiveSession?.setAssessment(ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.ADAPTIVE_MANIFEST))
                phase=DownloadFailureMessage.Phase.TRANSFER
                if(receiveDash(id,sourceUrl,target,requestHeaders,cookieProvider,browserProfileBound,streamOutput,pacer,streamMobileGuard,transferProxy)) {
                    phase=DownloadFailureMessage.Phase.FINISHING
                    verifyAndSave(id,target)
                }
                return
            }
            // Fully received files interrupted during verification/export need no redownload.
            if(item.total>=0 && resume==item.total && resume>0) {
                verifyAndSave(id,target); return
            }
            val responseHosts = if (domainRateBatch.rules.isEmpty()) null else linkedSetOf(DownloadHttp.validateUrl(sourceUrl).host)
            val mirrorRangeEnd = pieces?.size?.minus(1)?.takeIf { recheckMirror && resume > 0 }
            var replacePriorPrefix = replaceUnvalidatedPrefix || deferredExplicitRestart
            if (replacePriorPrefix) resume = 0
            val externalFirstGet = keepInitialExternalResponse(resume, item.json.optBoolean(DOWNLOAD_EXTERNAL_INITIAL_GET))
            var keepInitialResponse = replacePriorPrefix || externalFirstGet
            suspend fun openDirect(
                start: Long, forceWhole: Boolean, omitValidator: Boolean = false,
            ): DownloadHttpResponse {
                val useInitialRange = !forceWhole && preferNewDownloadRange(start,connections,item.json.optBoolean("parallelDisabled"))
                externalTrace?.opening(forceWhole, useInitialRange || (!forceWhole && start > 0L),
                    useOkHttp, transferProxy != null)
                return DownloadHttp.connectTransfer(sourceUrl,requestHeaders,start,
                    if (forceWhole || omitValidator) null else validator,
                    end=mirrorRangeEnd.takeUnless { forceWhole },
                    preferInitialRange=!externalHandoff && useInitialRange,
                    closeAfterResponse=true,
                    // External opaque links may be one-use. Never automatically replay
                    // the first whole GET as a different request on HTML.
                    retryHtmlWithSelfReferer=(!ordinaryOnly && start==0L && !externalFirstGet),
                    allowMediaHttpDowngrade=mediaDowngradeAllowed,
                    followRedirects=!webDavTransfer,
                    redirectCookieProvider=cookieProvider, useOkHttp = useOkHttp,
                    transferProxy = transferProxy,
                    browserProfileBound=browserProfileBound,
                    onRedirectHost = if (responseHosts == null && externalTrace == null) null else { redirectHost ->
                        responseHosts?.add(redirectHost)
                        externalTrace?.redirected()
                    },
                    hostConnections = hostAdmission, originUserAgent = siteRule?.downloadUserAgent, stillActive = { isDownloading(id) })
            }
            var attempt = openDirect(resume, keepInitialResponse)
            httpResponse = attempt
            connection = attempt.connection
            var code = attempt.connection.responseCode
            if (code == 416 && mobileGuard != null && !replacePriorPrefix &&
                (resume > 0L || !keepInitialResponse)) {
                // 416 never confirms the size of a usable complete response.
                // Close it and negotiate at most one whole GET without losing the prefix.
                attempt.close()
                httpResponse = null
                connection = null
                if (!isDownloading(id)) return
                replacePriorPrefix = true
                keepInitialResponse = true
                resume = 0L
                attempt = openDirect(0L, forceWhole = true)
                httpResponse = attempt
                connection = attempt.connection
                code = attempt.connection.responseCode
            }
            var tried403Fallback = false
            if (code == 403 && !webDavTransfer) {
                val refusedHadInitialRange = resume == 0L && !keepInitialResponse &&
                    !externalHandoff &&
                    preferNewDownloadRange(resume,connections,item.json.optBoolean("parallelDisabled"))
                val fallback = DownloadHttp.download403Fallback(
                    resumeOffset = resume,
                    refusedRequestHadRange = resume > 0L || refusedHadInitialRange,
                    refusedRequestHadIfRange = resume > 0L && validator != null,
                    externalHandoff = externalHandoff || externalFirstGet,
                    webDav = webDavTransfer,
                    mirrorManaged = pieces != null || mirrorRangeEnd != null,
                )
                if (fallback != DownloadHttp.Download403Fallback.NONE && isDownloading(id)) {
                    // One different shape only: plain GET for a fresh item
                    // whose initial range was refused, or the same resume
                    // range without If-Range. The saved prefix stays on
                    // disk either way until a usable response is confirmed.
                    attempt.close()
                    httpResponse = null
                    connection = null
                    tried403Fallback = true
                    attempt = when (fallback) {
                        DownloadHttp.Download403Fallback.WHOLE_GET -> {
                            keepInitialResponse = true
                            openDirect(0L, forceWhole = true)
                        }
                        else -> openDirect(resume, forceWhole = false, omitValidator = true)
                    }
                    httpResponse = attempt
                    connection = attempt.connection
                    code = attempt.connection.responseCode
                }
            }
            externalTrace?.received(code, connection)
            val actualHost=connection.url.host.orEmpty().take(255)
            responseHosts?.add(actualHost)
            val hostPacer=if (responseHosts == null) pacer else pacerFactory.forHosts(responseHosts)
            store.mutate(id) {
                it.put("lastHttpStatus",code)
                it.put("effectiveHost",actualHost)
                it.remove(DOWNLOAD_LAST_DNS_STAGE)
                externalTrace?.save(it)
            }
            if(webDavTransfer && code in setOf(401, 403, 404, 410))
                throw PermanentFailure("O servidor recusou o arquivo WebDAV (HTTP $code). Revise o arquivo novamente em Ferramentas → WebDAV.", code)
            if(code==401) throw PermanentFailure("O servidor solicitou autenticação (HTTP 401). Abra novamente o vídeo no navegador e capture o link.",code)
            if(code==403) throw PermanentFailure(
                if (tried403Fallback)
                    "O servidor recusou o download (HTTP 403), mesmo com outra forma de pedido. A parte já baixada foi preservada: toque em Retomar para tentar novamente ou em Atualizar link se a sessão tiver expirado."
                else
                    "O servidor recusou o download (HTTP 403). A parte já baixada foi preservada: toque em Retomar para tentar novamente ou capture/atualize o link se a sessão tiver expirado.",
                code)
            if(code==404 || code==410) throw PermanentFailure("Arquivo não encontrado ou link expirado (HTTP $code). Atualize o link para continuar; a parte já baixada foi preservada.",code)
            if (code == 416) {
                if (replacePriorPrefix || mobileGuard != null)
                    throw IOException("O servidor ainda não oferece uma resposta completa.")
                restart(id, target, progressiveSession)
                throw IOException("Faixa anterior indisponível; reiniciando")
            }
            val retryResponse = connection
            throwIfRetryableDownloadHttpStatus(code) { retryResponse.getHeaderField("Retry-After") }
            if(code !in setOf(200,206)) throw PermanentFailure("O servidor recusou o download (HTTP $code)",code)
            if (replacePriorPrefix && code != 200)
                throw IOException("O servidor não confirmou uma resposta completa para substituir o arquivo parcial.")
            if(connection.getHeaderField("Content-Encoding")?.let { it!="identity" }==true) throw PermanentFailure("O servidor enviou uma representação comprimida incompatível com a retomada")
            val range=DownloadHttp.rangeOrUnknownTotal(connection.getHeaderField("Content-Range"))
            val headerMime = connection.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            val directBodyGuard = mobileGuard?.takeUnless { headerMime.contains("mpegurl") || headerMime.contains("dash+xml") }
            val verifiedMobileSize = directBodyGuard?.let {
                // An unknown complete length verifies no size for the cap.
                verifiedMobileResponseSize(code, connection.getHeaderField("Content-Length"),
                    range?.takeIf { it.total > 0L },
                    resume, connection.getHeaderField("Transfer-Encoding"))
            }
            directBodyGuard?.check(verifiedMobileSize, immediately = true)
            if (mirrorRangeEnd != null && code == 206 &&
                (range == null || range.start != resume || range.end != mirrorRangeEnd ||
                    range.total != mirrorRangeEnd + 1)
            ) {
                restart(id,target,progressiveSession)
                throw IOException("O espelho não confirmou a faixa do arquivo; reiniciando com segurança")
            }
            val fallbackResource=item.json.optString("rangeFallbackResource")
            if (resume > 0L && code == 206 && !recheckMirror && fallbackResource.isNotBlank() &&
                !RangeFallbackCheckpoint.matches(item.total, validator, fallbackResource, range?.total,
                    connection.getHeaderField("ETag"), DownloadStore.digest(ResolvedDownloadResource.key(sourceUrl, connection.url.toString()).toByteArray()))) {
                restart(id,target,progressiveSession)
                throw IOException("O servidor não confirmou a versão da parte salva; reiniciando com segurança")
            }
            if(code==206 && (range==null || range.start!=resume ||
                (range.total<=0L && resume==0L))) throw PermanentFailure("O servidor retornou uma faixa de bytes inválida")
            if(resume>0 && code==200) {
                restart(id,target,progressiveSession); resume=0
                item=store.get(id) ?: return
            }
            val responseETag = connection.getHeaderField("ETag")
            val responseIdentity = downloadResumeIdentity(
                responseETag, connection.getHeaderField("Last-Modified"))
            // Empty when the server gave no If-Range validator; the range
            // planner and checkpoint checks treat empty as "not strong".
            val newValidator = responseIdentity.ifRangeValidator ?: ""
            val length=connection.getHeaderFieldLong("Content-Length",-1)
            if(range!=null && length>=0 && length!=range.end-range.start+1) throw PermanentFailure("O tamanho e a faixa retornados pelo servidor não conferem")
            val responseEnd=range?.end?.plus(1)
            // A 206 with unknown complete length ("bytes a-b/*") keeps the
            // stored total as the size anchor; identity is checked below.
            val total=range?.total?.takeIf { it > 0L }
                ?: item.total.takeIf { resume > 0L && code == 206 && it > 0L }
                ?: if (code == 206) -1L
                else length.takeIf { it >= 0L } ?: pieces?.size ?: -1L
            if(resume>0 && code==206 && !recheckMirror && !confirmedDownloadResume(
                    resume,code,storedIdentity,responseIdentity,item.total,
                    range?.total ?: total,range?.start,range?.end,length,
                )) {
                restart(id,target,progressiveSession)
                throw IOException("O servidor não confirmou a versão e o tamanho do arquivo salvo; reiniciando com segurança")
            }
            val contentType=headerMime
            if(item.json.has("playerCapture") && contentType.startsWith("image/"))throw DownloadCaptureGuard.Rejected("A captura retornou uma imagem, não o episódio")
            val disposition=connection.getHeaderField("Content-Disposition")
            val htmlAttachment = DownloadPublicationPolicy.namedHtmlAttachment(disposition)
            if(contentType in setOf("text/html","application/xhtml+xml") && !htmlAttachment)
                throw PermanentFailure("Este link abre uma página. Informe o link direto do arquivo.")
            if(!ordinaryOnly && contentType.contains("mpegurl",true)) {
                phase=DownloadFailureMessage.Phase.TRANSFER
                checkNotNull(httpResponse).close(); httpResponse=null; connection=null
                restart(id,target,progressiveSession, clearExplicitRestart = deferredExplicitRestart)
                store.mutate(id){it.put("hls",true)}
                progressiveSession?.setAssessment(ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.ADAPTIVE_MANIFEST))
                if(receiveHls(id,sourceUrl,requestHeaders,target,pacer,
                        cookieProvider,browserProfileBound,streamOutput,streamMobileGuard,transferProxy)) verifyAndSave(id,target)
                return
            }
            if(!ordinaryOnly && contentType.contains("dash+xml",true)) {
                phase=DownloadFailureMessage.Phase.TRANSFER
                checkNotNull(httpResponse).close(); httpResponse=null; connection=null
                restart(id,target,progressiveSession, clearExplicitRestart = deferredExplicitRestart)
                progressiveSession?.setAssessment(ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.ADAPTIVE_MANIFEST))
                store.mutate(id){it.put("adaptiveDash",true)}
                if(receiveDash(id,sourceUrl,target,requestHeaders,cookieProvider,browserProfileBound,streamOutput,pacer,streamMobileGuard,transferProxy))
                    verifyAndSave(id,target)
                return
            }
            // Only a known local volume supports preventive checks. SAF can
            // point at another volume or cloud and must report actual write errors.
            val volumePath = when {
                !target.isPublic -> store.directory.path
                target.uri?.authority == MediaStore.AUTHORITY &&
                    target.uri?.pathSegments?.firstOrNull() == "external_primary" ->
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path
                else -> null
            }
            val space = volumePath?.let { path ->
                DownloadSpaceGuard(elapsed, { runCatching { StatFs(path).availableBytes }.getOrNull() }).also {
                    // The replacement will release the old bytes on this same volume.
                    val creditedBytes = if (replacePriorPrefix) offset else resume
                    it.preflight(if (total > 0) (total - creditedBytes).coerceAtLeast(0L) else 0L)
                }
            }
            val responseForDigest = connection
            val digestHeaders by lazy(LazyThreadSafetyMode.NONE) { responseForDigest.headerFields }
            fun digestField(name: String): List<String> =
                digestHeaders.entries.filter { it.key.equals(name, ignoreCase = true) }.flatMap { it.value }
            val serverHash = DownloadHttpDigestPolicy.select(
                resume, code, responseForDigest.getHeaderField("Content-Range"),
                responseForDigest.getHeaderField("Content-Encoding"), contentType,
                reprDigest = { digestField("Repr-Digest") },
                contentDigest = { digestField("Content-Digest") },
                legacy = { serverHash(responseForDigest) },
            )
            val resolvedUrl=connection.url.toString()
            val responseResourceFingerprint = if (RangeFallbackCheckpoint.strong(newValidator) && total > 0L)
                DownloadStore.digest(ResolvedDownloadResource.key(sourceUrl, resolvedUrl).toByteArray()) else null
            val responseFileName=DownloadResourceIdentity.resolvedName(disposition,resolvedUrl,sourceUrl,contentType)
            if (replacePriorPrefix) {
                directBodyGuard?.check(verifiedMobileSize, immediately = true)
                if (!isDownloading(id)) return
                restart(id, target, progressiveSession, clearExplicitRestart = deferredExplicitRestart)
                item = store.get(id) ?: return
            }
            store.mutate(id) {
                // Keep independently verified HTTP file identity so a bogus
                // page-derived '.mp4' can be corrected after inspecting bytes.
                // Do not treat an attachment as a video because of its page title.
                it.remove(DOWNLOAD_MOBILE_FILE_HOLD)
                if(DownloadFileKind.isOrdinaryFileName(responseFileName))
                    it.put("responseFileName",responseFileName)
                else it.remove("responseFileName")
                if(DownloadFileKind.isOrdinaryMime(contentType)) {
                    it.put("responseMime",contentType)
                    it.put("mime",contentType)
                } else it.remove("responseMime")
                if(it.optBoolean("automaticName") && !it.has("playerCapture")) {
                    val previous=it.optString("name")
                    val declared=DownloadResourceIdentity.authoritativeName(disposition)!=null
                    val externalMimeName = if (externalTrace != null && !declared)
                        DownloadResourceIdentity.externalResponseExtension(contentType)?.let { "download.$it" }
                    else null
                    val friendlyRefinement = if (externalMimeName != null &&
                        '.' !in previous && !DownloadIdentity.isGenericMediaName(previous) &&
                        (responseFileName == null || DownloadIdentity.isGenericMediaName(responseFileName))) {
                        "$previous.${DownloadFileKind.extension(externalMimeName)}"
                    } else null
                    val candidate=friendlyRefinement ?: responseFileName ?: externalMimeName
                    if(!candidate.isNullOrBlank() && candidate.length<=200 &&
                        candidate.none { char -> char=='/' || char=='\\' || char.code<32 } &&
                        (declared || candidate == externalMimeName || !DownloadIdentity.isGenericMediaName(candidate))) {
                        val episodeContext=Regex("""(?i)(?:epis[oó]dio|episode|ep)[\s._-]*\d+""")
                            .containsMatchIn(previous)
                        val matchingStem=previous.substringBeforeLast('.',previous)
                            .equals(candidate.substringBeforeLast('.',candidate),true)
                        if((!episodeContext || !DownloadPublicationPolicy.managedVideo(
                                it.has("playerCapture"),it.optBoolean("hls"),it.optBoolean("adaptiveDash"))) &&
                            (DownloadIdentity.isGenericMediaName(previous) || matchingStem || declared || friendlyRefinement != null)) {
                            it.put("name",candidate).put("serverNameResolved",true)
                            // The virtual URI is the stable player source. Server name
                            // refinement updates the label and public row only.
                        }
                    }
                }
                it.put("total",total).put("validator",newValidator)
                if (responseIdentity.weakEtag != null) it.put("weakEtag",responseIdentity.weakEtag)
                else it.remove("weakEtag")
                if (responseIdentity.lastModified != null) it.put("lastModified",responseIdentity.lastModified)
                else it.remove("lastModified")
                if(contentType.startsWith("video/")) it.put("mime",contentType)
                if(resume==0L) { it.remove("rangeFallbackResource"); it.remove("serverHash"); it.remove("serverHashType"); it.put("hlsIndex",0); it.remove("hlsFingerprint") }
                if (responseResourceFingerprint != null) {
                    it.put("rangeFallbackResource", responseResourceFingerprint)
                    // The validated remainder and its strong ETag now bind retries to this mirror.
                    if (mirrorRangeEnd != null && code == 206 && responseETag == newValidator &&
                        it.optLong("generation") == item.generation && it.optString("state") == "DOWNLOADING"
                    ) it.remove(METALINK_RECHECK_PREFIX)
                }
                if(serverHash!=null) it.put("serverHash",serverHash.first).put("serverHashType",serverHash.second)
            }
            item = store.get(id) ?: return
            if (progressiveSession == null && isProgressiveMediaCandidate(item)) {
                progressiveSession = ProgressiveTransferRegistry.forDownload(context, item)
                progressiveSession?.bind(item.generation)
            }
            val rangeSafe = ProgressiveRangePolicy.canPrioritize(
                code,connection.getHeaderField("Accept-Ranges"),range,total,length,newValidator,
                connection.getHeaderField("Content-Encoding"),item.json.optBoolean("parallelDisabled"),
            )
            progressiveSession?.configure(item.generation,total,rangeSafe,resume)
            // The browser/server may refine the name or extension after enqueue.
            // Reflect that on the public row without changing the virtual player URI.
            runCatching { target.syncName() }
            phase=DownloadFailureMessage.Phase.TRANSFER
            // Keep the first successful GET for external opaque, signed, or redirected handoffs.
            val keepHandoffResponse = savedSparse == null &&
                ExternalHttpRangePolicy.keepResponse(externalHandoff, sourceUrl, resolvedUrl)
            val useExistingParallelRanges = !keepHandoffResponse && !keepInitialResponse && connections>1 && rangeSafe &&
                meetsDownloadSplitThreshold(total, prefs.getPreference(DOWNLOAD_MINIMUM_SPLIT_MIB,"4")) &&
                !item.json.optBoolean("parallelDisabled")
            // Keep ordinary downloads on their established contiguous path. Progressive range
            // scheduling is enabled only when the negotiated downloader would already split.
            val useProgressiveRanges = ProgressiveRangePolicy.shouldPrioritize(
                progressiveSession != null, rangeSafe, connections, useExistingParallelRanges,
                item.json.optBoolean("parallelDisabled"),
            )
            val reusableSparse = savedSparse?.takeIf { useProgressiveRanges && code == 206 && resume == offset }
            if (savedSparse != null && reusableSparse == null) {
                target.open().use { it.setLength(resume); it.sync() }
                store.mutate(id) { it.remove(SPARSE_HTTP_CHECKPOINT) }
            }
            suspend fun receiveParallelRanges() {
                // Each fragment must still refer to the negotiated resource, and only a strong
                // tag plus the same total can make a committed prefix reusable.
                val knownResource = resolvedUrl
                // A hard host cap already limits these requests. Plan around that cap
                // only on the opted-in direct HTTP path, to avoid tiny queued ranges.
                val plannedWorkers = plannedAdaptiveRangeWorkers(
                    configured = connections, globalHostCap = hostAdmission?.limit ?: 0,
                    adaptiveEnabled = adaptiveConnections, manualOverride = connectionOverride,
                    eligible = useExistingParallelRanges && !ordinaryOnly &&
                        progressiveSession == null && !hostPacer.rateLimited && domainRateBatch.rules.isEmpty(),
                )
                val defaultConnections = if (connectionOverride in downloadConnectionChoices)
                    preferredProfileConnections(prefs, 0) else configuredConnections
                val defaultPart = prefs.getPreference(DOWNLOAD_HTTP_PART_MIB, "1")
                val preferredPart = if (DownloadConnectionScope.read(prefs.getPreference(DOWNLOAD_NETWORK_SCOPE, "LEGACY")) ==
                    DownloadConnectionScope.LEGACY) defaultPart else
                    readDownloadNetworkOverrides(context, prefs, DOWNLOAD_WIFI_PART_SIZE, DOWNLOAD_CELLULAR_PART_SIZE,
                        listOf(1, 2, 4), defaultPart.toIntOrNull() ?: 1).toString()
                directBodyGuard?.check(verifiedMobileSize, immediately = true)
                checkNotNull(httpResponse).close(); httpResponse=null; connection=null
                val complete = try {
                    DownloadRanges.receive(context,store,id,sourceUrl,requestHeaders,target,
                        resume,total,newValidator,plannedWorkers,hostPacer,expectedResource=knownResource,
                        partPreference=preferredPart,
                        minimumPartBytes=downloadHttpMinPartBytes(prefs.getPreference(DOWNLOAD_HTTP_MIN_PART_KIB,"0")),
                        nextWorkerCap = if (useExistingParallelRanges && !ordinaryOnly && progressiveSession == null) {
                            {
                                val changed = liveConnections[id]?.takeIf { it != connectionOverride }
                                changed?.let { chosen ->
                                    minOf(chosen.takeIf { it in downloadConnectionChoices } ?: defaultConnections,
                                        hostAdmission?.limit ?: DOWNLOAD_MAX_HTTP_CONNECTIONS)
                                }
                            }
                        } else null,
                        preallocate = advanced.enabled(AdvancedDownloadFlag.PREALLOCATE),
                        rolling = execution == DownloadHttpExecution.EXISTING && advanced.enabled(AdvancedDownloadFlag.RANGE_WINDOW),
                        intelligent = execution == DownloadHttpExecution.SMART && !ordinaryOnly,
                        balanceTail = execution == DownloadHttpExecution.TURBO || execution == DownloadHttpExecution.SMART ||
                            (execution == DownloadHttpExecution.EXISTING &&
                                !advanced.enabled(AdvancedDownloadFlag.RANGE_WINDOW) &&
                                advanced.enabled(AdvancedDownloadFlag.BALANCE_HTTP_TAIL)),
                        turboMetered = if (execution == DownloadHttpExecution.TURBO && useExistingParallelRanges &&
                            !ordinaryOnly && progressiveSession == null && !hostPacer.rateLimited &&
                            connectionOverride !in downloadConnectionChoices && domainRateBatch.rules.isEmpty()) {
                            val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
                            val meter = cm?.isActiveNetworkMetered
                            meter ?: true
                        } else null,
                        useOkHttp = useOkHttp,
                        transferProxy = transferProxy,
                        redirectCookieProvider=cookieProvider,browserProfileBound=browserProfileBound,
                        progressiveSession=progressiveSession.takeIf { useProgressiveRanges },
                        allowMediaHttpDowngrade=mediaDowngradeAllowed,
                        followRedirects=!webDavTransfer,
                        savedSparse=reusableSparse,
                        space=space,
                        inspectionGeneration = item.generation,
                        progressiveBlockBytes=(if (hostPacer.rateLimited) 1L else
                            (preferredPart.toLongOrNull()
                                ?.takeIf { it in 1L..4L } ?: 1L)) * 1024L * 1024L,
                        pacerForHosts = if (domainRateBatch.rules.isEmpty()) null else pacerFactory::forHosts,
                        hostConnections = hostAdmission, originUserAgent = siteRule?.downloadUserAgent,
                        onBodyBytesRead = bodyHistory::record,
                        beforeBodyRead = directBodyGuard?.let { guard -> { immediate -> guard.check(verifiedMobileSize, immediate) } })
                } catch(cancelled: CancellationException) { throw cancelled }
                catch(rejected: DownloadCaptureGuard.Rejected) { throw rejected }
                catch(_: DownloadRanges.Paused) { return }
                catch(refused: RestrictedDownloadRedirect) { throw refused }
                catch(proxyError: DownloadProxyFailure) { throw proxyError }
                catch(refused: DownloadRanges.Refused) {
                    if (refused.status == 403 && !webDavTransfer && pieces == null) {
                        // A CDN may refuse parallel ranges while serving a
                        // single connection. Fall back once (parallel stays
                        // disabled for this item) instead of failing the
                        // whole download; the single-connection attempt then
                        // applies its own one-shape 403 fallback, and only a
                        // repeated 403 there becomes permanent.
                        val checkpoint = store.get(id)?.takeIf { it.state == "DOWNLOADING" } ?: return
                        val keep = checkpoint.total == total &&
                            RangeFallbackCheckpoint.canKeep(checkpoint.bytes,total,
                                checkpoint.json.optString("validator"),newValidator)
                        if (!keep && !SparseHttpCheckpoint.canKeep(checkpoint.json))
                            restart(id,target,progressiveSession)
                        store.mutate(id) {
                            it.put("parallelDisabled",true)
                            if (keep) it.put("rangeFallbackResource", DownloadStore.digest(
                                ResolvedDownloadResource.key(sourceUrl, knownResource).toByteArray(),
                            ))
                        }
                        store.get(id)?.let { progressiveSession?.reset(it.generation) }
                        throw IOException("O servidor recusou as faixas paralelas (HTTP 403); retomando com uma conexão")
                    }
                    val hint = if (webDavTransfer) "Revise o arquivo em Ferramentas → WebDAV." else "Confira o link e a sessão."
                    throw PermanentFailure("O servidor recusou o download (HTTP ${refused.status}). $hint", refused.status)
                }
                catch(error: IOException) {
                    if (isDownloadStorageFailure(error, DownloadFailureMessage.Phase.TRANSFER)) throw error
                    val checkpoint = store.get(id)?.takeIf { it.state == "DOWNLOADING" } ?: return
                    if (pieces != null && mirrorIndex < requireNotNull(sources).length() - 1 &&
                        (error is DownloadRanges.IncompleteBody || error is java.net.SocketException ||
                            error is java.net.SocketTimeoutException || error is DownloadRetryableHttpFailure)
                    ) {
                        interruptedBody = true
                        throw error
                    }
                    val keep = checkpoint.total == total &&
                        RangeFallbackCheckpoint.canKeep(checkpoint.bytes,total,
                            checkpoint.json.optString("validator"),newValidator)
                    if (error is DownloadRetryableHttpFailure && adaptiveConnectionsAfterOverload(
                            configuredConnections, checkpoint.json.optInt(DOWNLOAD_ADAPTIVE_CONNECTION_CAP),
                            adaptiveConnections, connectionOverride, error.status,
                        ) != null
                    ) {
                        // Let the normal Retry-After/backoff path lower the next attempt.
                        // Do not permanently disable segmentation for temporary overload.
                        if (!keep && !SparseHttpCheckpoint.canKeep(checkpoint.json))
                            restart(id,target,progressiveSession)
                        throw error
                    }
                    // Explicit transient transport/server failures can retry our
                    // same-range plan; an invalid range must take the normal fallback.
                    val retryLimit = preferredProfileRetries(prefs)
                    if (DownloadRanges.canRetrySparse(error, checkpoint.json, resume, retryLimit)) throw error
                    // On the next attempt transfer() trims any bytes beyond
                    // the committed checkpoint before opening the response.
                    if (!keep) restart(id,target,progressiveSession)
                    store.mutate(id) {
                        it.put("parallelDisabled",true)
                        if (keep) it.put("rangeFallbackResource", DownloadStore.digest(
                            ResolvedDownloadResource.key(sourceUrl, knownResource).toByteArray(),
                        ))
                    }
                    store.get(id)?.let { progressiveSession?.reset(it.generation) }
                    if (error is DownloadRetryableHttpFailure) throw error
                    throw IOException("Retomando com uma conexão",error)
                }
                if (complete) {
                    phase=DownloadFailureMessage.Phase.FINISHING
                    verifyAndSave(id,target)
                }
                return
            }
            if(useExistingParallelRanges || useProgressiveRanges) {
                receiveParallelRanges()
                return
            }
            val bufferSize=(prefs.getPreference("downloads.buffer_kb","256")?.toIntOrNull() ?: 256).coerceIn(64,512)*1024
            if (!receiveSingleBody(
                    id, item, target, checkNotNull(connection), resume, total, bufferSize, verifiedMobileSize,
                    directBodyGuard, hostPacer, bodyHistory, responseEnd, webDavTransfer, htmlAttachment,
                    rangeSafe, space, pieces != null, progressiveSession, externalTrace,
                    onProgressiveSession = { progressiveSession = it }, onInterrupted = { interruptedBody = true },
                )
            ) return
            phase=DownloadFailureMessage.Phase.FINISHING
            verifyAndSave(id,target)
        } catch(cancelled: CancellationException) {
            withContext(NonCancellable+Dispatchers.IO) {
                runCatching { store.mutate(id) { if(it.optString("state") in DownloadState.pending) it.put("state","QUEUED").put("speed",0) } }
            }
            throw cancelled
        } catch (deferred: MobileFileSizeDeferred) {
            // A network admission hold is revisited by the existing scheduler
            // backoff. On this transport, the durable record prevents repeat GETs.
            store.mutate(id) {
                if (it.optString("state") == "DOWNLOADING") recordMobileFileSizeHold(it, deferred.verifiedSize)
            }
        } catch (_: DownloadHostWaitStopped) {
            return
        } catch(error: Exception) {
            recordTransferFailure(id, advanced, error, phase, connection != null, mirrorPieces, interruptedBody, progressiveSession, externalTrace)
        } finally {
            liveItemPacers.remove(id)
            liveConnections.remove(id)
            DownloadLiveProgress.clear(id)
            rateAttempt?.let(downloadAttemptMeasurements::finish)
            try {
                httpResponse?.close()
            } finally {
                transferProxy?.close()
                activeTransfers.remove(id)
                if (store.get(id)?.state == "CANCELLED") runCatching { store.cleanupCancelledTransfer(id) }
            }
            progressiveSession?.let { session ->
                if (store.get(id)?.state in setOf("COMPLETE", "CANCELLED", "CORRUPT"))
                    ProgressiveTransferRegistry.remove(session)
            }
        }
    }
    /** Sequential writer shares the negotiated target, validator and finalization with the planner. */
    private suspend fun receiveSingleBody(
        id: String, item: DownloadItem, target: DownloadTransferFile, connection: HttpURLConnection,
        resume: Long, total: Long, bufferSize: Int, verifiedMobileSize: Long?,
        directBodyGuard: MobileFileSizeGuard?, hostPacer: DownloadChunkPacer, bodyHistory: DownloadBodyByteHistory,
        responseEnd: Long?, webDavTransfer: Boolean, htmlAttachment: Boolean, rangeSafe: Boolean,
        space: DownloadSpaceGuard?, verifiedMirrors: Boolean, initialProgressiveSession: ProgressiveDownloadSession?,
        externalTrace: DownloadExternalTransferTrace?,
        onProgressiveSession: (ProgressiveDownloadSession?) -> Unit, onInterrupted: () -> Unit,
    ): Boolean {
        var progressiveSession = initialProgressiveSession
        var count=resume; var committedAt=android.os.SystemClock.elapsedRealtime(); var previous=resume; var checkedAt=0L
        var persistedAt=committedAt
        directBodyGuard?.check(verifiedMobileSize, immediately = true)
        target.open().use { output ->
            output.seek(resume)
            connection.inputStream.use { input ->
                val buffer=ByteArray(bufferSize)
                while(true) {
                    currentCoroutineContext().ensureActive()
                    val controlNow=android.os.SystemClock.elapsedRealtime()
                    if(controlNow-checkedAt>=250) {
                        checkedAt=controlNow
                        if(!isDownloading(id)) {
                            output.sync()
                            externalTrace?.bodySynced()
                            publishProgressivePrefix(progressiveSession,count,total)
                            store.mutate(id) {
                                it.put("bytes",count)
                                externalTrace?.save(it)
                                progressiveSession?.let { session -> it.putProgressiveCheckpoint(session) }
                            }
                            return false
                        }
                    }
                    try {
                        directBodyGuard?.check(verifiedMobileSize)
                    } catch (deferred: MobileFileSizeDeferred) {
                        // Flush contiguous writes before releasing the connection. Do not
                        // spend a retry or unlock an unverified tail on the next network.
                        output.sync()
                        externalTrace?.bodySynced()
                        publishProgressivePrefix(progressiveSession,count,total)
                        store.mutate(id) {
                            if (it.optString("state") == "DOWNLOADING" && it.optLong("generation") == item.generation) {
                                it.put("bytes",count)
                                externalTrace?.save(it)
                                progressiveSession?.let { session -> it.putProgressiveCheckpoint(session) }
                            }
                        }
                        throw deferred
                    }
                    val readSize = hostPacer.readSize(buffer.size)
                    val read = try {
                        input.read(buffer, 0, readSize)
                    } catch (error: IOException) {
                        // Persist the received prefix on any read failure:
                        // progress checkpoints are coalesced now, so this
                        // flush is what keeps resume exact after an error.
                        output.sync()
                        store.mutate(id) {
                            if (it.optLong("generation") == item.generation && it.optString("state") == "DOWNLOADING")
                                it.put("bytes", count)
                        }
                        if (verifiedMirrors && error !is javax.net.ssl.SSLException) {
                            onInterrupted()
                        }
                        throw error
                    }
                    if(read<0) break
                    if (read > 0) externalTrace?.bodyRead()
                    bodyHistory.record(read)
                    hostPacer.consume(read)
                    if(responseEnd!=null && count+read>responseEnd) throw PermanentFailure("O servidor enviou dados fora da faixa solicitada")
                    if(count==0L) {
                        val prefix=String(buffer,0,minOf(read,256),Charsets.UTF_8).trimStart().lowercase()
                        if(!webDavTransfer && prefix.startsWith("#extm3u")) {
                            store.mutate(id){it.put("hls",true)}
                            throw IOException("Playlist detectada; preparando download HLS")
                        }
                        if(!webDavTransfer && (prefix.startsWith("<mpd") ||
                            (prefix.startsWith("<?xml") && prefix.contains("<mpd")))) {
                            store.mutate(id){it.put("adaptiveDash",true)}
                            throw IOException("Manifesto DASH detectado; preparando MP4")
                        }
                        if((!htmlAttachment && (prefix.startsWith("<!doctype html") || prefix.startsWith("<html"))) ||
                            (item.json.has("playerCapture") && (prefix.startsWith("{") || prefix.startsWith("[")))) {
                            throw PermanentFailure("O link retornou uma página ou mensagem de erro, não o arquivo solicitado")
                        }
                    }
                    // A binary CDN response may be an actual MP4/TS/MKV.
                    // Identify the file by its first bytes while the transfer is
                    // already running; this adds NO network request or waiting.
                    if(count==0L && read>=512 && item.json.has("playerCapture")) {
                        val current=store.get(id)
                        if(current!=null && current.name.endsWith(".bin",true)) {
                            val found=DownloadContainerDetector.sniff(buffer.copyOf(minOf(read,4096)))
                            if(found!=null) {
                                val corrected=DownloadContainerDetector.outputName(current.name,found.extension)
                                val refined = store.mutate(id) {
                                    it.put("sourceWasOpaque",true).put("name",corrected)
                                        .put("mime",found.mime).put("serverNameResolved",true)
                                }
                                if (progressiveSession == null && isProgressiveMediaCandidate(refined)) {
                                    progressiveSession = ProgressiveTransferRegistry.forDownload(context, refined)
                                    onProgressiveSession(progressiveSession)
                                    progressiveSession?.bind(refined.generation)
                                    progressiveSession?.configure(refined.generation, total, rangeSafe, resume)
                                }
                                runCatching { target.syncName() }
                            }
                        }
                    }
                    if(total>=0 && count+read>total) throw PermanentFailure("O servidor enviou mais dados que o tamanho informado")
                    space?.beforeWrite(read)
                    output.write(buffer,0,read); count+=read
                    if (read > 0) externalTrace?.bodyWritten()
                    val now=android.os.SystemClock.elapsedRealtime()
                    if(now-committedAt>=1000) {
                        publishProgressivePrefix(progressiveSession,count,total)
                        val speed=(count-previous)*1000/(now-committedAt).coerceAtLeast(1)
                        // Live progress stays in memory at 1 Hz; the durable
                        // checkpoint (sync + row write, which invalidates the
                        // queue snapshot) is coalesced. Pause/finish/failure
                        // paths below still persist immediately.
                        DownloadLiveProgress.publish(id,count,speed)
                        if(now-persistedAt>=DOWNLOAD_PROGRESS_PERSIST_MILLIS) {
                            output.sync(metadata=false)
                            externalTrace?.bodySynced()
                            store.mutate(id) {
                                it.put("bytes",count).put("speed",speed)
                                externalTrace?.save(it)
                                progressiveSession?.let { session -> it.putProgressiveCheckpoint(session) }
                            }
                            persistedAt=now
                        }
                        DownloadCaptureGuard.probe(context,store,id,target.readUri(),count)
                        previous=count; committedAt=now
                    }
                }
            }
            output.sync()
        }
        externalTrace?.bodySynced()
        publishProgressivePrefix(progressiveSession,count,total)
        store.mutate(id) {
            it.put("bytes",count).put("speed",0)
            externalTrace?.save(it)
            progressiveSession?.let { session -> it.putProgressiveCheckpoint(session) }
        }
        if(total>=0 && count!=total) {
            onInterrupted()
            throw IOException("Transferência interrompida antes do fim")
        }
        if(count==0L) throw PermanentFailure("O arquivo recebido está vazio")
        if(!isDownloading(id)) return false
        // A chunked response has no authoritative Content-Length; only EOF
        // establishes its actual byte count. Never present a guessed total
        // while the stream is still being received.
        if(total<0) {
            val finished=DownloadAdvancedHttp.chunkedCompleteLength(count,true)
                ?: throw PermanentFailure("Fluxo recebido sem conteúdo completo")
            val chunked=connection.getHeaderField("Transfer-Encoding")
                .orEmpty().contains("chunked",true)
            store.mutate(id) {
                it.put("total",finished)
                if(chunked)it.put("sizeSource","chunked-eof")
                progressiveSession?.let { session -> it.putProgressiveCheckpoint(session) }
            }
        }
        return true
    }

    private suspend fun recordTransferFailure(
        id: String, advanced: DownloadAdvancedPreferences, error: Exception,
        phase: DownloadFailureMessage.Phase, hadConnection: Boolean,
        mirrorPieces: MetalinkPieces?, interruptedBody: Boolean, progressiveSession: ProgressiveDownloadSession?,
        externalTrace: DownloadExternalTransferTrace?,
    ) {
        val item=store.get(id) ?: return
        if(item.state !in DownloadState.pending && item.state != "PAUSED") return
        val retryResponse = error as? DownloadRetryableHttpFailure
        val confirmedStatus = retryResponse?.status ?: (error as? PermanentFailure)?.httpStatus ?: -1
        val now = System.currentTimeMillis()
        val serverDeadline = DownloadRetryPolicy.retryAfterDelay(retryResponse?.retryAfter,now)
            ?.takeIf { it > 0L }?.let { now + it } ?: 0L
        val attempts=item.json.optInt("attempts")+1
        // Congestion, network preemption and temporary stalls must remain
        // resumable even after many attempts. Only definitive bad sources,
        // invalid destinations and rejected captured media are terminal.
        val storageFailure=isDownloadStorageFailure(error,phase)
        val retryable=(error is IOException && error !is PermanentFailure &&
            error !is DownloadSessionUnavailableException && error !is DownloadCaptureGuard.Rejected &&
            error !is RestrictedDownloadRedirect &&
            (error !is DownloadProxyFailure || !error.permanent)) || storageFailure
        val preferences = ReiVexPreferences(context)
        val itemConnections = item.json.optInt(DOWNLOAD_ITEM_CONNECTIONS)
        val adaptedCap = if (!item.json.optBoolean("parallelDisabled") &&
            !item.json.optBoolean("hls") && !item.json.optBoolean("adaptiveDash")
        ) adaptiveConnectionsAfterOverload(
            preferredProfileConnections(preferences, itemConnections),
            item.json.optInt(DOWNLOAD_ADAPTIVE_CONNECTION_CAP),
            DownloadHttpExecution.from(preferences.getPreference(DOWNLOAD_HTTP_EXECUTION, "")) == DownloadHttpExecution.TURBO ||
                advanced.enabled(AdvancedDownloadFlag.ADAPTIVE_HTTP_CONNECTIONS), itemConnections, confirmedStatus,
        ) else null
        val retryLimit = preferredProfileRetries(preferences)
        val exhausted = downloadRetryLimitReached(attempts,retryable,storageFailure,retryLimit) ||
            downloadDnsRetryExhausted(attempts, item.bytes, error is java.net.UnknownHostException)
        val meta = runCatching { store.secret(item).optJSONArray("metalinkSources") }.getOrNull()
        val beforeBody = phase == DownloadFailureMessage.Phase.CONNECTION
        if (meta != null && item.state == "DOWNLOADING" &&
            (beforeBody || (mirrorPieces != null && interruptedBody)) &&
            !storageFailure && !downloadRetryLimitReached(attempts, retryable = true, storageFailure, retryLimit)
        ) {
            val nextSource = MetalinkMirrorPolicy.nextSourceIndex(
                sourceCount = meta.length(),
                currentIndex = item.json.optInt("metalinkMirrorIndex"),
                fallbackAttempts = item.json.optInt("metalinkFallbackAttempts"),
                httpStatus = confirmedStatus.takeIf { it > 0 },
                connectionFailureBeforeHeaders = beforeBody && !hadConnection && retryable &&
                    error !is javax.net.ssl.SSLException,
                bodyStarted = item.bytes > 0L,
                hasPieceHashes = mirrorPieces != null,
                interruptedBody = interruptedBody,
            )
            if (nextSource != null) {
                val minimum = readDownloadRetryMinimum(preferences.getPreference(DOWNLOAD_RETRY_MINIMUM_SECONDS, "0"))
                val next = DownloadRetryPolicy.nextAttempt(attempts, id, retryResponse?.retryAfter, now, minimum)
                val preservePrefix = mirrorPieces != null && item.bytes > 0L
                val nextGeneration = if (preservePrefix) item.generation + 1 else item.generation
                val scheduled = store.mutate(id) {
                    if (it.optLong("generation") == item.generation &&
                        it.optString("signature") == item.json.optString("signature") &&
                        it.optString("state") == "DOWNLOADING" && it.optLong("bytes") == item.bytes
                    ) {
                        it.put("state", "WAITING").put("metalinkMirrorIndex", nextSource)
                            .put("metalinkFallbackAttempts", item.json.optInt("metalinkFallbackAttempts") + 1)
                            .put("restart", !preservePrefix).put(METALINK_RECHECK_PREFIX, preservePrefix)
                            .put("generation", nextGeneration).put("bytes", if (preservePrefix) item.bytes else 0L)
                            .put("total", -1)
                            .put("attempts", attempts).put("speed", 0).put("nextAttempt", next)
                            .put(DOWNLOAD_SERVER_RETRY_UNTIL, serverDeadline)
                            .put("lastHttpStatus", confirmedStatus)
                            .put("lastFailureKind", downloadFailureKind(error))
                            .put("lastFailurePhase", phase.name)
                            .put(DOWNLOAD_LAST_DNS_STAGE, downloadDnsStage(error))
                            .put("message", if (preservePrefix) "A parte salva será conferida antes de tentar o próximo espelho."
                                else "A próxima fonte confirmada será tentada desde o início.")
                        listOf("validator", "weakEtag", "lastModified", "serverHash", "serverHashType", "rangeFallbackResource", "effectiveHost",
                            DOWNLOAD_ADAPTIVE_CONNECTION_CAP, "progressiveRanges", SPARSE_HTTP_CHECKPOINT)
                            .forEach(it::remove)
                    }
                }
                if (scheduled.state == "WAITING" &&
                    scheduled.generation == nextGeneration &&
                    scheduled.json.optInt("metalinkMirrorIndex", -1) == nextSource
                ) {
                    progressiveSession?.reset(scheduled.generation)
                    return
                }
            }
        }
        val permanent=exhausted || error is DownloadCaptureGuard.Rejected || error is PermanentFailure ||
            error is DownloadSessionUnavailableException || error is RestrictedDownloadRedirect ||
            (error is DownloadProxyFailure && error.permanent) ||
            (error is SecurityException && !storageFailure) || error is IllegalArgumentException ||
            (!retryable && attempts>=12)
        val minimumRetryMs = if(retryable && !permanent)
            readDownloadRetryMinimum(preferences.getPreference(DOWNLOAD_RETRY_MINIMUM_SECONDS, "0")) else 0L
        val nextAttempt = DownloadRetryPolicy.nextAttempt(attempts,id,retryResponse?.retryAfter,now,minimumRetryMs)
        store.commitTransferFailure(id) {
            if (it.optLong("generation") != item.generation ||
                it.optString("signature") != item.json.optString("signature")) return@commitTransferFailure
            val state = it.optString("state")
            if (state == "PAUSED") {
                adaptedCap?.let { cap -> it.put(DOWNLOAD_ADAPTIVE_CONNECTION_CAP, cap) }
                if (serverDeadline > 0L || confirmedStatus == 429 || confirmedStatus == 503) {
                    it.put("lastHttpStatus",confirmedStatus).put("nextAttempt",nextAttempt)
                        .put(DOWNLOAD_SERVER_RETRY_UNTIL,serverDeadline)
                }
                return@commitTransferFailure
            }
            if (state !in setOf("DOWNLOADING","VERIFYING","SAVING")) return@commitTransferFailure
            adaptedCap?.let { cap -> it.put(DOWNLOAD_ADAPTIVE_CONNECTION_CAP, cap) }
            it.put("state",if(permanent) "ERROR" else "WAITING").put("attempts",attempts).put("speed",0)
                .put("nextAttempt",nextAttempt).put(DOWNLOAD_SERVER_RETRY_UNTIL,serverDeadline)
                .put("lastHttpStatus",confirmedStatus)
                .put("lastFailureKind",downloadFailureKind(error))
                .put("lastFailurePhase",phase.name)
                .put(DOWNLOAD_LAST_DNS_STAGE, downloadDnsStage(error))
            externalTrace?.save(it)
            it.put("message",if(storageFailure && exhausted) DownloadFailureMessage.storageExhausted() else when(error) {
                    is DownloadCaptureGuard.Rejected -> error.message
                    is PermanentFailure -> error.message
                    is DownloadSessionUnavailableException -> error.message
                    is RestrictedDownloadRedirect -> error.message
                    is DownloadProxyFailure -> if (error.permanent || !exhausted) error.message
                        else "Limite de tentativas pela rota de proxy atingido. Confira o proxy e toque em Retomar."
                    is SecurityException -> if(storageFailure) DownloadFailureMessage.pending(error,phase,attempts,item.bytes)
                        else "Permissão de destino indisponível. Escolha novamente a pasta."
                    else -> if (exhausted) "Limite de tentativas automáticas atingido. Toque em Retomar para tentar novamente."
                    else if(permanent) "Não foi possível concluir. Confira o link, a conexão e tente retomar."
                    else DownloadFailureMessage.pending(error,phase,attempts,item.bytes)
                })
        }
    }

    private suspend fun receiveHls(
        id: String,url: String,headers: Map<String,String>,target: DownloadTransferFile,
        pacer: DownloadChunkPacer,cookieProvider: DownloadCookieProvider,browserProfileBound: Boolean,
        outputFormat:StreamOutputFormat, mobileGuard: MobileFileSizeGuard?, transferProxy: DownloadTransferProxy?,
    ): Boolean = try {
        DownloadHls(context,store).receive(
            id,url,headers,target,pacer,cookieProvider,browserProfileBound,outputFormat,mobileGuard,transferProxy,
        )
    } catch(error: IllegalArgumentException) { throw PermanentFailure(error.message ?: "Playlist HLS incompatível") }
    catch(error: IllegalStateException) { throw PermanentFailure(error.message ?: "Playlist HLS incompatível") }
    private suspend fun receiveDash(
        id:String,url:String,target:DownloadTransferFile,headers:Map<String,String>,
        cookieProvider:DownloadCookieProvider,browserProfileBound:Boolean,outputFormat:StreamOutputFormat,
        pacer:DownloadChunkPacer, mobileGuard: MobileFileSizeGuard?, transferProxy: DownloadTransferProxy?,
    ):Boolean = try {
        DownloadAdaptiveTransfer(context,store).receiveDash(
            id,url,target,headers,cookieProvider,browserProfileBound,outputFormat,pacer,mobileGuard,transferProxy,
        )
    } catch(error:IllegalArgumentException) {
        throw PermanentFailure(error.message ?: "Transmissão DASH incompatível com o contêiner escolhido.")
    }

    private fun isDownloading(id: String)=store.get(id)?.state=="DOWNLOADING"

    private fun publishProgressivePrefix(
        session: ProgressiveDownloadSession?,
        endExclusive: Long,
        total: Long,
    ) {
        if (session == null) return
        val start = session.contiguousBytes()
        if (endExclusive <= start) return
        session.publishCommitted(
            ProgressiveByteRange(start,endExclusive),
            total.takeIf { it > 0L },
        )
    }

    private fun restart(
        id: String, target: DownloadTransferFile, progressiveSession: ProgressiveDownloadSession? = null,
        clearExplicitRestart: Boolean = false,
    ) {
        target.open().use { it.setLength(0); it.sync() }
        val item = store.mutate(id) {
            it.put("generation",it.optLong("generation")+1).put("bytes",0).put("total",-1)
            if (clearExplicitRestart) it.put("restart", false)
            it.remove("validator"); it.remove("weakEtag"); it.remove("lastModified"); it.remove(ADAPTIVE_OUTPUT_FORMAT); it.remove("rangeFallbackResource"); it.remove("serverHash"); it.remove("serverHashType")
            it.remove(METALINK_RECHECK_PREFIX)
            it.put("hlsIndex",0); it.remove("hlsFingerprint"); it.remove("progressiveRanges"); it.remove(SPARSE_HTTP_CHECKPOINT); it.put("episodeCommittedBytes",0)
            if(it.has("playerCapture"))it.put("captureApproved",false).put("captureProbeStage",0)
        }
        progressiveSession?.reset(item.generation)
    }
    private suspend fun verifyAndSave(id: String,target: DownloadTransferFile) {
        val ctx = currentCoroutineContext()
        queueWindowFinalization.begin(id, ctx::ensureActive)
        val file=target.legacyFile // Pre-Android 10 and previously started private downloads.
        val item=store.get(id) ?: return
        if(item.state !in DownloadState.pending) return
        DownloadCaptureGuard.probe(context,store,id,target.readUri(),item.bytes,complete=true)
        val signature = item.json.optString("signature")
        val verifying = store.mutate(id) {
            if (it.optString("state") in DownloadState.pending &&
                it.optLong("generation") == item.generation && it.optString("signature") == signature
            ) it.put("state", "VERIFYING")
        }
        if (verifying.state != "VERIFYING" || verifying.generation != item.generation ||
            verifying.json.optString("signature") != signature
        ) return
        // Hash only when the server supplied a digest or the user attached an
        // expected one. Read the partial once and compare every available hash.
        val expectedHashes=listOf(
            item.json.optString("serverHash") to item.json.optString("serverHashType","SHA-256"),
            item.json.optString("expectedHash") to item.json.optString("hashType","SHA-256"),
        ).filter { it.first.isNotBlank() }
        if(expectedHashes.isNotEmpty()) {
            val malformed=expectedHashes.any { normalizeExpectedDownloadDigest(it.first,it.second)==null }
            val algorithms=expectedHashes.mapNotNull { canonicalDownloadHashAlgorithm(it.second) }.toSet()
            val verificationContext=currentCoroutineContext()
            val computed=if(malformed) emptyMap() else target.inputStream().use { input ->
                calculateDownloadDigests(input,algorithms) {
                    verificationContext.ensureActive()
                    if(store.get(id)?.state !in DownloadState.pending)
                        throw CancellationException("Download saiu da etapa de verificação")
                }
            }
            val mismatch=malformed || expectedHashes.any { (expected,algorithm) ->
                val actual=canonicalDownloadHashAlgorithm(algorithm)?.let(computed::get)
                val normalized=normalizeExpectedDownloadDigest(expected,algorithm)
                actual==null || normalized==null || !MessageDigest.isEqual(
                    actual.toByteArray(Charsets.US_ASCII),normalized.toByteArray(Charsets.US_ASCII),
                )
            }
            if(mismatch) {
                store.mutate(id) { markDownloadHashMismatch(it, item.generation, signature) }
                return
            }
        }
        if(store.get(id)?.state !in DownloadState.pending) return
        // Inspect the actual downloaded bytes, not the provider's .bin suffix.
        // Prefer a lossless container conversion for compatible codecs. An
        // unsupported video remains in its real container, never a fake MP4.
        val beforePublication=store.get(id) ?: return
        val savedOriginal=beforePublication.json.optString("remuxSourceName")
        val managedVideo = DownloadPublicationPolicy.managedVideo(
            beforePublication.json.has("playerCapture"),
            beforePublication.json.optBoolean("hls"),
            beforePublication.json.optBoolean("adaptiveDash"),
        )
        val originalName=savedOriginal.ifBlank {
            if(managedVideo && beforePublication.mime.equals("video/mp2t",true) &&
                !beforePublication.name.endsWith(".ts",true))
                DownloadContainerDetector.outputName(beforePublication.name,"ts")
            else beforePublication.name
        }
        val header=runCatching {
            target.inputStream().use { input ->
                val buffer=ByteArray(4096)
                var count=0
                while(count<buffer.size) {
                    val read=input.read(buffer,count,buffer.size-count)
                    if(read<=0) break
                    count+=read
                }
                buffer.copyOf(count)
            }
        }.getOrDefault(byteArrayOf())
        val actualContainer=if (managedVideo) DownloadContainerDetector.sniff(header) else null
        val inferDirectName = !managedVideo && DownloadPublicationPolicy.canInferNewName(
            beforePublication.json.optBoolean("automaticName"), originalName,
        )
        val directContainer = if (!managedVideo)
            DirectDownloadContainerEvidence.specificType(header) else null
        val correctedOrdinaryName=if(inferDirectName && directContainer==null) DownloadFileKind.recoveredName(
            originalName,beforePublication.json.optString("responseFileName"),
            beforePublication.json.optString("responseMime"),header)
            else null
        val verifiedOriginalName=directContainer?.takeIf { inferDirectName }
            ?.let { DownloadContainerDetector.outputName(originalName,it.extension) }
            ?: correctedOrdinaryName ?: originalName
        val originalExtension=verifiedOriginalName.substringAfterLast('.', "").lowercase()
        // A .bin response may contain valid MP4/TS/MKV data, but an arbitrary
        // binary is not an episode. Do not publish it as a playable video.
        // Arbitrary binaries are legitimate downloads (APK, ZIP, installers,
        // archives, etc.). Reject an unknown .bin as video only if it came
        // from a captured video player, not from an ordinary browser link.
        if((originalExtension=="bin" || beforePublication.json.optBoolean("sourceWasOpaque")) &&
            actualContainer==null && beforePublication.json.has("playerCapture"))
            throw PermanentFailure("A captura do player não contém vídeo reconhecido.")
        // A recognizable ftyp header alone does not make an arbitrary .bin
        // playable. Confirm a genuine video track before publishing as MP4.
        if(managedVideo && (originalExtension=="bin" || beforePublication.json.optBoolean("sourceWasOpaque")) &&
            actualContainer?.extension=="mp4") {
            val playable=runCatching {
                val extractor=android.media.MediaExtractor()
                try {
                    extractor.setDataSource(context,target.readUri(),null)
                    (0 until extractor.trackCount).any { index ->
                        extractor.getTrackFormat(index)
                            .getString(android.media.MediaFormat.KEY_MIME)
                            .orEmpty().startsWith("video/")
                    }
                } finally {extractor.release()}
            }.getOrDefault(false)
            if(!playable)
                throw PermanentFailure("O arquivo .bin possui assinatura MP4, mas não contém vídeo reproduzível.")
        }
        val trustedManagedContainer = actualContainer.takeIf { managedVideo }
        val sourceExtension=trustedManagedContainer?.extension ?: originalExtension
        val signatureMime = if (!managedVideo && directContainer == null) {
            val proof = DownloadFileKind.signatureExtension(header)
            val packagedZip = proof == "zip" && DownloadFileKind.extension(verifiedOriginalName) in setOf(
                "apk", "apks", "apkm", "xapk", "aab", "epub", "docx", "xlsx", "pptx", "odt", "ods", "odp", "jar", "war",
            )
            proof?.takeUnless { packagedZip }?.let { ext ->
                when(ext) {
                    "rar" -> "application/vnd.rar"
                    "7z" -> "application/x-7z-compressed"
                    "gz" -> "application/gzip"
                    "xz" -> "application/x-xz"
                    "zst" -> "application/zstd"
                    "flac" -> "audio/flac"
                    "wav" -> "audio/wav"
                    "webp" -> "image/webp"
                    else -> android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                }
            }
        } else null
        val sourceMime=trustedManagedContainer?.mime ?: directContainer?.mime ?: signatureMime ?: correctedOrdinaryName?.let {
            val ext=DownloadFileKind.extension(it)
            android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: when(ext) {
                    "apk" -> "application/vnd.android.package-archive"
                    "zip" -> "application/zip"
                    "pdf" -> "application/pdf"
                    else -> null
                }
        } ?: beforePublication.mime
        val realSourceName=if(trustedManagedContainer!=null && originalExtension!=sourceExtension)
            DownloadContainerDetector.outputName(verifiedOriginalName,sourceExtension)
            else verifiedOriginalName
        val advanced = DownloadAdvancedPreferences(context)
        val adaptiveStream=beforePublication.json.optBoolean("hls") || beforePublication.json.optBoolean("adaptiveDash")
        val outputFormat=if (adaptiveStream)
            preferredStreamOutputFormat(beforePublication.json.optString(DOWNLOAD_STREAM_OUTPUT_FORMAT))
            else StreamOutputFormat.MP4
        val isTransport=sourceExtension in setOf("ts","m2ts")
        val needsRemux=DownloadPublicationPolicy.shouldRemux(
            managedVideo,sourceExtension,advanced.enabled(AdvancedDownloadFlag.CONVERT_TS),
            adaptiveStream,outputFormat.extension,
        )
        // These expectations apply to EVERY conversion path, including the
        // Media3 fallback. Keep audio present and reject truncated timelines.
        val sourceTracks=if (needsRemux || managedVideo && sourceExtension=="mp4")
            DownloadMp4Integrity.sourceTracks(context,target.readUri()) else null
        // The legacy encoder can only keep one audio/video selection.
        // Keep the source if we cannot prove this would preserve its tracks.
        val allowLegacyFallback=!adaptiveStream && outputFormat==StreamOutputFormat.MP4 &&
            sourceTracks?.canUseSingleTrackFallback==true
        val expectedDurationUs=beforePublication.json.optLong("hlsDurationUs").takeIf {it>0L}
            ?: sourceTracks?.durationUs?.takeIf {it>0L && sourceExtension!="ts"}
        val expectedAudio=sourceTracks?.hasAudio
        // Crash recovery must never leave a raw TS/MKV/AVI labeled MP4.
        var publicRemux:Uri?=null
        var privateRemux:File?=null
        var stagedTranscode:File?=null
        var committed=false
        try {
            beforePublication.json.optString("remuxCandidateUri").takeIf { it.isNotBlank() }?.let { stale ->
                target.discard(Uri.parse(stale))
                store.mutate(id){it.remove("remuxCandidateUri")}
            }
            if(needsRemux) {
                if(target.isPublic) {
                    // Fast first path: FFmpeg's native muxer parses the entire
                    // original and writes directly to the pending MediaStore/
                    // SAF candidate, without private full-episode staging.
                    val fastCandidate=target.sibling("native.${outputFormat.extension}",outputFormat.mime)
                    store.mutate(id){it.put("remuxCandidateUri",fastCandidate.toString())}
                    if(DownloadFfmpegRemux.tryRemux(context,target.readUri(),fastCandidate,outputFormat) &&
                        DownloadMp4Integrity.verifyFast(context,fastCandidate,expectedAudio,expectedDurationUs)) {
                        publicRemux=fastCandidate
                    } else {
                        target.discard(fastCandidate)
                        store.mutate(id){it.remove("remuxCandidateUri")}
                        if(allowLegacyFallback) {
                            // Preserve the fallback for the existing direct player capture.
                            val androidCandidate=target.sibling("remux.mp4")
                            store.mutate(id){it.put("remuxCandidateUri",androidCandidate.toString())}
                            if(DownloadTsRemux.tryRemux(context,target.readUri(),androidCandidate) &&
                                DownloadMp4Integrity.verify(context,androidCandidate,expectedAudio,expectedDurationUs)) {
                                publicRemux=androidCandidate
                            } else {
                                target.discard(androidCandidate)
                                store.mutate(id){it.remove("remuxCandidateUri")}
                            }
                        }
                    }
                } else {
                    // Existing legacy transfer: maintain the same storage
                    // reserve requirements and preserve the original .part.
                    val reserve=32L*1024*1024
                    val free=runCatching {StatFs(file.parentFile!!.absolutePath).availableBytes}.getOrDefault(0L)
                    if(file.isFile && file.length()>0L &&
                        file.length()<=(Long.MAX_VALUE-reserve)/2 &&
                        free>=file.length()*2+reserve) {
                        val fastFile=File(file.parentFile,file.name+".native.${outputFormat.extension}")
                        fastFile.delete()
                        try {
                            if(DownloadFfmpegRemux.tryRemux(context,Uri.fromFile(file),Uri.fromFile(fastFile),outputFormat) &&
                                DownloadMp4Integrity.verifyFast(context,Uri.fromFile(fastFile),expectedAudio,expectedDurationUs)) {
                                privateRemux=fastFile
                            }
                        } finally { if(privateRemux!=fastFile) fastFile.delete() }
                    }
                    if(privateRemux==null && allowLegacyFallback) {
                        val remux=DownloadTsRemux.tryRemux(context,file)
                        if(remux!=null) {
                            if(DownloadMp4Integrity.verify(context,Uri.fromFile(remux),expectedAudio,expectedDurationUs))
                                privateRemux=remux
                            else remux.delete()
                        }
                    }
                }
            }
            // A source with unsupported MP4 sample types may still be converted
            // by the Android device's codecs. Media3 transcodes H.264/AAC only
            // when lossless remux cannot work; it may not decode every legacy format.
            if(needsRemux && allowLegacyFallback && publicRemux==null && privateRemux==null) {
                stagedTranscode=DownloadMediaTranscoder.tryTranscode(context,target.readUri(),beforePublication.bytes)
                stagedTranscode?.let { converted ->
                    // Media3 reporting success is not enough: check every
                    // sample and ensure it did not silently lose the audio.
                    if(!DownloadMp4Integrity.verify(context,Uri.fromFile(converted),expectedAudio,expectedDurationUs))
                        return@let
                    if(target.isPublic) {
                        val candidate=target.sibling("transcoded.mp4")
                        store.mutate(id){it.put("remuxCandidateUri",candidate.toString())}
                        try {
                            // Kernel sendfile where supported; a bounded
                            // 512 KiB fallback for document providers.
                            DownloadNativeCopy.copyToUri(context,converted,candidate)
                            if(target.sizeOf(candidate)!=converted.length() ||
                                !DownloadMp4Integrity.verify(context,candidate,expectedAudio,expectedDurationUs))
                                throw IOException("O MP4 convertido não passou na verificação final de áudio e vídeo")
                            publicRemux=candidate
                        } catch(cancelled: CancellationException) {
                            throw cancelled
                        } catch(error: Exception) {
                            target.discard(candidate)
                            store.mutate(id){it.remove("remuxCandidateUri")}
                        }
                    } else privateRemux=converted
                }
            }
            val didRemux=publicRemux!=null || privateRemux!=null
            val retainedTransport=needsRemux && !didRemux && isTransport &&
                advanced.enabled(AdvancedDownloadFlag.KEEP_TS)
            if (needsRemux && !didRemux && (adaptiveStream || isTransport) && !retainedTransport)
                throw PermanentFailure("Não foi possível montar ${outputFormat.name} com todas as faixas. Tente outro formato de saída.")
            if(adaptiveStream) store.mutate(id) {
                if(retainedTransport) it.put("streamOutputFallback","Mantido como TS: não foi possível copiar todas as faixas para ${outputFormat.name}.")
                else it.remove("streamOutputFallback")
            }
            // HLS fMP4 and Media3 HLS/DASH exports are MP4 before they
            // reach this method. They still need the same final verification.
            if(sourceExtension=="mp4" &&
                (beforePublication.json.optBoolean("hls") || beforePublication.json.optBoolean("adaptiveDash")) &&
                !DownloadMp4Integrity.verify(context,target.readUri(),expectedAudio,expectedDurationUs,
                    normalizedStart=true))
                throw PermanentFailure("O MP4 baixado falhou na verificação de vídeo, áudio ou duração. Não foi publicado como concluído.")
            val outputName=if(didRemux) DownloadContainerDetector.outputName(realSourceName,outputFormat.extension)
                else realSourceName
            val outputMime=if(didRemux) outputFormat.mime else sourceMime
            if(didRemux || outputName!=beforePublication.name || outputMime!=beforePublication.mime ||
                savedOriginal.isNotBlank()) {
                store.mutate(id) {
                    it.put("name",outputName).put("mime",outputMime)
                    if(correctedOrdinaryName!=null || inferDirectName && directContainer!=null) it.put("serverNameResolved",true)
                    if(didRemux) it.put("remuxSourceName",originalName)
                    else it.remove("remuxSourceName")
                }
            }
            if(store.get(id)?.state !in DownloadState.pending) return
            store.mutate(id){if(it.optString("state") in DownloadState.pending)it.put("state","SAVING")}
            if(store.get(id)?.state!="SAVING") return
            val finalItem=store.get(id) ?: return
            if (!managedVideo && (finalItem.bytes <= 0L || finalItem.bytes != target.size()))
                throw DownloadStorageFailure(IOException("O tamanho salvo não confere com os bytes recebidos"))
            val destination=if(target.isPublic) {
                target.publish(publicRemux ?: (target.uri ?: error("Arquivo público ausente")),
                    finalItem.name,finalItem.mime)
            } else {
                export(id,privateRemux ?: file)
            }
            val finalBytes=if(target.isPublic)target.sizeOf(destination)
                else (privateRemux ?: file).length()
            if(target.isPublic) {
                // The old export path recorded canonical output aliases before
                // completion so reconciliation could merge a scanner duplicate.
                // Keep exactly that behavior for direct-to-public publication.
                val keys=DownloadFileKeys.fileKeys(context,destination.toString())
                store.mutate(id) {
                    it.put("output",destination.toString())
                        .put("outputKeys",org.json.JSONArray(keys.toList()))
                        .put("outputKeysAt",System.currentTimeMillis())
                }
            }
            // Commit the already-published URI before removing a remux source.
            store.complete(id,destination,finalBytes)
            committed=true
            DownloadAutomaticZip.schedule(context, store, advanced, id, finalItem.name)
            // Only opaque .bin sources benefit from this optional *local*
            // platform metadata check. It never sends another HTTP request or
            // blocks the initial name/size dialog.
            if(beforePublication.json.optBoolean("sourceWasOpaque")) {
                runCatching {
                    DownloadContainerMetadata.nativeEstimate(context,destination)
                        ?.let {hint ->
                            store.mutate(id) {
                                it.put("nativeMediaEstimate",hint.bytes)
                                    .put("nativeMediaEstimateSource",hint.source)
                            }
                        }
                }
            }
            if(target.isPublic) {
                if(publicRemux!=null) target.discardSource()
            } else file.delete()
            store.mutate(id){it.remove("remuxCandidateUri")}
        } finally {
            privateRemux?.delete()
            stagedTranscode?.let { staging ->
                if (committed && advanced.enabled(AdvancedDownloadFlag.CLEAN_LATER) &&
                    (beforePublication.json.optBoolean("hls") || beforePublication.json.optBoolean("adaptiveDash")))
                    DownloadAdvancedCleanup.defer(context, staging)
                else staging.delete()
            }
            if(!committed) {
                val staged=publicRemux ?: runCatching {
                    store.get(id)?.json?.optString("remuxCandidateUri")?.takeIf(String::isNotBlank)?.let(Uri::parse)
                }.getOrNull()
                if(staged!=null) {
                    target.discard(staged)
                    runCatching {store.mutate(id){it.remove("remuxCandidateUri")}}
                }
            }
        }
    }

    private suspend fun export(id: String,file: File): Uri {
        var item=store.get(id)!!
        val tree=item.json.optString("destination")
        var output=item.output.takeIf { it.isNotBlank() }?.let(Uri::parse)
        if(output==null) {
            output=when {
                tree.isNotBlank() -> DocumentFile.fromTreeUri(context,Uri.parse(tree))?.createFile(item.mime, ".${item.name}.$id.part")?.uri
                    ?: throw DownloadStorageFailure(IOException("Não foi possível criar o arquivo na pasta escolhida"))
                Build.VERSION.SDK_INT>=29 -> context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI,ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME,item.name); put(MediaStore.Downloads.MIME_TYPE,item.mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, advancedDownloadPublicDirectory(item.name, DownloadAdvancedPreferences(context)))
                    put(MediaStore.Downloads.IS_PENDING,1)
                }) ?: throw DownloadStorageFailure(IOException("Não foi possível criar o arquivo em Downloads"))
                else -> {
                    val directory=File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw DownloadStorageFailure(IOException("Armazenamento externo indisponível")),"ReiVex").apply { mkdirs() }
                    var name=File(directory,item.name); var suffix=1
                    while(name.exists()) { name=File(directory,"${item.name.substringBeforeLast('.',item.name)} (${suffix++}).${item.name.substringAfterLast('.',"bin")}") }
                    if(!name.createNewFile()) throw DownloadStorageFailure(IOException("Não foi possível criar o arquivo de destino"))
                    Uri.fromFile(name)
                }
            }
            store.mutate(id) { it.put("output",output.toString()) }
            item=store.get(id)!!
        }
        val target=output!!
        val stream=withDownloadStorageAccess {
            if(target.scheme=="file") FileOutputStream(File(target.path!!),false)
            else context.contentResolver.openOutputStream(target,"wt")
        }
        (stream ?: throw DownloadStorageFailure(IOException("Não foi possível abrir o arquivo de destino"))).use { out ->
            file.inputStream().use { input ->
                val buffer=ByteArray(256*1024)
                while(true) {
                    currentCoroutineContext().ensureActive()
                    // Completion owns this short publish step; pause/cancel before it remains honored.
                    val n=withDownloadStorageAccess { input.read(buffer) }; if(n<0) break
                    withDownloadStorageAccess { out.write(buffer,0,n) }
                }
            }
            withDownloadStorageAccess { out.flush() }
        }
        if(target.scheme=="file") withDownloadStorageAccess {
            RandomAccessFile(File(target.path!!),"rw").use { it.fd.sync() }
        }
        val keys=DownloadFileKeys.fileKeys(context,target.toString())
        store.mutate(id){it.put("outputKeys",org.json.JSONArray(keys.toList())).put("outputKeysAt",System.currentTimeMillis())}
        if(tree.isNotBlank()) {
            val parent=DocumentFile.fromTreeUri(context,Uri.parse(tree)) ?: throw DownloadStorageFailure(IOException("Pasta de destino indisponível"))
            var finalName=item.name; var suffix=1
            val stem=item.name.substringBeforeLast('.',item.name); val extension=item.name.substringAfterLast('.',"")
            while(parent.findFile(finalName)!=null) {
                finalName="$stem (${suffix++})"+(if(extension.isBlank()) "" else ".$extension")
                if(suffix>1000) throw PermanentFailure("Há muitos arquivos com esse nome; escolha outro nome")
            }
            val renamed=DocumentsContract.renameDocument(context.contentResolver,target,finalName)
                ?: throw DownloadStorageFailure(IOException("Não foi possível concluir o nome do arquivo"))
            store.mutate(id) { it.put("output",renamed.toString()) }
            return renamed
        }
        if(Build.VERSION.SDK_INT>=29 && target.scheme=="content") {
            // Publish only after the full video has been flushed. Android can
            // then index the final display name, MIME and media thumbnail.
            val published=context.contentResolver.update(target,ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME,item.name)
                put(MediaStore.Downloads.MIME_TYPE,item.mime)
                put(MediaStore.Downloads.IS_PENDING,0)
            },null,null)
            if(published<=0) throw PermanentFailure("Não foi possível publicar o arquivo concluído no Android")
            runCatching {
                val displayName=context.contentResolver.query(
                    target,arrayOf(MediaStore.Downloads.DISPLAY_NAME),null,null,null
                )?.use { cursor -> if(cursor.moveToFirst()) cursor.getString(0) else null }
                if(!displayName.isNullOrBlank()) {
                    val publicFile=File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "ReiVex/$displayName",
                    )
                    android.media.MediaScannerConnection.scanFile(
                        context,arrayOf(publicFile.absolutePath),arrayOf(item.mime),null
                    )
                }
            }.onFailure { android.util.Log.w("ReiVexDownload","Android media index refresh failed",it) }
        }
        return target
    }
    private fun serverHash(connection: HttpURLConnection): Pair<String,String>? {
        connection.getHeaderField("Digest")?.split(',')?.forEach { raw ->
            val type=raw.substringBefore('=').trim().lowercase(); val value=raw.substringAfter('=',"").trim().trim(':','"')
            val algo=when(type) { "sha-256" -> "SHA-256"; "sha" -> "SHA-1"; "md5" -> "MD5"; else -> null }
            if(algo!=null) runCatching { Base64.decode(value,Base64.DEFAULT) }.getOrNull()?.let { bytes ->
                val size=when(algo) { "SHA-256"->32;"SHA-1"->20;else->16 }
                if(bytes.size==size) return bytes.joinToString("") { "%02x".format(it) } to algo
            }
        }
        return connection.getHeaderField("Content-MD5")?.let { raw -> runCatching { Base64.decode(raw,Base64.DEFAULT) }.getOrNull()?.takeIf { it.size==16 }?.let { bytes -> bytes.joinToString("") { "%02x".format(it) } to "MD5" } }
    }
    private class PermanentFailure(message: String, val httpStatus: Int? = null): IOException(message)
    companion object {
        private val runner=Mutex()
        private val activeTransfers = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        internal fun isRunning():Boolean=runner.isLocked
        internal fun isTransferActive(id: String): Boolean = id in activeTransfers
    }
}
