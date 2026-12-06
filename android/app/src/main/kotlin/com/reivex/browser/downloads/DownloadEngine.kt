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
import com.reivex.browser.filehub.ftps.FtpsReadClient
import com.reivex.browser.filehub.sftp.SftpFailure
import com.reivex.browser.filehub.sftp.SftpReadException
import com.reivex.browser.filehub.sftp.receiveReviewedSftp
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
    suspend fun run(onProgress: (String)->Unit, budgetMs: Long = Long.MAX_VALUE): Boolean = withContext(Dispatchers.IO) {
        runner.lock()
        val guards = DownloadPowerGuards(context)
        val bodyHistory = DownloadBodyStats.local(context)
        val activeHttpTarget = DownloadActiveHttpTarget()
        val batteryAdmission = DownloadBatteryAdmission(context)
        try {
            val advancedRequirements = DownloadAdvancedPreferences(context)
            store.ready()
            store.all().filter { it.state in setOf("DOWNLOADING","VERIFYING","SAVING") }.forEach { item ->
                store.mutate(item.id) { it.put("state","QUEUED") }
            }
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
                while(isActive && android.os.SystemClock.elapsedRealtime()-started < budgetMs) {
                    val elapsed = android.os.SystemClock.elapsedRealtime()
                    DownloadHttpSpeedTelemetry.history.sampleActive()
                    if (elapsed - bodyCheckpoint >= DownloadBodyStats.CHECKPOINT_MILLIS) {
                        bodyCheckpoint = elapsed
                        DownloadBodyStats.checkpoint(bodyHistory)
                    }
                    active.entries.removeAll { it.value.isCompleted }
                    activeQueueIds.keys.retainAll(active.keys)
                    if (active.isEmpty()) {
                        domainRateBatch = domainRateBatch.atIdle(preferences.getPreference(DOWNLOAD_DOMAIN_RATE_RULES, ""))
                        val cap = parseDownloadHostConnectionLimit(preferences.getPreference(DOWNLOAD_MAX_CONNECTIONS_PER_HOST, "0"))
                        val domainCaps = DownloadDomainConnectionRules.parse(
                            preferences.getPreference(DOWNLOAD_DOMAIN_CONNECTION_RULES, ""),
                        ).orEmpty()
                        hostConnections = if (cap > 0 || domainCaps.isNotEmpty())
                            DownloadHostConnections(cap, domainCaps) else null
                    }
                    val jobs = refreshDownloadCapacityHolds(store, store.all(), System.currentTimeMillis()) {
                        readKnownTransferFreeSpace(context, it)
                    }
                    val groups = store.downloadQueues()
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
                    limiter.setLimit(effectiveDownloadLimit(
                        configuredLimit, backgroundCap, backgroundCapEnabled, DownloadForegroundTracker.isForeground,
                    ))
                    val unmeteredOnly=preferences.getPreference("downloads.wifi_only","false")=="true"
                    val chargingOnly=preferences.getPreference(DOWNLOAD_CHARGING_ONLY,"false")=="true"
                    val wifiOnly=preferences.getPreference(DOWNLOAD_WIFI_TRANSPORT_ONLY,"false")=="true"
                    val pauseOnLowBattery=preferences.getPreference(DOWNLOAD_PAUSE_LOW_BATTERY,"false")=="true"
                    val requireVpn=preferences.getPreference(DOWNLOAD_REQUIRE_VPN,"false")=="true"
                    val network = if (unmeteredOnly || wifiOnly || requireVpn) context.getSystemService(android.net.ConnectivityManager::class.java)
                        ?.let { it.getNetworkCapabilities(it.activeNetwork) } else null
                    val unmetered=network?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)==true
                    val wifi=network?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)==true
                    val vpnActive=network?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)==true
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
                        wifiOnly=wifiOnly, wifi=wifi,
                        pauseOnLowBattery=pauseOnLowBattery, batteryPercent=batteryPercent,
                        requireVpn=requireVpn, vpnActive=vpnActive,
                    )
                    if(blocked!=null) {
                        val hadActive=active.isNotEmpty()
                        active.values.forEach {it.cancel()};active.values.joinAll();active.clear()
                        guards.update(false)
                        val current=if(hadActive)store.all() else jobs
                        DownloadSnapshots.items.value=current
                        val now = System.currentTimeMillis()
                        val groupById = groups.associateBy { it.id }
                        val eligibleUnderTarget = current.filteredForHttpTarget(downloadTrafficBudgetStatus(context, now))
                        if(eligibleUnderTarget.none { groupById[it.queueGroupId].allowsQueueStart(now) &&
                            downloadQueueEligible(it.json, now) })break
                        // Release the worker rather than polling while any opt-in transfer
                        // requirement is unmet. Durable scheduling retries when conditions change.
                        onProgress(blocked.message)
                        waitingForRequirement=true
                        break
                    }
                    val limit=(preferences.getPreference("downloads.parallel","2").toIntOrNull() ?: 2)
                        .coerceIn(1, MAX_QUEUE_SIMULTANEOUS)
                    val queueTime = System.currentTimeMillis()
                    val trafficBudget = downloadTrafficBudgetStatus(context, queueTime)
                    activeHttpTarget.update(
                        runCatching { advancedRequirements.store.getBoolean(DOWNLOAD_HTTP_TARGET_HOLD_ACTIVE, false) }
                            .getOrDefault(false),
                        trafficBudget, android.os.SystemClock.elapsedRealtime(),
                    )
                    val batteryMinimum = parseDownloadBatteryStartMinimum(
                        preferences.getPreference(DOWNLOAD_MIN_BATTERY_TO_START, "0"),
                    )
                    val trafficAdmissible = jobs.filteredForHttpTarget(trafficBudget)
                    val groupById = groups.associateBy { it.id }
                    val hasBatteryCandidate = batteryMinimum > 0 && trafficAdmissible.any {
                        it.id !in active && it.isSubjectToBatteryStartMinimum() &&
                            groupById[it.queueGroupId].allowsQueueStart(queueTime) && downloadQueueEligible(it.json, queueTime)
                    }
                    batteryAdmission.observeIfEligible(hasBatteryCandidate)
                    val heldForBattery = batteryAdmission.holdsHttp(batteryMinimum)
                    val admissible = trafficAdmissible.filteredForBatteryStart(heldForBattery)
                    val plannedAdmissions = chooseDownloadQueueAdmissions(admissible, groups, activeQueueIds, limit, queueTime)
                    val thermalAdmission = thermalDownloadAdmission(
                        enabled = advancedRequirements.enabled(AdvancedDownloadFlag.DEFER_THERMAL),
                        sdk = Build.VERSION.SDK_INT, hasCandidate = plannedAdmissions.isNotEmpty(), hasActive = active.isNotEmpty(),
                    ) { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) readDownloadThermalStatus(context) else null }
                    if (thermalAdmission == ThermalDownloadAdmission.DEFER_IDLE) {
                        guards.update(false)
                        DownloadSnapshots.items.value=jobs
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
                            transfer(planned, itemDomainBatch, itemHostConnections, itemQueueLimiter, bodyHistory,
                                activeHttpTarget, batteryAdmission, batteryMinimum, hasBatteryCandidate)
                        }
                    }
                    // Don't keep a user-initiated foreground notification alive
                    // indefinitely with "0 downloads" while all retryable jobs
                    // are sleeping. WorkManager/JobScheduler will resume the queue.
                    if (active.isEmpty()) {
                        if (admissible.none { groupById[it.queueGroupId].allowsQueueStart(queueTime) &&
                                downloadQueueEligible(it.json, queueTime) }) {
                            if (heldForBattery && hasBatteryCandidate) {
                                guards.update(false)
                                DownloadSnapshots.items.value = jobs
                                onProgress("Aguardando bateria suficiente para iniciar downloads HTTP")
                                waitingForRequirement = true
                                break
                            }
                            if (trafficBudget.deferUntil != null && jobs.any {
                                    it.isSubjectToHttpTarget() && groupById[it.queueGroupId].allowsQueueStart(queueTime) &&
                                        downloadQueueEligible(it.json, queueTime)
                                }) onProgress("Meta de downloads HTTP atingida")
                            // The UTC wake is scheduled separately. Do not return WorkManager.retry
                            // simply because otherwise eligible jobs are waiting on their target.
                            break
                        }
                    }
                    guards.update(active.isNotEmpty())
                    DownloadSnapshots.items.value=jobs
                    onProgress("${active.size} download(s) • ${android.text.format.Formatter.formatFileSize(context,jobs.filter { it.state in DownloadState.pending }.sumOf { it.bytes })} recebidos")
                    delay(1000)
                }
                active.values.forEach { it.cancel() }
                active.values.joinAll()
            }
            val groupById = store.downloadQueues().associateBy { it.id }
            val now = System.currentTimeMillis()
            waitingForRequirement || store.all().filteredForHttpTarget(downloadTrafficBudgetStatus(context, now)).any {
                groupById[it.queueGroupId].allowsQueueStart(now) && downloadQueueEligible(it.json, now)
            }
        } finally {
            try {
                DownloadBodyStats.checkpoint(bodyHistory)
                DownloadSnapshots.refresh(context)
                runCatching {DownloadScheduling.publish(context)}
                runCatching {DownloadScheduling.scheduleWakes(context)}
            } finally {batteryAdmission.close();guards.close();runner.unlock()}
        }
    }
    private suspend fun transfer(
        planned: DownloadQueueAdmission, domainRateBatch: DownloadDomainRateBatch,
        hostConnections: DownloadHostConnections?, queueLimiter: DownloadGlobalLimiter,
        bodyHistory: DownloadBodyByteHistory, activeHttpTarget: DownloadActiveHttpTarget,
        batteryAdmission: DownloadBatteryAdmission, batteryMinimum: Int, hasBatteryCandidate: Boolean,
    ) {
        val id = planned.id
        val advanced = DownloadAdvancedPreferences(context)
        var connection: HttpURLConnection?=null
        var httpResponse: DownloadHttpResponse? = null
        var speedAttempt: DownloadHttpTransferHistory.Attempt? = null
        fun recordHttpBody(bytes: Int) {
            bodyHistory.record(bytes)
            speedAttempt?.record(bytes)
        }
        var capacityBinding: DownloadStorageCapacityHold.Binding? = null
        var capacityTotal = -1L
        var progressiveSession: ProgressiveDownloadSession? = null
        var phase=DownloadFailureMessage.Phase.DESTINATION
        var verifiedMetalinkAttempt = false
        val target = DownloadTransferFile(context, store, id)
        activeTransfers.add(id)
        try {
            val claimNow = System.currentTimeMillis()
            val claimBudget = downloadTrafficBudgetStatus(context, claimNow)
            var item=store.claimPending(id, claimNow, planned, liveClock = System::currentTimeMillis,
                canAdmit = { row ->
                    val candidate = DownloadItem(row)
                    (claimBudget.deferUntil == null || !candidate.isSubjectToHttpTarget()) &&
                        (!candidate.isSubjectToBatteryStartMinimum() ||
                            batteryAdmission.canAdmitHttp(batteryMinimum, hasBatteryCandidate))
                },
            ) ?: return
            val prefs=ReiVexPreferences(context)
            val elapsed = { android.os.SystemClock.elapsedRealtime() }
            val pacerFactory=DownloadDomainRatePacerFactory(
                limiter,item.json.optInt(DOWNLOAD_ITEM_RATE),domainRateBatch.rules,domainRateBatch.limiters,elapsed,queueLimiter,
            )
            val pacer=pacerFactory.forHost(null)
            if (item.json.has(DOWNLOAD_SFTP_SOURCE)) {
                if (!ReviewedRemoteSource.SFTP.matches(item.json)) {
                    store.mutateTransferIfPresent(id) { row ->
                        if (row.optLong("generation") == item.generation && row.optString("state") == "DOWNLOADING")
                            row.put("state", "ERROR").put("speed", 0)
                                .put("message", "O tipo da transferência não pôde ser confirmado.")
                    }
                    return
                }
                receivePinnedSftp(item, pacer)
                return
            }
            if (item.json.optBoolean(DOWNLOAD_FTPS_SOURCE)) {
                receiveReviewedFtps(item, target, pacer)
                return
            }
            val secret=store.secret(item); val headers=secret.optJSONObject("headers") ?: JSONObject()
            val anonymousCopy = item.json.isExplicitDownloadCopy()
            if (anonymousCopy) {
                try {
                    requireDownloadCopyDirectSource(secret.getString("url"), headers.length() > 0,
                        downloadSessionBinding(secret).browserProfileBound,
                        item.json.optBoolean("hls") || item.json.optBoolean("adaptiveDash") ||
                            item.json.has("playerCapture") || secret.has("metalinkSources") || secret.has(DOWNLOAD_WEBDAV_SCOPE))
                } catch (_: IllegalArgumentException) { throw PermanentFailure(DOWNLOAD_COPY_DIRECT_ONLY) }
            }
            val ownsVerifiedPrivate = item.json.hasVerifiedMetalinkOutput()
            val verifiedPlan = if (ownsVerifiedPrivate || advanced.enabled(AdvancedDownloadFlag.VERIFIED_METALINK))
                MetalinkVerifiedDownloadRuntime.plan(item, secret) else null
            if (ownsVerifiedPrivate && (verifiedPlan == null ||
                    item.json.verifiedMetalinkOwnerGeneration() != item.generation)) {
                verifiedMetalinkAttempt = true
                throw PermanentFailure("Esta transferência não corresponde mais ao manifesto Metalink. O arquivo foi preservado.")
            }
            val verifiedItem = if (verifiedPlan != null) {
                verifiedMetalinkAttempt = true
                if (ownsVerifiedPrivate) item else MetalinkVerifiedDownloadRuntime.reserve(store, item)
            } else null
            if (verifiedPlan != null && verifiedItem == null) {
                if (!isDownloading(id)) return
                // A prior ordinary/legacy partial is never taken over by the verified path.
                verifiedMetalinkAttempt = false
            }
            if (verifiedPlan != null && verifiedItem != null) {
                verifiedMetalinkAttempt = true
                phase = DownloadFailureMessage.Phase.TRANSFER
                when (MetalinkVerifiedDownloadRuntime.run(context, store, verifiedItem, target, verifiedPlan,
                    pacerFactory, hostConnections, bodyHistory)) {
                    MetalinkVerifiedTransfer.Result.STOPPED -> Unit
                    MetalinkVerifiedTransfer.Result.UNTRUSTED_PARTIAL ->
                        throw PermanentFailure("O arquivo Metalink incompleto não pôde ser verificado. A parte existente foi preservada.")
                    MetalinkVerifiedTransfer.Result.NO_COMPATIBLE_SOURCE ->
                        throw PermanentFailure("Nenhum espelho HTTPS autorizado entregou uma parte verificável.")
                    MetalinkVerifiedTransfer.Result.COMPLETE -> {
                        phase = DownloadFailureMessage.Phase.FINISHING
                        verifyAndSave(id, target)
                    }
                }
                return
            }
            val sources = secret.optJSONArray("metalinkSources")
            val metalinkTransfer = sources != null
            val webDavTransfer = secret.has(DOWNLOAD_WEBDAV_SCOPE)
            // WebDAV does not use the system CookieHandler or the browser's cookie jars.
            val useOkHttp = webDavTransfer || anonymousCopy || advanced.enabled(AdvancedDownloadFlag.OKHTTP)
            val ordinaryOnly = metalinkTransfer || webDavTransfer
            val mirrorIndex = item.json.optInt("metalinkMirrorIndex")
            val sourceUrl = if (sources != null) sources.getString(mirrorIndex) else secret.getString("url")
            val binding=downloadSessionBinding(secret)
            val workspaceId=binding.workspaceId
            val browserProfileBound=binding.browserProfileBound
            val cookieProvider = downloadCopyCookieProvider(ordinaryOnly || anonymousCopy) {
                DownloadSessionHeaders.cookieProviderSuspending(context, workspaceId, browserProfileBound)
            }
            val sourcePath=android.net.Uri.parse(sourceUrl).path.orEmpty()
            target.prepare(adaptiveSource = !webDavTransfer && (sourcePath.endsWith(".m3u8", true) || sourcePath.endsWith(".mpd", true)))
            progressiveSession = item.takeIf(::isProgressiveMediaCandidate)
                ?.let { ProgressiveTransferRegistry.forDownload(context, it) }
            progressiveSession?.bind(item.generation)
            val file=store.partial(id) // Only used for previously started legacy transfers.
            if(item.json.optBoolean("restart")) {
                progressiveSession?.reset(item.generation)
                target.open().use { it.setLength(0); it.sync() }
                item=store.mutate(id) {
                    it.put("generation",it.optLong("generation")+1).put("bytes",0).put("total",-1).put("restart",false).remove("validator")
                    it.remove(ADAPTIVE_OUTPUT_FORMAT)
                    it.remove("serverHash"); it.put("hlsIndex",0); it.remove("hlsFingerprint"); it.remove("progressiveRanges"); it.remove(SPARSE_HTTP_CHECKPOINT); it.put("episodeCommittedBytes",0)
                    if(it.has("playerCapture"))it.put("captureApproved",false).put("captureProbeStage",0)
                }
                progressiveSession?.reset(item.generation)
            }
            // A crash can leave uncommitted bytes. Only persisted, fsynced bytes are reusable.
            val offset=minOf(item.bytes,target.size())
            // Keep candidate sparse bytes physically present until negotiation and
            // digest validation. Neither the player nor progress sees them yet.
            val savedSparse = item.json.optJSONObject(SPARSE_HTTP_CHECKPOINT)?.takeIf {
                progressiveSession != null && !item.json.optBoolean("parallelDisabled") &&
                    !item.json.optBoolean("hls") && !item.json.optBoolean("adaptiveDash") &&
                    offset == item.bytes && SparseHttpCheckpoint.canKeep(item.json)
            }
            progressiveSession?.invalidateAbove(offset, preparingRetry = true)
            if (savedSparse == null) {
                target.open().use { it.setLength(offset); it.sync() }
                if (item.json.has(SPARSE_HTTP_CHECKPOINT)) store.mutate(id) { it.remove(SPARSE_HTTP_CHECKPOINT) }
            }
            val requestHeaders=DownloadSessionHeaders.resolve(
                context,sourceUrl,headers.keys().asSequence().associateWith {headers.getString(it)},
                cookieProvider,browserProfileBound,
            )
            store.mutate(id) {
                it.put("requestHeaderNames",requestHeaders.keys.sorted().joinToString(",").take(512))
            }
            phase=DownloadFailureMessage.Phase.CONNECTION
            var resume=offset
            val connectionOverride = item.json.optInt(DOWNLOAD_ITEM_CONNECTIONS)
            val configuredConnections = downloadConnectionCount(prefs.getPreference("downloads.connections", "4"), connectionOverride)
            val adaptiveConnections = advanced.enabled(AdvancedDownloadFlag.ADAPTIVE_HTTP_CONNECTIONS)
            val connections = effectiveAdaptiveConnections(configuredConnections,
                item.json.optInt(DOWNLOAD_ADAPTIVE_CONNECTION_CAP), adaptiveConnections, connectionOverride)
            var validator=item.json.optString("validator").takeIf { it.isNotBlank() }
            val streamOutput=preferredStreamOutputFormat(item.json.optString(DOWNLOAD_STREAM_OUTPUT_FORMAT))
            val hls=!ordinaryOnly && (item.json.optBoolean("hls") || sourcePath.endsWith(".m3u8",true))
            val dash=!ordinaryOnly && (item.json.optBoolean("adaptiveDash") || sourcePath.endsWith(".mpd",true))
            if(resume>0 && validator==null && !hls && !dash) {
                restart(id,target,progressiveSession); resume=0
                item=store.get(id) ?: return
            }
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
                        cookieProvider,browserProfileBound,streamOutput)) {
                    phase=DownloadFailureMessage.Phase.FINISHING
                    verifyAndSave(id,target)
                }
                return
            }
            if(dash) {
                progressiveSession?.setAssessment(ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.ADAPTIVE_MANIFEST))
                phase=DownloadFailureMessage.Phase.TRANSFER
                if(receiveDash(id,sourceUrl,target,requestHeaders,cookieProvider,browserProfileBound,streamOutput,pacer)) {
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
            val requestedHttpTimeouts = DownloadHttpTimeoutOverrides.readFrom(item.json)
            val httpTimeouts = if (requestedHttpTimeouts != DownloadHttpTimeoutOverrides.Default &&
                item.json.supportsOrdinaryHttpTimeouts(secret)
            ) requestedHttpTimeouts else DownloadHttpTimeoutOverrides.Default
            httpResponse=DownloadHttp.connectTransfer(sourceUrl,requestHeaders,resume,validator,
                preferInitialRange=preferNewDownloadRange(resume,connections,item.json.optBoolean("parallelDisabled")),
                closeAfterResponse=true,
                retryHtmlWithSelfReferer=(!ordinaryOnly && !anonymousCopy && resume==0L),
                allowMediaHttpDowngrade=!ordinaryOnly && !anonymousCopy,
                followRedirects=!webDavTransfer,
                redirectCookieProvider=cookieProvider, useOkHttp = useOkHttp,
                browserProfileBound=browserProfileBound,
                onRedirectHost = responseHosts?.let { hosts -> { redirectHost -> hosts.add(redirectHost) } },
                hostConnections = hostConnections, timeouts = httpTimeouts, stillActive = { isDownloading(id) })
            connection=httpResponse.connection
            val code=connection.responseCode
            val actualHost=connection.url.host.orEmpty().take(255)
            responseHosts?.add(actualHost)
            val hostPacer=if (responseHosts == null) pacer else pacerFactory.forHosts(responseHosts)
            store.mutate(id) {
                it.put("lastHttpStatus",code)
                it.put("effectiveHost",actualHost)
            }
            if (anonymousCopy && code in setOf(401, 403))
                throw PermanentFailure(DOWNLOAD_COPY_DIRECT_ONLY, code)
            if(webDavTransfer && code in setOf(401, 403, 404, 410))
                throw PermanentFailure("O servidor recusou o arquivo WebDAV (HTTP $code). Revise o arquivo novamente em Ferramentas → WebDAV.", code)
            if(code==401) throw PermanentFailure("O servidor solicitou autenticação (HTTP 401). Abra novamente o vídeo no navegador e capture o link.",code)
            if(code==403) throw PermanentFailure("O servidor recusou o download (HTTP 403). Capture novamente o vídeo no navegador; a sessão ou as regras do servidor podem impedir esta transferência.",code)
            if(code==404 || code==410) throw PermanentFailure("Arquivo não encontrado ou link expirado",code)
            if(code==416) { restart(id,target,progressiveSession); throw IOException("Faixa anterior indisponível; reiniciando") }
            if(code==408 || code==425 || code==429 || code>=500)
                throw DownloadRetryableHttpFailure(code,connection.getHeaderField("Retry-After"))
            if(code !in setOf(200,206)) throw PermanentFailure("O servidor recusou o download (HTTP $code)",code)
            if(connection.getHeaderField("Content-Encoding")?.let { it!="identity" }==true) throw PermanentFailure("O servidor enviou uma representação comprimida incompatível com a retomada")
            val range=DownloadHttp.range(connection.getHeaderField("Content-Range"))
            val fallbackResource=item.json.optString("rangeFallbackResource")
            if (resume > 0L && code == 206 && fallbackResource.isNotBlank() &&
                !RangeFallbackCheckpoint.matches(item.total, validator, fallbackResource, range?.total,
                    connection.getHeaderField("ETag"), DownloadStore.digest(ResolvedDownloadResource.key(sourceUrl, connection.url.toString()).toByteArray()))) {
                restart(id,target,progressiveSession)
                throw IOException("O servidor não confirmou a versão da parte salva; reiniciando com segurança")
            }
            if(code==206 && (range==null || range.start!=resume)) throw PermanentFailure("O servidor retornou uma faixa de bytes inválida")
            if(resume>0 && code==200) {
                restart(id,target,progressiveSession); resume=0
                item=store.get(id) ?: return
            }
            val newValidator=connection.getHeaderField("ETag")?.takeUnless { it.startsWith("W/") }
                ?: connection.getHeaderField("Last-Modified")
            val length=connection.getHeaderFieldLong("Content-Length",-1)
            if(range!=null && length>=0 && length!=range.end-range.start+1) throw PermanentFailure("O tamanho e a faixa retornados pelo servidor não conferem")
            val responseEnd=range?.end?.plus(1)
            val total=range?.total ?: length
            if(resume>0 && code==206 && !confirmedDownloadResume(
                    resume,code,validator,newValidator,item.total,total,
                )) {
                restart(id,target,progressiveSession)
                throw IOException("O servidor não confirmou a versão e o tamanho do arquivo salvo; reiniciando com segurança")
            }
            val contentType=connection.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if(item.json.has("playerCapture") && contentType.startsWith("image/"))throw DownloadCaptureGuard.Rejected("A captura retornou uma imagem, não o episódio")
            val disposition=connection.getHeaderField("Content-Disposition")
            val htmlAttachment = DownloadPublicationPolicy.namedHtmlAttachment(disposition)
            if(contentType in setOf("text/html","application/xhtml+xml") && !htmlAttachment)
                throw PermanentFailure("Este link abre uma página. Informe o link direto do arquivo.")
            if (anonymousCopy && (contentType.contains("mpegurl", true) || contentType.contains("dash+xml", true))) {
                throw PermanentFailure(DOWNLOAD_COPY_DIRECT_ONLY)
            }
            if(!ordinaryOnly && contentType.contains("mpegurl",true)) {
                phase=DownloadFailureMessage.Phase.TRANSFER
                httpResponse.close(); httpResponse=null; connection=null
                restart(id,target,progressiveSession); store.mutate(id){it.put("hls",true)}
                progressiveSession?.setAssessment(ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.ADAPTIVE_MANIFEST))
                if(receiveHls(id,sourceUrl,requestHeaders,target,pacer,
                        cookieProvider,browserProfileBound,streamOutput)) verifyAndSave(id,target)
                return
            }
            if(!ordinaryOnly && contentType.contains("dash+xml",true)) {
                phase=DownloadFailureMessage.Phase.TRANSFER
                httpResponse.close(); httpResponse=null; connection=null
                restart(id,target,progressiveSession)
                progressiveSession?.setAssessment(ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.ADAPTIVE_MANIFEST))
                store.mutate(id){it.put("adaptiveDash",true)}
                if(receiveDash(id,sourceUrl,target,requestHeaders,cookieProvider,browserProfileBound,streamOutput,pacer))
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
            if (!ordinaryOnly && volumePath != null) {
                capacityBinding = store.get(id)?.json?.let(::knownCapacityBinding)
                capacityTotal = total
            }
            val space = volumePath?.let { path ->
                DownloadSpaceGuard(elapsed, { runCatching { StatFs(path).availableBytes }.getOrNull() }).also {
                    it.preflight(if (total > 0) (total - resume).coerceAtLeast(0L) else 0L)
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
            store.mutate(id) {
                // Keep independently verified HTTP file identity so a bogus
                // page-derived '.mp4' can be corrected after inspecting bytes.
                // Do not treat an attachment as a video because of its page title.
                if(DownloadFileKind.isOrdinaryFileName(responseFileName))
                    it.put("responseFileName",responseFileName)
                else it.remove("responseFileName")
                if(DownloadFileKind.isOrdinaryMime(contentType)) {
                    it.put("responseMime",contentType)
                    it.put("mime",contentType)
                } else it.remove("responseMime")
                if(it.optBoolean("automaticName") && !it.has("playerCapture")) {
                    val candidate=responseFileName
                    val declared=DownloadResourceIdentity.authoritativeName(disposition)!=null
                    if(!candidate.isNullOrBlank() && candidate.length<=200 &&
                        candidate.none { char -> char=='/' || char=='\\' || char.code<32 } &&
                        (declared || !DownloadIdentity.isGenericMediaName(candidate))) {
                        val previous=it.optString("name")
                        val episodeContext=Regex("""(?i)(?:epis[oó]dio|episode|ep)[\s._-]*\d+""")
                            .containsMatchIn(previous)
                        val matchingStem=previous.substringBeforeLast('.',previous)
                            .equals(candidate.substringBeforeLast('.',candidate),true)
                        if((!episodeContext || !DownloadPublicationPolicy.managedVideo(
                                it.has("playerCapture"),it.optBoolean("hls"),it.optBoolean("adaptiveDash"))) &&
                            (DownloadIdentity.isGenericMediaName(previous) || matchingStem || declared)) {
                            it.put("name",candidate).put("serverNameResolved",true)
                            // The virtual URI is the stable player source. Server name
                            // refinement updates the label and public row only.
                        }
                    }
                }
                it.put("total",total).put("validator",newValidator ?: "")
                if(contentType.startsWith("video/")) it.put("mime",contentType)
                if(resume==0L) { it.remove("rangeFallbackResource"); it.remove("serverHash"); it.remove("serverHashType"); it.put("hlsIndex",0); it.remove("hlsFingerprint") }
                if(responseResourceFingerprint!=null) it.put("rangeFallbackResource",responseResourceFingerprint)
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
            val useExistingParallelRanges = connections>1 && rangeSafe &&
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
                progressiveSession?.invalidateAbove(resume)
                target.open().use { it.setLength(resume); it.sync() }
                store.mutate(id) { it.remove(SPARSE_HTTP_CHECKPOINT) }
            }
            speedAttempt = DownloadHttpSpeedTelemetry.start(id, item.generation)
            if(useExistingParallelRanges || useProgressiveRanges) {
                val plannedWorkers = plannedAdaptiveRangeWorkers(
                    connections, hostConnections?.effectiveLimitFor(actualHost) ?: 0,
                    adaptiveConnections, connectionOverride,
                    useExistingParallelRanges && !ordinaryOnly && progressiveSession == null && !hostPacer.rateLimited,
                )
                // Each fragment must still refer to the negotiated resource, and only a strong
                // tag plus the same total can make a committed prefix reusable.
                val knownResource = resolvedUrl
                httpResponse.close(); httpResponse=null; connection=null
                val complete = try {
                    DownloadRanges.receive(context,store,id,sourceUrl,requestHeaders,target,
                        resume,total,newValidator,plannedWorkers,hostPacer,expectedResource=knownResource,
                        partPreference=prefs.getPreference(DOWNLOAD_HTTP_PART_MIB,"1") ?: "1",
                        preallocate = advanced.enabled(AdvancedDownloadFlag.PREALLOCATE),
                        rolling = advanced.enabled(AdvancedDownloadFlag.RANGE_WINDOW),
                        balanceTail = advanced.enabled(AdvancedDownloadFlag.BALANCE_HTTP_TAIL),
                        useOkHttp = useOkHttp,
                        redirectCookieProvider=cookieProvider,browserProfileBound=browserProfileBound,
                        progressiveSession=progressiveSession.takeIf { useProgressiveRanges },
                        allowMediaHttpDowngrade=!ordinaryOnly && !anonymousCopy,
                        followRedirects=!webDavTransfer,
                        savedSparse=reusableSparse,
                        space=space,
                        inspectionGeneration = item.generation,
                        progressiveBlockBytes=(if (hostPacer.rateLimited) 1L else
                            (prefs.getPreference(DOWNLOAD_HTTP_PART_MIB,"1")?.toLongOrNull()
                                ?.takeIf { it in 1L..4L } ?: 1L)) * 1024L * 1024L,
                        pacerForHosts = if (domainRateBatch.rules.isEmpty()) null else pacerFactory::forHosts,
                        hostConnections = hostConnections,
                        onBodyBytesRead = { bytes ->
                            bodyHistory.record(bytes)
                            speedAttempt?.recordAndStartMeasuring(bytes)
                        },
                        timeouts = httpTimeouts)
                } catch(cancelled: CancellationException) { throw cancelled }
                catch(rejected: DownloadCaptureGuard.Rejected) { throw rejected }
                catch(_: DownloadRanges.Paused) { return }
                catch(refused: RestrictedDownloadRedirect) { throw refused }
                catch(refused: DownloadRanges.Refused) {
                    val hint = if (webDavTransfer) "Revise o arquivo em Ferramentas → WebDAV." else "Confira o link e a sessão."
                    throw PermanentFailure("O servidor recusou o download (HTTP ${refused.status}). $hint", refused.status)
                }
                catch(error: IOException) {
                    if (isDownloadStorageFailure(error, DownloadFailureMessage.Phase.TRANSFER)) throw error
                    val checkpoint = store.get(id)?.takeIf { it.state == "DOWNLOADING" } ?: return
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
                    if ((error is DownloadRetryableHttpFailure || error is java.net.SocketTimeoutException) &&
                        SparseHttpCheckpoint.canKeep(checkpoint.json)
                    ) throw error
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
                speedAttempt?.close()
                if (complete) {
                    phase=DownloadFailureMessage.Phase.FINISHING
                    verifyAndSave(id,target)
                }
                return
            }
            val encoding = connection.getHeaderField("Content-Encoding")
            val trafficCheckpoint = DownloadHttpTargetCheckpoint.forResponse(
                ordinaryLocalSingleStream = !ordinaryOnly && progressiveSession == null && savedSparse == null &&
                    !item.json.has("playerCapture") && volumePath != null &&
                    (encoding.isNullOrBlank() || encoding.equals("identity", ignoreCase = true)),
                status = code, endExclusive = responseEnd, total = total, validator = newValidator,
                resource = responseResourceFingerprint, item = item,
            )
            val bufferSize=(prefs.getPreference("downloads.buffer_kb","256")?.toIntOrNull() ?: 256).coerceIn(64,512)*1024
            var count=resume; var committedAt=android.os.SystemClock.elapsedRealtime(); var previous=resume; var checkedAt=0L
            target.open().use { output ->
                output.seek(resume)
                connection.inputStream.use { input ->
                    speedAttempt?.setMeasuring(true)
                    val buffer=ByteArray(bufferSize)
                    while(true) {
                        currentCoroutineContext().ensureActive()
                        val controlNow=android.os.SystemClock.elapsedRealtime()
                        if(controlNow-checkedAt>=250) {
                            checkedAt=controlNow
                            if(!isDownloading(id)) {
                                output.sync()
                                publishProgressivePrefix(progressiveSession,count,total)
                                store.mutate(id) {
                                    it.put("bytes",count)
                                    progressiveSession?.let { session -> it.putProgressiveCheckpoint(session) }
                                }
                                return
                            }
                            if (trafficCheckpoint?.canHold(count) == true && activeHttpTarget.shouldHold(controlNow)) {
                                output.sync()
                                var committed = false
                                store.mutateTransferIfPresent(id) { row -> committed = trafficCheckpoint.commit(row, count) }
                                val current = if (committed) null else store.get(id)
                                if (committed || current == null || current.state != "DOWNLOADING" ||
                                    !trafficCheckpoint.stillOwns(current.json) || current.bytes > count) return
                            }
                        }
                        val read=input.read(buffer, 0, hostPacer.readSize(buffer.size))
                        if(read<0) break
                        recordHttpBody(read)
                        hostPacer.consume(read)
                        if(responseEnd!=null && count+read>responseEnd) throw PermanentFailure("O servidor enviou dados fora da faixa solicitada")
                        if(count==0L) {
                            val prefix=String(buffer,0,minOf(read,256),Charsets.UTF_8).trimStart().lowercase()
                            if(!webDavTransfer && prefix.startsWith("#extm3u")) {
                                if (anonymousCopy) throw PermanentFailure(DOWNLOAD_COPY_DIRECT_ONLY)
                                store.mutate(id){it.put("hls",true)}
                                throw IOException("Playlist detectada; preparando download HLS")
                            }
                            if(!webDavTransfer && (prefix.startsWith("<mpd") ||
                                (prefix.startsWith("<?xml") && prefix.contains("<mpd")))) {
                                if (anonymousCopy) throw PermanentFailure(DOWNLOAD_COPY_DIRECT_ONLY)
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
                                        progressiveSession?.bind(refined.generation)
                                        progressiveSession?.configure(refined.generation, total, rangeSafe, resume)
                                    }
                                    runCatching { target.syncName() }
                                }
                            }
                        }
                        if(total>=0 && count+read>total) throw PermanentFailure("O servidor enviou mais dados que o tamanho informado")
                        try {
                            space?.beforeWrite(read)
                        } catch (failure: DownloadStorageFailure) {
                            if (capacityBinding != null && failure.cause is DownloadInsufficientSpace) {
                                // This chunk was not written. Preserve only already written and synced data.
                                runCatching {
                                    output.sync()
                                    publishProgressivePrefix(progressiveSession, count, total)
                                    store.mutate(id) { row ->
                                        if (knownCapacityBinding(row) == capacityBinding &&
                                            row.optString("state") in setOf("DOWNLOADING", "PAUSED")
                                        ) {
                                            row.put("bytes", count).put("speed", 0)
                                            progressiveSession?.let { row.putProgressiveCheckpoint(it) }
                                        }
                                    }
                                }.exceptionOrNull()?.let { if (it is CancellationException) throw it }
                            }
                            throw failure
                        }
                        output.write(buffer,0,read); count+=read
                        val now=android.os.SystemClock.elapsedRealtime()
                        if(now-committedAt>=1000) {
                            output.sync()
                            publishProgressivePrefix(progressiveSession,count,total)
                            val speed=(count-previous)*1000/(now-committedAt).coerceAtLeast(1)
                            store.mutate(id) {
                                it.put("bytes",count).put("speed",speed)
                                progressiveSession?.let { session -> it.putProgressiveCheckpoint(session) }
                            }
                            DownloadCaptureGuard.probe(context,store,id,target.readUri(),count)
                            previous=count; committedAt=now
                        }
                    }
                }
                speedAttempt?.close()
                httpResponse.endBodyMeasurement()
                output.sync()
            }
            publishProgressivePrefix(progressiveSession,count,total)
            store.mutate(id) {
                it.put("bytes",count).put("speed",0)
                progressiveSession?.let { session -> it.putProgressiveCheckpoint(session) }
            }
            if(total>=0 && count!=total) throw IOException("Transferência interrompida antes do fim")
            if(count==0L) throw PermanentFailure("O arquivo recebido está vazio")
            if(!isDownloading(id)) return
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
            phase=DownloadFailureMessage.Phase.FINISHING
            verifyAndSave(id,target)
        } catch(cancelled: CancellationException) {
            withContext(NonCancellable+Dispatchers.IO) {
                runCatching { store.mutate(id) { if(it.optString("state") in DownloadState.pending) it.put("state","QUEUED").put("speed",0) } }
            }
            throw cancelled
        } catch (_: DownloadHostWaitStopped) {
            return
        } catch(error: Exception) {
            val item=store.get(id) ?: return
            if(item.state !in DownloadState.pending && item.state != "PAUSED") return
            val retryResponse = error as? DownloadRetryableHttpFailure
            val confirmedStatus = retryResponse?.status ?: (error as? PermanentFailure)?.httpStatus ?: -1
            val now = System.currentTimeMillis()
            val needed = ((error as? DownloadStorageFailure)?.cause as? DownloadInsufficientSpace)?.requiredFreeBytes
            val stoppedBinding = capacityBinding
            if (needed != null && stoppedBinding != null && knownCapacityBinding(item.json) == stoppedBinding) {
                val remaining = if (capacityTotal > 0L)
                    capacityTotal - item.bytes.coerceIn(0L, capacityTotal) else 0L
                val required = maxOf(needed, DownloadStorageCapacityHold.requiredFreeBytes(remaining, DOWNLOAD_SPACE_RESERVE_BYTES))
                val hold = DownloadStorageCapacityHold.create(stoppedBinding, required, now)
                store.mutateTransferIfPresent(id) { row ->
                    if (knownCapacityBinding(row) == stoppedBinding &&
                        row.optString("state") in setOf("DOWNLOADING", "PAUSED")
                    ) {
                        if (row.optString("state") == "DOWNLOADING") row.put("state", "WAITING")
                        row.setCapacityQueueHold(hold)
                        row.put("speed", 0).put("message", "Aguardando espaço livre no armazenamento.")
                    }
                }
                return
            }
            val serverDeadline = DownloadRetryPolicy.retryAfterDelay(retryResponse?.retryAfter,now)
                ?.takeIf { it > 0L }?.let { now + it } ?: 0L
            val attempts=item.json.optInt("attempts")+1
            // Congestion, network preemption and temporary stalls must remain
            // resumable even after many attempts. Only definitive bad sources,
            // invalid destinations and rejected captured media are terminal.
            val storageFailure=isDownloadStorageFailure(error,phase)
            val historyFailure = classifyRetryHistoryFailure(error, confirmedStatus, storageFailure)
            val receivedBeforeFailure = speedAttempt?.finishAndReadReceivedBytes(item.generation)
            fun recordHistory(row: JSONObject, plannedRetry: Long?) {
                row.appendDownloadRetryHistory(DownloadRetryHistoryPolicy.Event(
                    occurredAtMs = now, phase = phase, failure = historyFailure,
                    httpStatus = confirmedStatus.takeIf { it in 100..599 },
                    retryAtMs = plannedRetry?.takeIf { it >= now },
                    measuredBodyBytes = receivedBeforeFailure,
                ))
            }
            val retryable=(error is IOException && error !is PermanentFailure &&
                error !is DownloadSessionUnavailableException && error !is DownloadCaptureGuard.Rejected &&
                error !is RestrictedDownloadRedirect) || storageFailure
            val preferences = ReiVexPreferences(context)
            val itemConnections = item.json.optInt(DOWNLOAD_ITEM_CONNECTIONS)
            val adaptedCap = if (!item.json.optBoolean("parallelDisabled") &&
                !item.json.optBoolean("hls") && !item.json.optBoolean("adaptiveDash")
            ) adaptiveConnectionsAfterOverload(
                downloadConnectionCount(preferences.getPreference("downloads.connections", "4"), itemConnections),
                item.json.optInt(DOWNLOAD_ADAPTIVE_CONNECTION_CAP),
                advanced.enabled(AdvancedDownloadFlag.ADAPTIVE_HTTP_CONNECTIONS), itemConnections, confirmedStatus,
            ) else null
            val retryLimit = readDownloadRetryLimit(preferences.getPreference(DOWNLOAD_RETRY_LIMIT, "0"))
            val exhausted = downloadRetryLimitReached(attempts,retryable,storageFailure,retryLimit)
            val meta = runCatching { store.secret(item).optJSONArray("metalinkSources") }.getOrNull()
            if (!verifiedMetalinkAttempt && meta != null && item.state == "DOWNLOADING" && phase == DownloadFailureMessage.Phase.CONNECTION &&
                !downloadRetryLimitReached(attempts, retryable = true, storageFailure, retryLimit)
            ) {
                val nextSource = MetalinkMirrorPolicy.nextSourceIndex(
                    sourceCount = meta.length(),
                    currentIndex = item.json.optInt("metalinkMirrorIndex"),
                    fallbackAttempts = item.json.optInt("metalinkFallbackAttempts"),
                    httpStatus = confirmedStatus.takeIf { it > 0 },
                    connectionFailureBeforeHeaders = connection == null && retryable &&
                        !storageFailure && error !is javax.net.ssl.SSLException,
                    bodyStarted = item.bytes > 0L,
                )
                if (nextSource != null) {
                    val minimum = readDownloadRetryMinimum(preferences.getPreference(DOWNLOAD_RETRY_MINIMUM_SECONDS, "0"))
                    val next = DownloadRetryPolicy.nextAttempt(attempts, id, retryResponse?.retryAfter, now, minimum)
                    val scheduled = store.mutate(id) {
                        if (it.optLong("generation") == item.generation &&
                            it.optString("signature") == item.json.optString("signature") &&
                            it.optString("state") == "DOWNLOADING" && it.optLong("bytes") == 0L
                        ) {
                            it.put("state", "WAITING").put("metalinkMirrorIndex", nextSource)
                                .put("metalinkFallbackAttempts", item.json.optInt("metalinkFallbackAttempts") + 1)
                                .put("restart", true).put("bytes", 0).put("total", -1)
                                .put("attempts", attempts).put("speed", 0).put("nextAttempt", next)
                                .put(DOWNLOAD_SERVER_RETRY_UNTIL, serverDeadline)
                                .put("lastHttpStatus", confirmedStatus)
                                .put("lastFailureKind", error.javaClass.simpleName.take(64))
                                .put("lastFailurePhase", phase.name)
                                .put("message", "A próxima fonte confirmada será tentada desde o início.")
                            recordHistory(it, next)
                            listOf("validator", "serverHash", "serverHashType", "rangeFallbackResource", "effectiveHost", DOWNLOAD_ADAPTIVE_CONNECTION_CAP)
                                .forEach(it::remove)
                        }
                    }
                    if (scheduled.state == "WAITING" &&
                        scheduled.json.optInt("metalinkMirrorIndex", -1) == nextSource
                    ) return
                }
            }
            val permanent=exhausted || error is DownloadCaptureGuard.Rejected || error is PermanentFailure ||
                error is DownloadSessionUnavailableException || error is RestrictedDownloadRedirect ||
                (error is SecurityException && !storageFailure) || error is IllegalArgumentException ||
                (!retryable && attempts>=12)
            val minimumRetryMs = if(retryable && !permanent)
                readDownloadRetryMinimum(preferences.getPreference(DOWNLOAD_RETRY_MINIMUM_SECONDS, "0")) else 0L
            val nextAttempt = DownloadRetryPolicy.nextAttempt(attempts,id,retryResponse?.retryAfter,now,minimumRetryMs)
            store.mutate(id) {
                if (it.optLong("generation") != item.generation ||
                    it.optString("signature") != item.json.optString("signature")) return@mutate
                val state = it.optString("state")
                if (state == "PAUSED") {
                    adaptedCap?.let { cap -> it.put(DOWNLOAD_ADAPTIVE_CONNECTION_CAP, cap) }
                    if (serverDeadline > 0L || confirmedStatus == 429 || confirmedStatus == 503) {
                        it.put("lastHttpStatus",confirmedStatus).put("nextAttempt",nextAttempt)
                            .put(DOWNLOAD_SERVER_RETRY_UNTIL,serverDeadline)
                    }
                    return@mutate
                }
                if (state !in setOf("DOWNLOADING","VERIFYING","SAVING")) return@mutate
                adaptedCap?.let { cap -> it.put(DOWNLOAD_ADAPTIVE_CONNECTION_CAP, cap) }
                it.put("state",if(permanent) "ERROR" else "WAITING").put("attempts",attempts).put("speed",0)
                    .put("nextAttempt",nextAttempt).put(DOWNLOAD_SERVER_RETRY_UNTIL,serverDeadline)
                    .put("lastHttpStatus",confirmedStatus)
                    .put("lastFailureKind",error.javaClass.simpleName.take(64))
                    .put("lastFailurePhase",phase.name)
                    .put("message",if(storageFailure && exhausted) DownloadFailureMessage.storageExhausted() else when(error) {
                        is DownloadCaptureGuard.Rejected -> error.message
                        is PermanentFailure -> error.message
                        is DownloadSessionUnavailableException -> error.message
                        is RestrictedDownloadRedirect -> error.message
                        is SecurityException -> if(storageFailure) DownloadFailureMessage.pending(error,phase,attempts,item.bytes)
                            else "Permissão de destino indisponível. Escolha novamente a pasta."
                        else -> if (exhausted) "Limite de tentativas automáticas atingido. Toque em Retomar para tentar novamente."
                        else if(permanent) "Não foi possível concluir. Confira o link, a conexão e tente retomar."
                        else DownloadFailureMessage.pending(error,phase,attempts,item.bytes)
                    })
                recordHistory(it, nextAttempt.takeUnless { permanent })
            }
        } finally {
            speedAttempt?.close()
            try {
                httpResponse?.close()
            } finally {
                activeTransfers.remove(id)
                if (store.get(id)?.state == "CANCELLED") runCatching { store.cleanupCancelledTransfer(id) }
            }
            progressiveSession?.let { session ->
                if (store.get(id)?.state in setOf("COMPLETE", "CANCELLED", "CORRUPT"))
                    ProgressiveTransferRegistry.remove(session)
            }
        }
    }
    /** Explicit FTPS is replayed from zero, and bytes never reach SAF before final protocol confirmation. */
    private suspend fun receiveReviewedFtps(item: DownloadItem, target: DownloadTransferFile, pacer: DownloadChunkPacer) {
        val id = item.id
        var stage: File? = null
        fun requireManualRetry(message: String) {
            store.mutateTransferIfPresent(id) { row ->
                if (row.canFinishFtpsAttempt(item.generation, "DOWNLOADING", "VERIFYING", "SAVING")) {
                    row.put("state", "ERROR").put("bytes", 0).put("speed", 0).put("message", message)
                }
            }
        }
        try {
            if (!ftpsMayCreateNewOutput(item)) {
                requireManualRetry("Uma saída FTPS anterior foi preservada. Confira a pasta e crie outra tarefa se necessário.")
                return
            }
            val request = store.reviewedFtpsRequest(item)
                ?: throw IOException("A autorização FTPS não está mais disponível.")
            val destination = Uri.parse(item.json.optString("destination"))
            if (context.contentResolver.persistedUriPermissions.none { it.uri == destination && it.isWritePermission }) {
                throw IOException("A pasta FTPS precisa ser autorizada novamente.")
            }
            if (!isDownloading(id)) return
            val file = store.ftpsPrivateStage(item)
            stage = file
            val source = request.source
            val total = source.reviewed.size
            require(total > 0L)
            store.mutate(id) { row ->
                if (row.optString("state") == "DOWNLOADING") {
                    row.put("bytes", 0).put("total", total).put("speed", 0).remove("restart")
                }
            }
            if (!isDownloading(id)) return
            FtpsReadClient(source.endpoint).use { client ->
                coroutineScope {
                    val receiving = this
                    val watch = launch(Dispatchers.IO) {
                        while (isActive) {
                            delay(250)
                            if (store.get(id)?.state != "DOWNLOADING") {
                                receiving.cancel(CancellationException("Transferência FTPS saiu do estado ativo."))
                                return@launch
                            }
                        }
                    }
                    try {
                        client.connect(request.username, request.password)
                        var count = 0L
                        var previous = 0L
                        var last = android.os.SystemClock.elapsedRealtime()
                        FileOutputStream(file, false).use { output ->
                            client.fetchPaced(source.children, source.reviewed, pacer::readSize) { buffer, size ->
                                currentCoroutineContext().ensureActive()
                                pacer.consume(size)
                                currentCoroutineContext().ensureActive()
                                withDownloadStorageAccess { output.write(buffer, 0, size) }
                                count += size
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (now - last >= 1_000) {
                                    val delta = now - last
                                    store.mutateTransferIfPresent(id) {
                                        if (it.optString("state") == "DOWNLOADING") {
                                            it.put("bytes", count).put("speed", (count - previous) * 1_000 / delta)
                                        }
                                    }
                                    last = now
                                    previous = count
                                }
                            }
                            if (count != total) throw IOException("O servidor FTPS não entregou o tamanho revisado.")
                            withDownloadStorageAccess { output.fd.sync() }
                        }
                    } finally {
                        watch.cancelAndJoin()
                    }
                }
            }
            if (!isDownloading(id)) return
            store.mutateTransferIfPresent(id) { row ->
                if (row.optString("state") == "DOWNLOADING" && row.optLong("generation") == item.generation) {
                    row.put("bytes", file.length()).put("total", total).put("speed", 0)
                }
            }
            if (isDownloading(id)) verifyAndSave(id, target)
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            requireManualRetry("A transferência FTPS excedeu o tempo limite. Retome para baixar desde o início.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            requireManualRetry("A transferência FTPS não pôde ser concluída. Confira o servidor e o acesso à pasta.")
        } finally {
            stage?.let { runCatching { it.delete() } }
            store.mutateTransferIfPresent(id) { row ->
                if (row.optString("state") in setOf("PAUSED", "CANCELLED", "QUEUED")) row.put("bytes", 0).put("speed", 0)
            }
        }
    }

    /**
     * The remote path is re-opened from byte zero after pin verification. Pacing never runs
     * on the SSH executor and the selected SAF tree does not see unverified transfer bytes.
     */
    private suspend fun receivePinnedSftp(item: DownloadItem, pacer: DownloadChunkPacer) {
        val id = item.id
        val kind = ReviewedRemoteSource.SFTP
        var stage: File? = null
        fun requireManualRetry(message: String) {
            store.mutateTransferIfPresent(id) { row ->
                if (kind.matchesAttempt(row, item.generation, "DOWNLOADING", "VERIFYING", "SAVING")) {
                    row.put("state", "ERROR").put("bytes", 0).put("speed", 0).put("message", message)
                }
            }
        }
        fun owned() = store.get(id)?.json?.let { kind.matchesAttempt(it, item.generation, "DOWNLOADING") } == true
        try {
            if (item.output.isNotBlank()) {
                requireManualRetry("Uma saída SFTP anterior foi preservada. Confira a pasta antes de criar outra tarefa.")
                return
            }
            val request = store.reviewedSftpRequest(item)
            if (request == null) {
                requireManualRetry("A autorização SFTP não está mais disponível. Selecione o arquivo novamente na ferramenta SFTP.")
                return
            }
            val destination = Uri.parse(item.json.optString("destination"))
            if (!store.sftpQueueDestinationPermitted(item)) {
                requireManualRetry("A pasta SFTP precisa ser autorizada novamente.")
                return
            }
            if (DocumentFile.fromTreeUri(context, destination)?.let { it.isDirectory && it.canWrite() } != true) {
                requireManualRetry("A pasta SFTP escolhida não está disponível.")
                return
            }
            if (!owned()) return
            val total = requireNotNull(request.source.reviewed.size)
            val file = store.sftpPrivateStage(item)
            stage = file
            store.mutateTransferIfPresent(id) { row ->
                if (kind.matchesAttempt(row, item.generation, "DOWNLOADING")) {
                    row.put("bytes", 0).put("total", total).put("speed", 0).remove("restart")
                }
            }
            if (!owned()) return
            val copied = coroutineScope {
                val receiving = this
                val watch = launch(Dispatchers.IO) {
                    while (isActive) {
                        delay(250)
                        if (!owned()) {
                            receiving.cancel(CancellationException("O download SFTP não está ativo."))
                            break
                        }
                    }
                }
                try {
                    var written = 0L
                    var previous = 0L
                    var last = android.os.SystemClock.elapsedRealtime()
                    FileOutputStream(file, false).use { output ->
                        val count = receiveReviewedSftp(request, pacer::readSize) { buffer, size ->
                            currentCoroutineContext().ensureActive()
                            pacer.consume(size)
                            currentCoroutineContext().ensureActive()
                            withDownloadStorageAccess { output.write(buffer, 0, size) }
                            written += size
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - last >= 1_000L) {
                                val speed = (written - previous) * 1_000L / (now - last)
                                store.mutateTransferIfPresent(id) { row ->
                                    if (kind.matchesAttempt(row, item.generation, "DOWNLOADING"))
                                        row.put("bytes", written).put("speed", speed)
                                }
                                last = now
                                previous = written
                            }
                        }
                        if (count != written || count != total) throw SftpReadException(SftpFailure.CHANGED)
                        withDownloadStorageAccess { output.fd.sync() }
                        count
                    }
                } finally {
                    watch.cancelAndJoin()
                }
            }
            if (!owned()) return
            if (copied != total || file.length() != total) throw SftpReadException(SftpFailure.STORAGE)
            // Only the reviewed private stage goes to SAF. The HTTP/media pipeline can
            // rename/remux/discard generic URIs, none of which are allowed for this source.
            store.mutateTransferIfPresent(id) { row ->
                if (kind.matchesAttempt(row, item.generation, "DOWNLOADING") && row.optString("output").isBlank())
                    row.put("bytes", copied).put("total", total).put("speed", 0).put("state", "SAVING")
            }
            val saving = store.get(id) ?: return
            if (!kind.matchesAttempt(saving.json, item.generation, "SAVING") || saving.output.isNotBlank()) return
            currentCoroutineContext().ensureActive()
            val published = publishVerifiedReviewedRemote(context, store, saving, file, kind)
            if (store.completeReviewedSftp(id, item.generation, published, total)) {
                DownloadAutomaticZip.schedule(context, store, DownloadAdvancedPreferences(context), id, saving.name)
            } else {
                requireManualRetry("O arquivo SFTP foi preservado, mas a conclusão não pôde ser confirmada. Confira a pasta.")
            }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            requireManualRetry("O servidor SFTP não respondeu a tempo. Retome para baixar desde o início.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: SftpReadException) {
            val safe = when (failure.reason) {
                SftpFailure.KEY_MISMATCH -> "A chave do servidor SFTP não corresponde à aprovada. Confira a impressão digital antes de criar outra tarefa."
                SftpFailure.CHANGED, SftpFailure.PATH -> "O arquivo ou a pasta SFTP mudou. Revise o arquivo novamente."
                SftpFailure.SIGN_IN -> "O servidor SFTP recusou a conta. Autorize uma nova tarefa com a senha correta."
                SftpFailure.TIMEOUT -> "O servidor SFTP não respondeu a tempo. Retome para baixar desde o início."
                SftpFailure.STORAGE -> "Não foi possível gravar o arquivo SFTP. Confira a pasta e o espaço."
                else -> "A transferência SFTP foi interrompida. Confira o servidor antes de retomar."
            }
            requireManualRetry(safe)
        } catch (_: Exception) {
            requireManualRetry("Não foi possível concluir a transferência SFTP. Confira a conta, a pasta escolhida e o espaço disponível.")
        } finally {
            stage?.let { runCatching { it.delete() } }
            store.mutateTransferIfPresent(id) { row ->
                if (kind.matchesAttempt(row, item.generation, "PAUSED", "CANCELLED", "QUEUED"))
                    row.put("bytes", 0).put("speed", 0)
            }
        }
    }

    private suspend fun receiveHls(
        id: String,url: String,headers: Map<String,String>,target: DownloadTransferFile,
        pacer: DownloadChunkPacer,cookieProvider: DownloadCookieProvider,browserProfileBound: Boolean,
        outputFormat:StreamOutputFormat,
    ): Boolean = try {
        DownloadHls(context,store).receive(
            id,url,headers,target,pacer,cookieProvider,browserProfileBound,outputFormat,
        )
    } catch(error: IllegalArgumentException) { throw PermanentFailure(error.message ?: "Playlist HLS incompatível") }
    catch(error: IllegalStateException) { throw PermanentFailure(error.message ?: "Playlist HLS incompatível") }
    private suspend fun receiveDash(
        id:String,url:String,target:DownloadTransferFile,headers:Map<String,String>,
        cookieProvider:DownloadCookieProvider,browserProfileBound:Boolean,outputFormat:StreamOutputFormat,
        pacer:DownloadChunkPacer,
    ):Boolean = try {
        DownloadAdaptiveTransfer(context,store).receiveDash(
            id,url,target,headers,cookieProvider,browserProfileBound,outputFormat,pacer,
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

    private fun restart(id: String,target: DownloadTransferFile, progressiveSession: ProgressiveDownloadSession? = null) {
        progressiveSession?.reset(progressiveSession.currentGeneration())
        target.open().use { it.setLength(0); it.sync() }
        val item = store.mutate(id) {
            it.put("generation",it.optLong("generation")+1).put("bytes",0).put("total",-1)
            it.remove("validator"); it.remove(ADAPTIVE_OUTPUT_FORMAT); it.remove("rangeFallbackResource"); it.remove("serverHash"); it.remove("serverHashType")
            it.put("hlsIndex",0); it.remove("hlsFingerprint"); it.remove("progressiveRanges"); it.remove(SPARSE_HTTP_CHECKPOINT); it.put("episodeCommittedBytes",0)
            if(it.has("playerCapture"))it.put("captureApproved",false).put("captureProbeStage",0)
        }
        progressiveSession?.reset(item.generation)
    }
    private suspend fun verifyAndSave(id: String,target: DownloadTransferFile) {
        val file=target.legacyFile // Pre-Android 10 and previously started private downloads.
        val item=store.get(id) ?: return
        val ftps = item.json.optBoolean(DOWNLOAD_FTPS_SOURCE)
        if (item.json.has(DOWNLOAD_SFTP_SOURCE)) return
        if (ftps && !item.json.canFinishFtpsAttempt(item.generation, "DOWNLOADING")) return
        if(item.state !in DownloadState.pending) return
        DownloadCaptureGuard.probe(context,store,id,target.readUri(),item.bytes,complete=true)
        val verifying = store.mutate(id) { row ->
            if (if (ftps) row.canFinishFtpsAttempt(item.generation, "DOWNLOADING")
                else row.optString("state") in DownloadState.pending) row.put("state", "VERIFYING")
        }
        if (ftps && !verifying.json.canFinishFtpsAttempt(item.generation, "VERIFYING")) return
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
                store.mutate(id){it.put("state","CORRUPT").put("message","O arquivo recebido não confere com o hash esperado. Reinicie o download para obter outra cópia.")}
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
            val saving = store.mutate(id) { row ->
                if (if (ftps) row.canFinishFtpsAttempt(item.generation, "VERIFYING")
                    else row.optString("state") in DownloadState.pending) row.put("state", "SAVING")
            }
            if (if (ftps) !saving.json.canFinishFtpsAttempt(item.generation, "SAVING")
                else store.get(id)?.state != "SAVING") return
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
        if (item.json.has(DOWNLOAD_SFTP_SOURCE)) throw IOException("A origem SFTP precisa de publicação própria.")
        if (item.json.optBoolean(DOWNLOAD_FTPS_SOURCE)) return publishVerifiedFtps(context, store, item, file)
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
