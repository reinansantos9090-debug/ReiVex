package com.reivex.browser.downloads

import com.reivex.browser.activity.ActivityKind
import com.reivex.browser.activity.LocalActivityLog
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.webkit.MimeTypeMap
import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import com.reivex.browser.profiles.isProfileId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object DownloadState {
    val pending = setOf("QUEUED", "DOWNLOADING", "WAITING", "VERIFYING", "SAVING")
    val labels = mapOf("QUEUED" to "Na fila", "DOWNLOADING" to "Baixando", "WAITING" to "Aguardando conexão / nova tentativa",
        "VERIFYING" to "Preparando arquivo", "SAVING" to "Salvando na pasta", "PAUSED" to "Pausado",
        "COMPLETE" to "Concluído", "ERROR" to "Falhou", "CORRUPT" to "Integridade não confere", "CANCELLED" to "Cancelado")
}

data class DownloadItem(val json: JSONObject) {
    val id: String get() = json.getString("id")
    internal val queueGroupId: String get() = json.downloadQueueGroupId()
    // The app-controlled virtual URI protects the original episode filename from
    // a generic CDN/provider rename. When remux changes TS <-> MP4, the new
    // container extension recorded by the engine must take precedence instead.
    val name: String get() {
        val stored = json.optString("name")
        if(json.optBoolean("serverNameResolved")) return stored
        val virtual = Uri.parse(json.optString("virtualUri")).lastPathSegment
            ?.takeIf { it.isNotBlank() } ?: return stored
        val mimeExtension = when (json.optString("mime").substringBefore(';').lowercase()) {
            "video/mp4" -> "mp4"
            "video/mp2t" -> "ts"
            "video/x-matroska" -> "mkv"
            "video/webm" -> "webm"
            "video/x-msvideo" -> "avi"
            "video/quicktime" -> "mov"
            "video/x-ms-wmv" -> "wmv"
            "video/x-flv" -> "flv"
            "video/3gpp" -> "3gp"
            else -> null
        }
        val storedExtension = stored.substringAfterLast('.', "").lowercase()
        val virtualExtension = virtual.substringAfterLast('.', "").lowercase()
        if (mimeExtension != null && storedExtension == mimeExtension &&
            virtualExtension != mimeExtension) return stored
        return virtual
    }
    val state: String get() = json.optString("state", "QUEUED")
    val bytes: Long get() = json.optLong("bytes")
    val total: Long get() = json.optLong("total", -1)
    val generation: Long get() = json.optLong("generation")
    internal val completedAtEpochMillis: Long? get() =
        (json.opt("completedAtEpochMillis") as? Number)?.toLong()?.takeIf { state == "COMPLETE" && it > 0 }
    val mime: String get() = json.optString("mime", "application/octet-stream")
    val output: String get() = json.optString("output")
    val virtualUri: Uri get() = Uri.parse(json.getString("virtualUri"))
}

internal data class DownloadSessionBinding(
    val workspaceId: String,
    val browserProfileBound: Boolean,
    val externalSessionIsolated: Boolean = false,
)

/** Parse one already-decrypted request secret without silently downgrading a damaged binding. */
internal fun downloadSessionBinding(payload: JSONObject, legacyExternalInitialGet: Boolean = false): DownloadSessionBinding {
    val bound=payload.optBoolean("browserProfileBound",false)
    val raw=payload.optString("workspaceId")
    val workspace=when {
        raw==DEFAULT_BROWSER_PROFILE_ID -> DEFAULT_BROWSER_PROFILE_ID
        bound && isProfileId(raw) -> raw
        !bound && raw.isBlank() -> DEFAULT_BROWSER_PROFILE_ID // old queue entries
        else -> throw DownloadSessionUnavailableException()
    }
    return DownloadSessionBinding(workspace, bound, hasIsolatedDownloadSession(payload, legacyExternalInitialGet))
}

private fun serverRetryDeadline(row: JSONObject): Long = protectedDownloadRetryUntil(
    row.optString("state"), row.optLong("nextAttempt"), row.optInt("lastHttpStatus"),
    row.optLong(DOWNLOAD_SERVER_RETRY_UNTIL),
)

/** Use the same eligibility for the runner's candidate scan and transaction. */
internal fun downloadQueueEligible(row: JSONObject, now: Long): Boolean =
    row.optString("state") in DownloadState.pending && downloadQueueNextAt(row) <= now

/** Earliest durable wake for a queued start, retry backoff, or server Retry-After. */
internal fun downloadQueueNextAt(row: JSONObject): Long = downloadQueueDeadlineAt(
    row.optLong("earliestStart"),row.optLong("nextAttempt"),serverRetryDeadline(row),
)

// Local queue metadata only: not copied into new/imported downloads or exposed with request credentials.
private const val TERMINAL_NOTICE = "terminalNoticeV1"
// A queue summary belongs to the live process that completed the transfer, not restored history.
private const val QUEUE_SUMMARY_PROCESS = "queueSummaryProcessV1"
private val queueSummaryProcessToken by lazy { UUID.randomUUID().toString() }

private val emptyTerminalNotice = DownloadTerminalReplayPolicy.Slot()

private fun terminalNoticeSlot(raw: Any?): DownloadTerminalReplayPolicy.Slot? {
    if (raw == null) return emptyTerminalNotice
    val value = raw as? JSONObject ?: return null
    val revision = when (val encoded = value.opt("revision")) {
        is Int -> encoded.toLong()
        is Long -> encoded
        else -> return null
    }.takeIf { it > 0L } ?: return null
    val pending = if (!value.has("pending")) null else when (value.opt("pending")) {
        "SUCCESS" -> DownloadTerminalReplayPolicy.Outcome.SUCCESS
        "FAILURE" -> DownloadTerminalReplayPolicy.Outcome.FAILURE
        else -> return null
    }
    return DownloadTerminalReplayPolicy.Slot(revision, pending)
}

private fun JSONObject.storeTerminalNotice(slot: DownloadTerminalReplayPolicy.Slot) {
    if (slot.revision == 0L) {
        remove(TERMINAL_NOTICE)
    } else {
        put(TERMINAL_NOTICE, JSONObject().put("revision", slot.revision).apply {
            slot.pending?.let { put("pending", it.name) }
        })
    }
}

private fun JSONObject.updateTerminalNotice(
    previous: DownloadTerminalReplayPolicy.Slot?, oldState: String, engineResult: Boolean,
) {
    if (previous == null) {
        // Do not reuse a revision from a malformed slot or let generic mutations mint events.
        put(TERMINAL_NOTICE, JSONObject.NULL)
        return
    }
    storeTerminalNotice(DownloadTerminalReplayPolicy.recordTransition(
        previous, oldState, optString("state", "QUEUED"), engineResult,
    ))
}

internal fun DownloadItem.pendingTerminalNotice(): DownloadTerminalReplayPolicy.Event? {
    val currentState = state
    if (currentState != "COMPLETE" && currentState != "ERROR") return null
    val raw = json.opt(TERMINAL_NOTICE) ?: return null
    return DownloadTerminalReplayPolicy.pendingEvent(id, currentState, terminalNoticeSlot(raw))
}

/** Queue records live in ReiVex's private download database. */
internal class DownloadPackageDuplicateException : IllegalStateException()

internal data class DownloadQueueRead(val items: List<DownloadItem>, val unreadableRows: Int)

/** Durable progress checkpoints are coalesced to this cadence; see [DownloadLiveProgress]. */
internal const val DOWNLOAD_PROGRESS_PERSIST_MILLIS = 5_000L

/**
 * Ephemeral transfer progress (bytes/speed) kept in memory instead of the queue
 * database. Persisting it every second invalidated the whole queue snapshot
 * (every transaction bumps the commit counter the UI and scheduler watch), so
 * writers now publish here at their natural cadence and persist a durable
 * checkpoint only every [DOWNLOAD_PROGRESS_PERSIST_MILLIS] and on
 * pause/finish/failure paths, which already write the row. A crash therefore
 * resumes from a checkpoint at most that old; the partial file is trimmed back
 * to the persisted byte count on the next attempt, exactly as before.
 */
internal object DownloadLiveProgress {
    private data class Entry(val bytes: Long, val speed: Long)
    private val entries = java.util.concurrent.ConcurrentHashMap<String, Entry>()

    fun publish(id: String, bytes: Long, speed: Long) {
        if (bytes >= 0) entries[id] = Entry(bytes, speed.coerceAtLeast(0L))
    }

    fun clear(id: String) { entries.remove(id) }

    /** Live byte count for [item], never behind its persisted checkpoint. */
    fun bytesFor(item: DownloadItem): Long =
        entries[item.id]?.takeIf { item.state == "DOWNLOADING" }
            ?.let { maxOf(it.bytes, item.bytes) } ?: item.bytes

    /**
     * Returns [items] with live progress applied to downloading rows. Only
     * those rows are copied; the shared cached queue rows are never mutated.
     */
    fun overlay(items: List<DownloadItem>): List<DownloadItem> {
        if (entries.isEmpty()) return items
        return items.map { item ->
            val entry = entries[item.id]?.takeIf { item.state == "DOWNLOADING" }
                ?: return@map item
            if (entry.bytes <= item.bytes && entry.speed == item.json.optLong("speed")) item
            else DownloadItem(JSONObject(item.json.toString())
                .put("bytes", maxOf(entry.bytes, item.bytes)).put("speed", entry.speed))
        }
    }
}

private val downloadFileIdPattern = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")

class DownloadStore internal constructor(context: Context, private val secretCodec: DownloadSecretCodec) {
    constructor(context: Context) : this(context, DownloadSecrets)

    private val context = context.applicationContext
    private fun readQueueRow(id: String, encoded: String): JSONObject? = try {
        JSONObject(encoded).also { row ->
            if (row.optString("id") != id) row.put("id", id)
            if (downloadFileIdPattern.matches(id)) {
                val authority = "${context.packageName}.downloads"
                val uri = Uri.parse(row.optString("virtualUri"))
                if (uri.scheme != "content" || uri.authority != authority ||
                    uri.pathSegments.size != 2 || uri.pathSegments.firstOrNull() != id) {
                    // Reconstruct only our own synthetic route, never the published file URI.
                    val label = row.optString("name").take(200).ifBlank { "arquivo" }
                    row.put("virtualUri", Uri.Builder().scheme("content").authority(authority)
                        .appendPath(id).appendPath(label).build().toString())
                }
            }
        }
    } catch (_: org.json.JSONException) {
        null
    }

    private val db = ReiVexDownloadsDatabase.shared(this.context)
    private val queueGroups = DownloadQueueGroups(context)
    val directory: File get() = File(context.filesDir, "native-downloads").apply { mkdirs() }
    fun partial(id: String): File {
        require(id.matches(Regex("[a-f0-9-]{36}")))
        return File(directory, "$id.part")
    }
    suspend fun ready() = withContext(Dispatchers.IO) {
        db.read { Unit }
    }
    internal val queueChanges get() = db.changes

    fun all(): List<DownloadItem> = queueRead().items
    internal fun allDownloadIds(): Set<String> = db.read { connection ->
        connection.rawQuery("SELECT id FROM native_downloads", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
    }

    internal fun queueRead(): DownloadQueueRead {
        val now = System.currentTimeMillis()
        val commitsBefore = db.changes.value
        cachedQueue?.takeIf {
            it.db === db && it.commits == commitsBefore && now < it.validUntilMillis
        }?.let { return it.read }
        val expiredIds = mutableListOf<String>()
        var unreadableRows = 0
        var nextHiddenExpiry = Long.MAX_VALUE
        val visible = db.read { connection ->
            connection.rawQuery("SELECT id,data FROM native_downloads ORDER BY rowid DESC", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0)
                        val data = readQueueRow(id, cursor.getString(1))
                        if (data == null) {
                            unreadableRows++
                            continue
                        }
                        if (data.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY)) {
                            val expires = data.optLong(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY)
                            if (expires <= now) expiredIds += id
                            else if (expires < nextHiddenExpiry) nextHiddenExpiry = expires
                        } else add(DownloadItem(data))
                    }
                }
            }
        }
        if (expiredIds.isNotEmpty()) db.transaction { connection ->
            expiredIds.forEach { id ->
                val stillExpired = connection.rawQuery(
                    "SELECT data FROM native_downloads WHERE id=?", arrayOf(id),
                ).use { cursor ->
                    cursor.moveToFirst() && (readQueueRow(id, cursor.getString(0))?.let { data ->
                        data.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) &&
                            data.optLong(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY) <= now
                    } == true)
                }
                if (stillExpired) connection.delete("native_downloads", "id=?", arrayOf(id))
            }
        }
        val read = DownloadQueueRead(visible, unreadableRows)
        // Cache only a scan that no write raced with (our own expiry deletion
        // also bumps the counter); the next read then caches a clean scan.
        if (db.changes.value == commitsBefore) {
            cachedQueue = CachedQueue(db, commitsBefore, nextHiddenExpiry, read)
        }
        return read
    }
    fun get(id: String): DownloadItem? = db.read { connection ->
        connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(id)).use {
            if (it.moveToFirst()) readQueueRow(id, it.getString(0))?.let(::DownloadItem)
                ?.takeUnless { item -> item.json.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) }
            else null
        }
    }
    internal fun latestCompletedRecordUndo(
        scopeProfileId: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): CompletedDownloadRecordUndo? {
        if (scopeProfileId != DEFAULT_BROWSER_PROFILE_ID && !isProfileId(scopeProfileId)) return null
        return db.read { connection ->
            connection.rawQuery("SELECT id,data FROM native_downloads ORDER BY rowid DESC", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val data = readQueueRow(cursor.getString(0), cursor.getString(1)) ?: continue
                    if (!data.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) ||
                        data.optString(CompletedDownloadRecordUndoPolicy.SCOPE_KEY) != scopeProfileId ||
                        data.optLong(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY) <= nowMillis ||
                        data.optString("state") != "COMPLETE" || data.optString("output").isBlank() ||
                        data.optString(CompletedDownloadRecordUndoPolicy.TOKEN_KEY).isBlank()) continue
                    val item = DownloadItem(data)
                    val binding = runCatching { sessionBinding(item) }.getOrNull() ?: continue
                    return@use CompletedDownloadRecordUndo(
                        id = item.id,
                        token = data.optString(CompletedDownloadRecordUndoPolicy.TOKEN_KEY),
                        scopeProfileId = scopeProfileId,
                        recordProfileId = binding.workspaceId,
                        generation = item.generation,
                        output = item.output,
                        signature = data.optString("signature"),
                        secretFingerprint = digest(data.optString("secret").toByteArray(Charsets.UTF_8)),
                        expiresAtMillis = data.optLong(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY),
                    )
                }
                null
            }
        }
    }
    fun mutate(id: String, change: (JSONObject) -> Unit): DownloadItem =
        mutateRow(id, engineResult = false, change)

    /** Called only by the guarded transfer-failure commit; WAITING and other non-results never alert. */
    internal fun commitTransferFailure(id: String, change: (JSONObject) -> Unit): DownloadItem =
        mutateRow(id, engineResult = true, change)

    private fun mutateRow(id: String, engineResult: Boolean, change: (JSONObject) -> Unit): DownloadItem {
        var oldState = ""
        val item = db.transaction { connection ->
            val data = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(id)).use {
                check(it.moveToFirst()) { "Download não encontrado" }
                checkNotNull(readQueueRow(id, it.getString(0))) { "O registro está ilegível e foi preservado." }
            }
            check(!data.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY)) { "Este registro está temporariamente removido do histórico." }
            oldState = data.optString("state", "QUEUED")
            val previousSignature = data.optString("signature")
            val previousNotice = terminalNoticeSlot(data.opt(TERMINAL_NOTICE))
            change(data)
            data.updateTerminalNotice(previousNotice, oldState, engineResult)
            connection.update("native_downloads", ContentValues().apply {
                put("data", data.toString())
                if (data.optString("signature") != previousSignature) put("signature", queueSignature(data))
            }, "id=?", arrayOf(id))
            DownloadItem(data)
        }
        if (oldState != item.state) {
            val title = when (item.state) {
                "DOWNLOADING" -> "Download iniciado"
                "CANCELLED" -> "Download cancelado"
                "PAUSED", "WAITING" -> "Download interrompido"
                "ERROR", "CORRUPT" -> "Falha de download"
                else -> null
            }
            if (title != null) LocalActivityLog.record(context, ActivityKind.DOWNLOAD, title)
        }
        return item
    }
    internal suspend fun enqueue(url: String, name: String, destination: String, expectedHash: String, hashType: String,
        headers: Map<String, String>, automaticName: Boolean = false,
        playerCapture: JSONObject? = null, hlsHint: Boolean = false,
        detectedSize: Long? = null, detectedExact: Boolean = false,
        initialQueueStart: Long = 0L, initialHighPriority: Boolean = false,
        preserveExisting: Boolean = false, initialPaused: Boolean = false,
        initialQueueGroupId: String? = null,
        beforePackageInsert: (suspend () -> Unit)? = null,
        recordQueueActivity: Boolean = true,
        sessionWorkspaceId: String? = null,
        metalinkSources: MetalinkSourceSelection? = null,
        pausedCopy: DownloadCopySettings? = null,
        webDavScope: String? = null,
        externalInitialGet: Boolean = false,
        externalSessionIsolated: Boolean = externalInitialGet,
        externalHeaderReview: Boolean = false,
        // Variant chosen in the selector when [url] is its HLS master with
        // separate audio. Stored only in the encrypted payload (signed URL).
        hlsPreferredVariantUrl: String? = null,
        // Master playlist this HLS variant came from, when known. Stored
        // only in the encrypted payload (signed URL); lets a deterministic
        // segment failure fall back to a lower variant of the same master.
        hlsMasterUrl: String? = null,
    ): DownloadItem = withContext(Dispatchers.IO) {
        ready()
        val workspaceId = sessionWorkspaceId ?: DEFAULT_BROWSER_PROFILE_ID
        val browserProfileBound = sessionWorkspaceId != null
        validateDownloadWorkspace(context, workspaceId, browserProfileBound)
        val validatedUrl = DownloadHttp.validateUrl(url)
        if (webDavScope != null) {
            require(webDavScope.matches(Regex("[a-f0-9-]{36}")) &&
                validatedUrl.scheme == "https" && validatedUrl.rawQuery == null && validatedUrl.rawFragment == null &&
                sessionWorkspaceId == null && metalinkSources == null && playerCapture == null &&
                !hlsHint && pausedCopy == null && headers.all { (key, value) ->
                    key == "Authorization" && value.startsWith("Basic ")
                }) { "O arquivo não foi validado para a sessão WebDAV." }
        }
        require(url.length<=16384) { "O link é longo demais" }
        if (hlsPreferredVariantUrl != null) {
            require(hlsHint && hlsPreferredVariantUrl.length in 8..16384 &&
                hlsPreferredVariantUrl != url) { "A qualidade HLS escolhida não é válida." }
            DownloadHttp.validateUrl(hlsPreferredVariantUrl)
        }
        if (hlsMasterUrl != null) {
            require(hlsHint && hlsMasterUrl.length in 8..16384 &&
                hlsMasterUrl != url) { "A origem HLS escolhida não é válida." }
            DownloadHttp.validateUrl(hlsMasterUrl)
        }
        require(initialQueueStart >= 0L) { "Horário de início inválido" }
        require(headers.values.all { it.length<=16384 && it.none { c -> c=='\r' || c=='\n' } }) { "Cabeçalho de autenticação inválido" }
        require(name.isNotBlank() && name.length <= 200 && name !in setOf(".", "..") && name.none { it == '/' || it == '\\' || it.code < 32 }) { "Nome de arquivo inválido" }
        require(hashType in downloadReferenceHashChoices)
        val hash = expectedHash.trim().lowercase()
        require(hash.isEmpty() || normalizeExpectedDownloadDigest(hash, hashType) != null) { "Hash de referência inválido" }
        if(playerCapture!=null)require(PlayerMediaCandidate.parse(playerCapture)?.url==url.trim()) {"Não foi possível confirmar o player principal"}
        val confirmedSources = metalinkSources?.urls.orEmpty().distinct()
        if (confirmedSources.isNotEmpty()) {
            require(confirmedSources.first() == url && confirmedSources.size <= MetalinkMirrorPolicy.MAX_SOURCES &&
                confirmedSources.sumOf { it.length } <= 128 * 1024) { "As fontes deste manifesto não são válidas." }
            confirmedSources.forEach { source ->
                require(source.length <= 16384)
                DownloadHttp.validateUrl(source)
            }
            require(sessionWorkspaceId == null && headers.isEmpty() && playerCapture == null && !hlsHint &&
                strongMetalinkHash(hashType) && hash.isNotEmpty()) { "O manifesto exige SHA-256 ou SHA-512 e não aceita credenciais da sessão." }
        }
        require(pausedCopy == null || (initialPaused && !automaticName && headers.isEmpty() &&
            playerCapture == null && !hlsHint && sessionWorkspaceId == null && confirmedSources.isEmpty() &&
            initialQueueGroupId == null))
        require(beforePackageInsert == null || initialQueueGroupId != null)
        val id = UUID.randomUUID().toString()
        val effectiveName = if (pausedCopy != null) downloadCopyFilename(name, id)
        else if (detectedExact && SmartDownloadClipboard(context).renamesDistinctFiles()) {
            val names = all().filter { it.state != "CANCELLED" && it.json.optString("destination") == destination }
                .map { item -> item.name to item.bytes.takeIf { item.state == "COMPLETE" && it > 0 } }
            smartDistinctFilename(name, detectedSize, names)
        } else name
        val storedHeaders = downloadHeadersForStorage(headers, browserProfileBound)
        val payload = JSONObject().put("url", url).put("headers", JSONObject(storedHeaders))
            .put("workspaceId", workspaceId).put("browserProfileBound", browserProfileBound)
        if (externalSessionIsolated && !browserProfileBound) payload.put(DOWNLOAD_EXTERNAL_SESSION_ISOLATED, true)
        hlsPreferredVariantUrl?.let { payload.put("hlsPreferredVariantUrl", it) }
        hlsMasterUrl?.let { payload.put("hlsMasterUrl", it) }
        if (confirmedSources.isNotEmpty()) payload.put("metalinkSources", org.json.JSONArray(confirmedSources))
        metalinkSources?.pieces?.takeIf { confirmedSources.size > 1 && detectedSize == it.size }
            ?.let { payload.put(METALINK_PIECES, it.toJson()) }
        webDavScope?.let { payload.put(DOWNLOAD_WEBDAV_SCOPE, it) }
        val signature = if (webDavScope == null) downloadSourceSignature(url, workspaceId, browserProfileBound)
            else digest(("webdav" + '\u0000' + webDavScope + '\u0000' + url).toByteArray())
        val data = JSONObject().put("id", id).put("name", effectiveName).put("state", if (initialPaused) "PAUSED" else "QUEUED").put("bytes", 0)
            .put("total", -1).put("generation", 0).put("destination", destination).put("expectedHash", hash)
            .put("hashType", hashType).put("secret", secretCodec.encrypt(payload.toString())).put("signature", signature)
            .put("created", System.currentTimeMillis()).put("automaticName",automaticName && effectiveName == name)
            .put("hls",hlsHint)
            // Domain-only diagnostics. The URL path, query and tokens stay
            // encrypted with the download request and are never logged here.
            .put("sourceHost",DownloadHttp.validateUrl(url).host.orEmpty().take(255))
            .put("virtualUri", "content://${context.packageName}.downloads/$id/${Uri.encode(effectiveName)}")
            .put("mime", MimeTypeMap.getSingleton().getMimeTypeFromExtension(effectiveName.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream")
        if (webDavScope != null) data.put(DOWNLOAD_WEBDAV_SOURCE, true)
        if (externalInitialGet) data.put(DOWNLOAD_EXTERNAL_INITIAL_GET, true)
        if (externalHeaderReview && !browserProfileBound && webDavScope == null && confirmedSources.isEmpty())
            data.put(EXTERNAL_HTTP_HANDOFF, true)
        // Batch placement must be written with the row, before a running worker
        // can claim it. A link already in the store retains its own settings.
        val placement = ReiVexPreferences(context).getPreference(DOWNLOAD_NEW_QUEUE_PLACEMENT, "BOTTOM")
        if (placement == "TOP") {
            data.put(DOWNLOAD_QUEUE_ADDED_AT, downloadQueuePlacementAt(data.optLong("created"), placement))
        }
        val advancedPreferences = DownloadAdvancedPreferences(context)
        // Snapshot once: a preference change must not retarget an already queued stream.
        data.put(DOWNLOAD_STREAM_OUTPUT_FORMAT, advancedPreferences.streamOutputFormat.name)
        val startsAt = initialQueueStart.takeIf { it > 0L }
            ?: advancedPreferences.queueStart(System.currentTimeMillis())
        if (startsAt > 0L) data.put("earliestStart", startsAt)
        if (initialHighPriority) data.put("priority", 1)
        if (pausedCopy != null) {
            data.put(DOWNLOAD_EXPLICIT_COPY, true)
            if (pausedCopy.connections in downloadConnectionChoices) data.put(DOWNLOAD_ITEM_CONNECTIONS, pausedCopy.connections)
            if (pausedCopy.rateKiB > 0 && pausedCopy.rateKiB in downloadableItemRates) data.put(DOWNLOAD_ITEM_RATE, pausedCopy.rateKiB)
        }
        // Discovered size is display metadata only. Never use an HLS estimate
        // as the transfer's authoritative total or expected byte count.
        detectedSize?.takeIf { it>0L }?.let { size ->
            data.put("detectedSize",size).put("detectedSizeExact",detectedExact)
        }
        if(playerCapture!=null) {val evidence=JSONObject(playerCapture.toString());evidence.remove("url");evidence.remove("page");data.put("playerCapture",evidence)}
        // Sharing the same URL twice must reopen its existing job instead of
        // creating a duplicate file, restarting bytes, or throwing an error.
        // The decision and insertion are atomic in the same SQLite transaction.
        fun insertOrFind(): String? = db.transaction { connection ->
            val duplicate = if (pausedCopy == null) findExistingDownloadId(connection, signature) else null
            if(duplicate==null) {
                connection.insertOrThrow("native_downloads", null, ContentValues().apply {
                    put("id", id); put("data", data.toString()); put("signature", queueSignature(data))
                })
            }
            duplicate
        }
        beforePackageInsert?.invoke()
        val enqueueContext = currentCoroutineContext()
        val existingId = if (pausedCopy == null && initialQueueGroupId == null) insertOrFind() else queueGroups.withState { groups ->
            if (initialQueueGroupId != null) {
                enqueueContext.ensureActive()
                require(groups.any { it.id == initialQueueGroupId && it.held }) { "Pacote de downloads indisponível." }
                data.put(DOWNLOAD_QUEUE_GROUP_ID, initialQueueGroupId)
            }
            pausedCopy?.queueGroupId?.takeIf { groupId -> groups.any { it.id == groupId } }
                ?.let { data.put(DOWNLOAD_QUEUE_GROUP_ID, it) }
            insertOrFind()
        }
        if(existingId!=null) {
            if (initialQueueGroupId != null) throw DownloadPackageDuplicateException()
            // A fresh share can include refreshed headers for the same URL.
            // Wake a waiting/paused job, but never modify an actively writing
            // or already finished download. Keep resumable files and ETag.
            val earlier=get(existingId) ?: error("Download existente não encontrado")
            // A duplicate cannot safely turn an ordinary row into a Metalink task:
            // its verified digest, mirror list and piece map belong to one request.
            if (preserveExisting || confirmedSources.isNotEmpty()) return@withContext earlier
            withTransferMaintenanceLock(existingId) {
                if (get(existingId) == null) return@withTransferMaintenanceLock
                mutate(existingId) {
                    // A duplicate share can race the same worker-drain window as manual resume.
                    // The running worker marks itself active before claiming the row transaction.
                    if (it.optString("signature") != signature || DownloadEngine.isTransferActive(existingId) ||
                        it.optBoolean("transferCleanupPending") ||
                        it.optString("state") in setOf("COMPLETE", "CANCELLED", "CORRUPT", "ERROR")) {
                        return@mutate
                    }
                    val existingState = it.optString("state")
                    val replaceUnstartedExternal = externalSessionIsolated && !browserProfileBound &&
                        existingState == "QUEUED" && it.optLong("bytes") == 0L
                    val previousSessionIsolated = if (existingState in setOf("WAITING", "PAUSED") || replaceUnstartedExternal) {
                        // An ordinary share of the primary URL can find the same row. It
                        // must not replace the manifest payload, resume policy or mirrors.
                        if (it.has("metalinkMirrorIndex") || it.has("metalinkFallbackAttempts")) return@mutate
                        val original = try {
                            secret(DownloadItem(it))
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            return@mutate
                        }
                        if (original.has("metalinkSources") || original.has(METALINK_PIECES)) return@mutate
                        hasIsolatedDownloadSession(original, it.optBoolean(DOWNLOAD_EXTERNAL_INITIAL_GET))
                    } else false
                    if (externalHeaderReview && !browserProfileBound && webDavScope == null &&
                        confirmedSources.isEmpty() && it.optLong("bytes") == 0L &&
                        !it.has(SPARSE_HTTP_CHECKPOINT)) it.put(EXTERNAL_HTTP_HANDOFF, true)
                    // The sender's metadata may improve display size, not transfer totals.
                    val existing=it.optLong("detectedSize")
                    val isExact=it.optBoolean("detectedSizeExact")
                    if(detectedSize!=null && detectedSize>0L &&
                        (existing<=0L || (detectedExact && !isExact))) {
                        it.put("detectedSize",detectedSize)
                            .put("detectedSizeExact",detectedExact)
                    }
                    if (externalInitialGet && it.optLong("bytes") == 0L &&
                        existingState in setOf("QUEUED", "WAITING", "PAUSED")) {
                        // A new handoff upgrades previously queued, unstarted work without
                        // touching active writers, completed files, or partial data.
                        it.put(DOWNLOAD_EXTERNAL_INITIAL_GET, true)
                    }
                    if (existingState in setOf("WAITING", "PAUSED") || replaceUnstartedExternal) {
                        val deadline = serverRetryDeadline(it)
                        val updatedPayload = JSONObject(payload.toString())
                        if (previousSessionIsolated) updatedPayload.put(DOWNLOAD_EXTERNAL_SESSION_ISOLATED, true)
                        it.put("secret", secretCodec.encrypt(updatedPayload.toString()))
                        if (existingState != "QUEUED" && deadline <= System.currentTimeMillis()) {
                            it.put("state","QUEUED").put("nextAttempt",0)
                                .put("attempts",0).put("deterministicStreak",0).put("deterministicStreakMark","").put("message","").remove(DOWNLOAD_SERVER_RETRY_UNTIL)
                        }
                    }
                }
            }
            return@withContext get(existingId) ?: earlier
        }
        val created = get(id)!!
        if (recordQueueActivity) LocalActivityLog.record(context, ActivityKind.DOWNLOAD, "Download adicionado à fila")
        created
    }
    /** Export a non-mutating projection, never the raw database or encrypted session payload. */
    internal suspend fun portableQueueSnapshot(): PortableDownloadSnapshot = withContext(Dispatchers.IO) {
        var unreadable = 0
        val queueContext = currentCoroutineContext()
        val items = db.read { connection ->
            connection.rawQuery("SELECT id,data FROM native_downloads ORDER BY rowid DESC", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        queueContext.ensureActive()
                        val row = readQueueRow(cursor.getString(0), cursor.getString(1))
                        if (row == null) unreadable++
                        else if (!row.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY)) add(DownloadItem(row))
                        require(size + unreadable <= DownloadQueuePortable.MAX_TASKS) {
                            "A fila excede o limite de 1.000 registros deste backup."
                        }
                    }
                }
            }
        }
        var excluded = 0
        val tasks = items.mapNotNull { item ->
            currentCoroutineContext().ensureActive()
            val task = runCatching { DownloadQueuePortable.task(item, secret(item)) }.getOrNull()
            if (task == null) excluded++
            task
        }
        PortableDownloadSnapshot(tasks, excluded, unreadable)
    }

    /** All rows are validated/prepared before one transaction. Nothing starts or touches partial/output files. */
    internal suspend fun importPortableQueue(tasks: List<PortableDownloadTask>): PortableDownloadImportResult =
        withContext(Dispatchers.IO) {
            require(tasks.size <= DownloadQueuePortable.MAX_TASKS)
            tasks.forEach(DownloadQueuePortable::validate)
            val streamFormat = DownloadAdvancedPreferences(context).streamOutputFormat.name
            val prepared = tasks.map { task ->
                currentCoroutineContext().ensureActive()
                val id = UUID.randomUUID().toString()
                val payload = JSONObject().put("url", task.url).put("headers", JSONObject())
                    .put("workspaceId", DEFAULT_BROWSER_PROFILE_ID).put("browserProfileBound", false)
                val signature = downloadSourceSignature(task.url, DEFAULT_BROWSER_PROFILE_ID, false)
                val data = JSONObject().put("id", id).put("name", task.name).put("state", "PAUSED")
                    .put("bytes", 0).put("total", -1).put("generation", 0).put("destination", "")
                    .put("expectedHash", task.expectedHash).put("hashType", task.hashType)
                    .put("secret", secretCodec.encrypt(payload.toString())).put("signature", signature)
                    .put("created", System.currentTimeMillis()).put("automaticName", false).put("hls", false)
                    .put(DOWNLOAD_STREAM_OUTPUT_FORMAT, streamFormat)
                    .put("sourceHost", DownloadHttp.validateUrl(task.url).host.orEmpty().take(255))
                    .put("virtualUri", "content://${context.packageName}.downloads/$id/${Uri.encode(task.name)}")
                    .put("mime", MimeTypeMap.getSingleton().getMimeTypeFromExtension(task.name.substringAfterLast('.', "").lowercase())
                        ?: "application/octet-stream")
                if (task.connections != 0) data.put(DOWNLOAD_ITEM_CONNECTIONS, task.connections)
                if (task.rateKiB != 0) data.put(DOWNLOAD_ITEM_RATE, task.rateKiB)
                if (task.highPriority) data.put("priority", 1)
                data
            }
            val caller = currentCoroutineContext()
            db.transaction { connection ->
                var added = 0
                var duplicates = 0
                prepared.forEach { data ->
                    caller.ensureActive()
                    val alreadyPresent = connection.rawQuery(
                        "SELECT 1 FROM native_downloads WHERE signature=? LIMIT 1",
                        arrayOf(data.getString("signature")),
                    ).use { it.moveToFirst() }
                    if (alreadyPresent) duplicates++
                    else {
                        connection.insertOrThrow("native_downloads", null, ContentValues().apply {
                            put("id", data.getString("id")); put("data", data.toString()); put("signature", queueSignature(data))
                        })
                        added++
                    }
                }
                PortableDownloadImportResult(added, duplicates)
            }
        }

    internal suspend fun duplicatePaused(selection: DownloadItem): DownloadItem = withContext(Dispatchers.IO) {
        val original = get(selection.id) ?: throw IllegalArgumentException("A tarefa não está mais na fila.")
        require(original.generation == selection.generation &&
            original.json.optString("signature") == selection.json.optString("signature") &&
            original.json.optString("destination") == selection.json.optString("destination")) {
            "A tarefa mudou. Feche e confira os dados novamente."
        }
        require(serverRetryDeadline(original.json) <= System.currentTimeMillis()) {
            "Aguarde o prazo de nova tentativa informado pelo servidor."
        }
        val source = secret(original)
        val binding = downloadSessionBinding(source)
        val url = source.optString("url")
        require(downloadSourceMayBeCopied(original.json, source, binding.browserProfileBound, url)) {
            "Só é possível duplicar downloads HTTP diretos sem sessão, cabeçalhos ou parâmetros de acesso."
        }
        // Enqueue a clean record, without old URI, bytes, attempts, auth or media state.
        enqueue(url, original.name, original.json.optString("destination"), original.json.optString("expectedHash"),
            original.json.optString("hashType", "SHA-256"), emptyMap(),
            initialHighPriority = original.json.optInt("priority") > 0,
            initialPaused = true,
            pausedCopy = DownloadCopySettings(original.queueGroupId,
                original.json.optInt(DOWNLOAD_ITEM_CONNECTIONS), original.json.optInt(DOWNLOAD_ITEM_RATE)))
    }

    /** Indexed, read-only package advisory. It never decrypts a row or returns a task ID. */
    internal suspend fun existingPackageLinks(
        exactLinks: List<String>, workspaceId: String,
    ): Set<String> = withContext(Dispatchers.IO) {
        validateDownloadWorkspace(context, workspaceId, browserProfileBound = true)
        val plan = BrowserPackageDuplicateAdvisory.plan(exactLinks, workspaceId, ::downloadSourceSignature)
        if (plan.bySignature.isEmpty()) return@withContext emptySet()
        val matches = mutableSetOf<String>()
        val lookupContext = currentCoroutineContext()
        db.read { connection ->
            plan.bySignature.keys.chunked(BrowserPackageDuplicateAdvisory.LOOKUP_BATCH).forEach { batch ->
                lookupContext.ensureActive()
                val parameters = batch.joinToString(",") { "?" }
                connection.rawQuery(
                    "SELECT signature, data FROM native_downloads WHERE signature IN ($parameters) LIMIT 512",
                    batch.toTypedArray(),
                ).use { rows ->
                    while (rows.moveToNext()) {
                        lookupContext.ensureActive()
                        val hash = rows.getString(0)
                        if (hash in matches) continue
                        val record = JSONObject(rows.getString(1))
                        if (!record.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) &&
                            BrowserPackageDuplicateAdvisory.queueStateCanBeReused(record.optString("state"))
                        ) matches += hash
                    }
                }
            }
        }
        BrowserPackageDuplicateAdvisory.exactMatches(plan, matches)
    }

    internal fun existingForUrl(
        url: String,
        sessionWorkspaceId: String = DEFAULT_BROWSER_PROFILE_ID,
        browserProfileBound: Boolean = false,
    ): DownloadItem? {
        val signature = downloadSourceSignature(url, sessionWorkspaceId, browserProfileBound)
        val id = db.read { findExistingDownloadId(it, signature) } ?: return null
        return get(id)
    }
    fun profile(url: String): JSONObject = db.read { c ->
        c.rawQuery("SELECT secret FROM native_download_profiles WHERE id=?",arrayOf(digest(url.trim().toByteArray()))).use {
            if(it.moveToFirst()) JSONObject(secretCodec.decrypt(it.getString(0))) else JSONObject()
        }
    }
    fun saveProfile(url: String,data: JSONObject) {
        DownloadHttp.validateUrl(url)
        require(data.toString().length<65536)
        val hash=data.optString("hash").trim().lowercase()
        require(hash.isBlank() ||
            normalizeExpectedDownloadDigest(hash, data.optString("hashType", "SHA-256")) != null) { "Hash de referência inválido" }
        db.transaction { c -> c.insertWithOnConflict("native_download_profiles",null,ContentValues().apply {
            put("id",digest(url.trim().toByteArray())); put("secret",secretCodec.encrypt(data.toString()))
        },android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE) }
    }
    fun secret(item: DownloadItem): JSONObject = JSONObject(secretCodec.decrypt(item.json.getString("secret")))
    internal fun sessionBinding(item:DownloadItem):DownloadSessionBinding =
        downloadSessionBinding(secret(item), item.json.optBoolean(DOWNLOAD_EXTERNAL_INITIAL_GET))
    fun sessionWorkspaceId(item: DownloadItem): String = sessionBinding(item).workspaceId
    fun browserProfileBound(item: DownloadItem): Boolean = sessionBinding(item).browserProfileBound
    fun complete(id: String, output: Uri, finalBytes: Long = -1L) {
        val completedFolder = captureOwnedCompletedFolderFingerprint(context, output)
        db.transaction { connection ->
            val data = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(id)).use {
                check(it.moveToFirst()) { "Download não encontrado" }
                checkNotNull(readQueueRow(id, it.getString(0))) { "O registro está ilegível e foi preservado." }
            }
            check(data.optString("state")=="SAVING") { "O download não está na etapa de publicação" }
            val previousNotice = terminalNoticeSlot(data.opt(TERMINAL_NOTICE))
            data.put("state", "COMPLETE").put("output", output.toString()).put("message", "Concluído")
                .put("completedAtEpochMillis", System.currentTimeMillis())
                .put(QUEUE_SUMMARY_PROCESS, queueSummaryProcessToken)
                .put("name", DownloadItem(data).name)
            // PR #296: the exported MP4 can have a different byte length from its TS source.
            if (finalBytes > 0L) data.put("bytes", finalBytes).put("total", finalBytes)
            if (completedFolder != null) data.put(DOWNLOAD_COMPLETED_FOLDER_FINGERPRINT, completedFolder)
            data.updateTerminalNotice(previousNotice, "SAVING", engineResult = true)
            connection.update("native_downloads", ContentValues().apply { put("data", data.toString()) }, "id=?", arrayOf(id))

        }
        LocalActivityLog.record(context, ActivityKind.DOWNLOAD, "Download concluído")
    }
    internal data class ClaimedTerminalNotice(
        val item: DownloadItem,
        val alertAfterCommit: Boolean,
        val queueFinishedAfterCommit: Boolean = false,
        val currentProcessSuccessAfterCommit: Boolean = false,
    )

    /** At most one publisher claims a particular result, even across Android process restarts. */
    internal fun claimTerminalNotice(
        expected: DownloadTerminalReplayPolicy.Event, postingAllowed: Boolean, queueFinishedEnabledAtMillis: Long = 0L,
    ): ClaimedTerminalNotice? = db.transaction { connection ->
        val row = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(expected.taskId)).use {
            if (it.moveToFirst()) readQueueRow(expected.taskId, it.getString(0)) else null
        } ?: return@transaction null
        if (row.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY)) return@transaction null
        val item = DownloadItem(row)
        val claim = DownloadTerminalReplayPolicy.planConsumption(
            expected, item.id, item.state, terminalNoticeSlot(row.opt(TERMINAL_NOTICE)), postingAllowed,
        ) ?: return@transaction null
        row.storeTerminalNotice(claim.slotToCommit)
        val completedInThisProcess = row.remove(QUEUE_SUMMARY_PROCESS) == queueSummaryProcessToken
        check(connection.update("native_downloads", ContentValues(1).apply {
            put("data", row.toString())
        }, "id=?", arrayOf(expected.taskId)) == 1)
        val queueFinished = queueFinishedEnabledAtMillis > 0L &&
            expected.outcome == DownloadTerminalReplayPolicy.Outcome.SUCCESS &&
            row.optLong("completedAtEpochMillis") > queueFinishedEnabledAtMillis &&
            completedInThisProcess &&
            connection.rawQuery("SELECT data FROM native_downloads WHERE id<>? ORDER BY rowid DESC", arrayOf(expected.taskId))
                .use { remaining ->
                    while (remaining.moveToNext()) {
                        val candidate = try { JSONObject(remaining.getString(0)) }
                        catch (_: org.json.JSONException) { return@use false }
                        val state = candidate.optString("state")
                        if (httpStateBlocksCombinedCompletion(state)) return@use false
                        // Simultaneous completions share one summary: the last committed claim wins.
                        if (state == "COMPLETE" &&
                            candidate.optString(QUEUE_SUMMARY_PROCESS) == queueSummaryProcessToken &&
                            candidate.optLong("completedAtEpochMillis") > queueFinishedEnabledAtMillis &&
                            terminalNoticeSlot(candidate.opt(TERMINAL_NOTICE))?.pending == DownloadTerminalReplayPolicy.Outcome.SUCCESS &&
                            !candidate.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY)) return@use false
                    }
                    true
                }
        ClaimedTerminalNotice(item, claim.alertAfterCommit, queueFinished,
            completedInThisProcess && expected.outcome == DownloadTerminalReplayPolicy.Outcome.SUCCESS)
    }

    internal fun hasOutstandingForCombinedQueueNotice(): Boolean = db.read { connection ->
        connection.rawQuery("SELECT data FROM native_downloads", null).use { rows ->
            while (rows.moveToNext()) {
                val state = try { JSONObject(rows.getString(0)).optString("state") }
                    catch (_: org.json.JSONException) { return@use true }
                if (httpStateBlocksCombinedCompletion(state)) return@use true
            }
            false
        }
    }

    internal fun downloadQueues(): List<DownloadQueueGroup> = queueGroups.all()

    internal fun heldDownloadQueueIds(): Set<String> =
        downloadQueues().filter { it.held }.mapTo(mutableSetOf()) { it.id }

    internal fun createDownloadQueue(name: String, held: Boolean = false): DownloadQueueGroup = queueGroups.create(name, held)

    internal fun renameDownloadQueue(id: String, name: String) = queueGroups.rename(id, name)

    internal fun setDownloadQueueHeld(id: String, held: Boolean) = queueGroups.setHeld(id, held)
    internal fun setDownloadQueueScheduling(id: String, parallelLimit: Int, highPriority: Boolean, rateKiB: Int = 0) =
        queueGroups.updateScheduling(id, parallelLimit, highPriority, rateKiB)
    internal fun setDownloadQueueWindow(id: String, window: DownloadQueueWindow?) = queueGroups.setWindow(id, window)
    internal fun finishDownloadQueueWindow(id: String, window: DownloadQueueWindow) = queueGroups.finishWindow(id, window)


    internal fun createRegisteringPackageQueue(name: String): DownloadQueueGroup =
        queueGroups.create(name, held = true, registeringPackage = true)
    internal fun finishPackageQueueRegistration(id: String, release: Boolean): Boolean =
        queueGroups.finishPackageRegistration(id, release)
    internal fun abandonPackageQueueRegistration(id: String) = queueGroups.abandonPackageRegistration(id)

    internal fun removeEmptyHeldDownloadQueue(id: String) = queueGroups.removeEmptyHeld(id) {
        db.read { connection ->
            connection.rawQuery("SELECT data FROM native_downloads", null).use { cursor ->
                while (cursor.moveToNext()) {
                    if (JSONObject(cursor.getString(0)).downloadQueueGroupId() == id) return@read true
                }
                false
            }
        }
    }

    internal fun assignDownloadQueue(id: String, groupId: String) = queueGroups.withState { groups ->
        require(groups.any { it.id == groupId }) { "Fila não encontrada." }
        queueGroups.requireNotRegistering(groupId)
        mutate(id) {
            queueGroups.requireNotRegistering(it.downloadQueueGroupId())
            check(it.optString("state") !in setOf("DOWNLOADING", "VERIFYING", "SAVING")) {
                "Aguarde a transferência atual ou pause-a antes de mover."
            }
            it.put(DOWNLOAD_QUEUE_GROUP_ID, groupId)
        }
    }

    internal fun assignDownloadQueues(ids: Set<String>, groupId: String): Int = queueGroups.withState { groups ->
        require(ids.size in 1..MAX_QUEUE_BATCH_MOVE) { "Selecione de 1 a $MAX_QUEUE_BATCH_MOVE downloads." }
        require(groups.any { it.id == groupId }) { "A fila de destino foi removida." }
        queueGroups.requireNotRegistering(groupId)
        // The same lock also protects runner claims and package registration.
        // All moves succeed together, or no row changes.
        db.transaction { connection ->
            val rows = ids.map { id ->
                val row = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(id))
                    .use { cursor -> if (cursor.moveToFirst()) JSONObject(cursor.getString(0)) else null }
                require(row != null && canMoveDownloadInBatch(row.optString("state"))) {
                    "Algum download mudou de estado ou saiu da fila. Atualize a seleção e tente novamente."
                }
                queueGroups.requireNotRegistering(row.downloadQueueGroupId())
                id to row
            }
            rows.count { (id, row) ->
                if (row.downloadQueueGroupId() == groupId) return@count false
                row.put(DOWNLOAD_QUEUE_GROUP_ID, groupId)
                check(connection.update("native_downloads", ContentValues().apply {
                    put("data", row.toString())
                }, "id=?", arrayOf(id)) == 1)
                true
            }
        }
    }

    /** Edits existing inactive queue rows only; no file moves or worker state changes. */
    internal fun editQueuedDownloads(
        selection: List<DownloadBatchEditTarget>, edit: DownloadBatchEdit, now: Long = System.currentTimeMillis(),
    ): DownloadBatchEditResult {
        require(selection.size in 1..MAX_QUEUE_BATCH_MOVE && selection.map { it.id }.distinct().size == selection.size)
        require(edit.hasChanges)
        require(edit.rateKiB == null || edit.rateKiB in downloadableItemRates)
        require(edit.connections == null || edit.connections == 0 || edit.connections in downloadConnectionChoices)
        require(edit.earliestStart == null || isValidBatchStart(edit.earliestStart, now)) {
            "Escolha um horário futuro ou remova o agendamento."
        }
        require(edit.destination.isNullOrEmpty() || selectedDownloadTree(context, edit.destination) != null) {
            "A pasta selecionada não tem mais autorização."
        }

        return queueGroups.withState { groups ->
            val queueIds = groups.mapTo(hashSetOf()) { it.id }
            edit.queueId?.let { target ->
                require(target in queueIds) { "A fila de destino foi removida." }
                queueGroups.requireNotRegistering(target)
            }
            db.transaction { connection ->
                var changed = 0
                var unchanged = 0
                var rejected = 0
                for (target in selection) {
                    val row = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(target.id))
                        .use { if (it.moveToFirst()) readQueueRow(target.id, it.getString(0)) else null }
                    if (row == null || !target.matches(row) || !canMoveDownloadInBatch(target.state) ||
                        target.groupId !in queueIds || DownloadEngine.isTransferActive(target.id) ||
                        runCatching { queueGroups.requireNotRegistering(target.groupId) }.isFailure) {
                        rejected++
                        continue
                    }
                    if (edit.destination != null && row.optString("destination") != edit.destination &&
                        (!canBatchChangeDownloadFolder(row) ||
                            runCatching { partial(target.id).exists() }.getOrDefault(true))) {
                        rejected++
                        continue
                    }
                    if (applyDownloadBatchEdit(row, edit)) {
                        check(connection.update("native_downloads", ContentValues(1).apply { put("data", row.toString()) },
                            "id=?", arrayOf(target.id)) == 1)
                        changed++
                    } else unchanged++
                }
                DownloadBatchEditResult(changed, unchanged, rejected)
            }
        }
    }

    /** Same group and priority only; runner admission, retries and limits still take precedence. */
    internal fun reorderQueuedDownload(target: DownloadBatchEditTarget, move: DownloadQueueMove): Boolean =
        queueGroups.withState { groups ->
            require(groups.any { it.id == target.groupId }) { "Esta fila não existe mais." }
            queueGroups.requireNotRegistering(target.groupId)
            db.transaction { connection ->
                val source = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(target.id))
                    .use { if (it.moveToFirst()) readQueueRow(target.id, it.getString(0)) else null }
                require(source != null && target.matches(source) && canMoveDownloadInBatch(target.state) &&
                    !DownloadEngine.isTransferActive(target.id)) { "O download mudou. Atualize a fila e tente outra vez." }
                val priority = DownloadQueuePriority.fromRank(source.optInt("priority"))
                val sameTier = connection.rawQuery("SELECT id,data FROM native_downloads ORDER BY rowid DESC", null).use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            val id = cursor.getString(0)
                            val row = readQueueRow(id, cursor.getString(1)) ?: continue
                            if (row.downloadQueueGroupId() == target.groupId &&
                                DownloadQueuePriority.fromRank(row.optInt("priority")) == priority &&
                                canMoveDownloadInBatch(row.optString("state")) && !DownloadEngine.isTransferActive(id)) {
                                add(DownloadItem(row))
                            }
                        }
                    }
                }.sortedWith(downloadQueuePlacementOrder)
                val byId = sameTier.associateBy { it.id }
                val positions = sameTier.map {
                    it.id to DownloadQueueOrderSlot(it.json.optLong(DOWNLOAD_QUEUE_ADDED_AT, it.json.optLong("created")),
                        it.json.optLong(DOWNLOAD_QUEUE_MANUAL_TIE))
                }
                val edits = manuallyReorderDownloadSlots(positions, target.id, move)
                for (entry in edits) {
                    val row = byId.getValue(entry.id).json
                    row.put(DOWNLOAD_QUEUE_ADDED_AT, entry.slot.addedAt).put(DOWNLOAD_QUEUE_MANUAL_TIE, entry.slot.tie)
                    check(connection.update("native_downloads", ContentValues(1).apply { put("data", row.toString()) },
                        "id=?", arrayOf(entry.id)) == 1)
                }
                edits.isNotEmpty()
            }
        }

    internal fun deleteDownloadQueue(groupId: String) = queueGroups.delete(groupId) {
        db.transaction { connection ->
            val members = connection.rawQuery("SELECT id, data FROM native_downloads", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val data = JSONObject(cursor.getString(1))
                        if (data.downloadQueueGroupId() == groupId) add(cursor.getString(0) to data)
                    }
                }
            }
            for ((id, data) in members) {
                // Keep the record, partial file, user pause and retry/schedule intact.
                data.put(DOWNLOAD_QUEUE_GROUP_ID, DEFAULT_DOWNLOAD_QUEUE_GROUP_ID)
                connection.update("native_downloads", ContentValues().apply {
                    put("data", data.toString())
                }, "id=?", arrayOf(id))
            }
        }
    }

    internal fun claimPending(
        id: String, now: Long, planned: DownloadQueueAdmission? = null, liveClock: (() -> Long)? = null,
        canAdmit: (JSONObject) -> Boolean = { true },
    ): DownloadItem? = queueGroups.withState { groups ->
        var claimed = false
        val item = mutate(id) {
            val groupId = it.downloadQueueGroupId()
            val group = groups.firstOrNull { group -> group.id == groupId }
            val planStillValid = planned == null || (planned.id == id && planned.groupId == groupId &&
                ((group?.parallelLimit ?: 0) == 0 || planned.activeBefore < checkNotNull(group).parallelLimit))
            val admittedAt = liveClock?.invoke() ?: now
            if (planStillValid && group.allowsQueueStart(admittedAt) && downloadQueueEligible(it, admittedAt) && canAdmit(it)) {
                it.put("state", "DOWNLOADING").put("message", "").put("speed", 0)
                it.remove(DOWNLOAD_PREFER_NEXT)
                val schedule = group?.window
                if (schedule?.configuredAt?.let { timestamp -> timestamp > 0L } == true) {
                    it.put(QUEUED_SCHEDULE_CONFIGURED_AT, checkNotNull(schedule).configuredAt)
                } else it.remove(QUEUED_SCHEDULE_CONFIGURED_AT)
                if (schedule?.silencesNotifications(admittedAt) == true) it.put(QUEUED_SCHEDULE_SILENT, true)
                else it.remove(QUEUED_SCHEDULE_SILENT)
                claimed = true
            }
        }
        item.takeIf { claimed }
    }.also { if (it != null) CombinedDownloadCompletionNotice.noteDownloadStarted() }

    /** Startup-only, before starting any transfer under DownloadEngine's runner lock. */
    internal fun recoverInterruptedTransfer(snapshot: DownloadItem): Boolean {
        val expectedState = snapshot.state
        if (expectedState !in interruptedTransferStates) return false
        return withTransferMaintenanceLock(snapshot.id) {
            db.transaction { connection ->
                val row = connection.rawQuery(
                    "SELECT data FROM native_downloads WHERE id=?", arrayOf(snapshot.id),
                ).use { cursor ->
                    if (cursor.moveToFirst()) JSONObject(cursor.getString(0)) else null
                } ?: return@transaction false
                // The UI may have paused or changed this task since the runner listed it.
                // Recheck inside the transaction, and leave rejected rows completely intact.
                if (row.optString("state") != expectedState ||
                    row.opt("generation") != snapshot.json.opt("generation") ||
                    row.opt("signature") != snapshot.json.opt("signature") ||
                    row.optBoolean("transferCleanupPending") ||
                    row.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY)
                ) return@transaction false

                val previousNotice = terminalNoticeSlot(row.opt(TERMINAL_NOTICE))
                row.put("state", "QUEUED").put("speed", 0)
                row.updateTerminalNotice(previousNotice, expectedState, engineResult = false)
                check(connection.update("native_downloads", ContentValues(1).apply {
                    put("data", row.toString())
                }, "id=?", arrayOf(snapshot.id)) == 1)
                true
            }
        }
    }

    fun setQueueEarliestStart(id: String, start: Long) {
        mutate(id) {
            require(it.optString("state") in setOf("QUEUED", "WAITING", "PAUSED")) { "O download já saiu da fila" }
            it.put("earliestStart", start.coerceAtLeast(0L))
        }
    }

    fun setQueuePriority(id: String, high: Boolean) =
        setQueuePriority(id, if (high) DownloadQueuePriority.HIGH else DownloadQueuePriority.STANDARD)

    internal fun setQueuePriority(id: String, priority: DownloadQueuePriority) {
        mutate(id) {
            require(it.optString("state") in editableItemRateStates || it.optString("state") == "DOWNLOADING") {
                "O download já saiu da fila"
            }
            it.put("priority", priority.rank)
        }
    }

    /** Reorders eligible work once. Does not clear pause, retry, schedule, or resource gates. */
    fun preferNextEligibleDownload(id: String) {
        mutate(id) {
            require(it.optString("state") in setOf("QUEUED", "WAITING")) {
                "Somente uma transferência aguardando pode ser priorizada."
            }
            it.put(DOWNLOAD_PREFER_NEXT, true)
        }
    }

    internal fun setIndividualRate(id: String, rateKiB: Int) {
        require(rateKiB in downloadableItemRates)
        mutate(id) {
            require(it.optString("state") in editableItemRateStates || it.optString("state") == "DOWNLOADING") { "O download já saiu da fila" }
            if (rateKiB == 0) it.remove(DOWNLOAD_ITEM_RATE) else it.put(DOWNLOAD_ITEM_RATE, rateKiB)
        }
    }

    internal fun setIndividualConnections(id: String, connections: Int) {
        require(connections == 0 || connections in downloadConnectionChoices)
        mutate(id) {
            require(it.optString("state") in editableItemRateStates || it.optString("state") == "DOWNLOADING") { "O download já saiu da fila" }
            if (connections == 0) it.remove(DOWNLOAD_ITEM_CONNECTIONS)
            else it.put(DOWNLOAD_ITEM_CONNECTIONS, connections)
        }
    }

    private fun checkServerRetryDeadline(row: JSONObject) {
        if (serverRetryDeadline(row) > System.currentTimeMillis()) throw DownloadRetryWait()
    }

    fun control(id: String, action: String) = withTransferMaintenanceLock(id) { controlLocked(id, action) }

    internal fun pauseReviewedHostTransfer(queueId: String, target: TransferHostPauseTarget): Boolean =
        withTransferMaintenanceLock(target.id) {
            if (get(target.id) == null) false
            else pauseLocked(target.id) { TransferHostPausePolicy.stillMatches(it, queueId, target) }
        }

    private fun pauseLocked(id: String, scopeMatches: (JSONObject) -> Boolean = { true }): Boolean {
        var changed = false
        mutate(id) { row ->
            if (TransferQueueAction.PAUSE.accepts(row.optString("state")) && scopeMatches(row)) {
                row.put("state", "PAUSED")
                changed = true
            }
        }
        return changed
    }

    private fun controlLocked(id: String, action: String) {
        val before=get(id) ?: return
        if(before.state=="SAVING") throw IllegalStateException("Aguarde o salvamento final")
        when(action) {
            "pause" -> pauseLocked(id)
            "resume" -> {
                mutate(id) {
                    if(it.optString("state") in setOf("PAUSED", "ERROR", "WAITING")) {
                        check(!it.optBoolean("transferCleanupPending")) { "Aguarde a limpeza antes de retomar." }
                        checkServerRetryDeadline(it)
                        // Pause commits the row before the worker has finished using the partial file.
                        // Check here, inside the row transaction and maintenance stripe: a worker
                        // marks itself active before its transactional claim, so a new claim can
                        // only use this queued state after the previous worker has drained.
                        check(!DownloadEngine.isTransferActive(id)) {
                            "Aguarde a transferência anterior encerrar antes de retomar."
                        }
                        it.put("state", "QUEUED").put("attempts", 0).put("deterministicStreak",0).put("deterministicStreakMark","").put("nextAttempt", 0)
                            .remove(DOWNLOAD_SERVER_RETRY_UNTIL)
                    }
                }
            }
            "cancel" -> {
                var output=""
                val cancelled=mutate(id) {
                    if (markDownloadCancelled(it)) {
                        output=it.optString("output")
                    }
                }
                if(cancelled.state!="CANCELLED") return
                if(output.isNotBlank()) {
                    val removed=runCatching { val uri=Uri.parse(output)
                        if(uri.scheme=="file") File(uri.path!!).delete() else context.contentResolver.delete(uri,null,null)>0
                    }.getOrDefault(false)
                    mutate(id) { if(removed) it.put("output","") else it.put("message","Autorize novamente a pasta para remover o arquivo temporário.") }
                }
                if (DownloadEngine.isTransferActive(id)) {
                    mutate(id) {
                        if (it.optString("state") == "CANCELLED")
                            it.put("message", "Transferência cancelada; o arquivo parcial será limpo quando o worker liberar o acesso.")
                    }
                } else {
                    cleanupCancelledTransferLocked(id)
                }
            }
            "restart" -> {
                require(before.state !in setOf("DOWNLOADING","SAVING","VERIFYING","COMPLETE"))
                check(!DownloadEngine.isTransferActive(id)) {
                    "Aguarde o worker encerrar a pausa antes de reiniciar."
                }
                if (shouldRetryCancelledTransferCleanup(before.state,
                        before.json.optBoolean("transferCleanupPending"), active = false)) {
                    cleanupCancelledTransferLocked(id)
                }
                mutate(id) {
                    require(it.optString("state") in setOf("PAUSED","ERROR","CORRUPT","CANCELLED"))
                    check(!it.optBoolean("transferCleanupPending")) {
                        "O arquivo parcial ainda está na pasta. Autorize novamente a pasta antes de reiniciar."
                    }
                    checkServerRetryDeadline(it)
                    it.put("generation",it.optLong("generation")+1).put("restart",true).put("state","QUEUED").put("bytes",0).put("total",-1)
                        .put("attempts",0).put("deterministicStreak",0).put("deterministicStreakMark","").put("nextAttempt",0)
                    it.remove(DOWNLOAD_SERVER_RETRY_UNTIL)
                    it.remove("adaptiveStage")
                }
                File(directory, ".adaptive-$id").deleteRecursively()
            }
        }
    }
    fun updateSource(
        id: String, url: String, headers: Map<String,String>, hash: String, hashType: String, destination: String,
        newHlsHint: Boolean = false, selectedTask: DownloadItem? = null,
        sessionWorkspaceId: String? = null,
        hlsPreferredVariantUrl: String? = null,
    ) {
        val sourceHost = DownloadHttp.validateUrl(url).host.orEmpty().take(255)
        val item=get(id) ?: error("Download não encontrado")
        require(BrowserLinkRenewalPolicy.canReplace(item.state)) { "Pause o download antes de trocar o link." }
        require(hashType in downloadReferenceHashChoices)
        val normalized=hash.trim().lowercase()
        require(normalized.isBlank() || normalizeExpectedDownloadDigest(normalized, hashType) != null) { "Hash inválido" }
        require(url.length<=16384 && headers.values.all { it.length<=16384 && it.none { c -> c=='\r' || c=='\n' } }) { "Link ou cabeçalho inválido" }
        if (hlsPreferredVariantUrl != null) {
            require(newHlsHint && hlsPreferredVariantUrl.length in 8..16384 &&
                hlsPreferredVariantUrl != url) { "A qualidade HLS escolhida não é válida." }
            DownloadHttp.validateUrl(hlsPreferredVariantUrl)
        }
        val previousPayload = secret(item)
        require(!previousPayload.has(DOWNLOAD_WEBDAV_SCOPE)) {
            "Para trocar a origem ou as credenciais deste download, revise o arquivo novamente no WebDAV."
        }
        val previousUrl = previousPayload.optString("url").takeIf { it.isNotBlank() }
        val previousBinding = downloadSessionBinding(previousPayload, item.json.optBoolean(DOWNLOAD_EXTERNAL_INITIAL_GET))
        val previousWorkspaceId = previousBinding.workspaceId
        val previousProfileBound = previousBinding.browserProfileBound
        val workspaceId = sessionWorkspaceId ?: previousWorkspaceId
        val browserProfileBound = sessionWorkspaceId != null || previousProfileBound
        if (sessionWorkspaceId != null && sessionWorkspaceId != previousWorkspaceId)
            throw DownloadProfileMismatchException()
        validateDownloadWorkspace(context, workspaceId, browserProfileBound)
        val sourceChanged = previousUrl != url || previousWorkspaceId != workspaceId ||
            previousProfileBound != browserProfileBound ||
            (previousPayload.has("metalinkSources") && item.json.optInt("metalinkMirrorIndex") > 0)
        val newSignature = downloadSourceSignature(url, workspaceId, browserProfileBound)
        val storedHeaders=downloadHeadersForStorage(headers,browserProfileBound)
        val newPayload = JSONObject().put("url", url).put("headers", JSONObject(storedHeaders))
            .put("workspaceId", workspaceId).put("browserProfileBound", browserProfileBound)
        // A replaced source never inherits the old forced variant: only the
        // variant paired with this new master (when given) is stored.
        hlsPreferredVariantUrl?.let { newPayload.put("hlsPreferredVariantUrl", it) }
        if (previousBinding.externalSessionIsolated && !browserProfileBound)
            newPayload.put(DOWNLOAD_EXTERNAL_SESSION_ISOLATED, true)
        val encrypted = secretCodec.encrypt(newPayload.toString())
        var previousOutput=""
        var previousTransfer=""
        var destinationChanged=false
        mutate(id) {
            require(BrowserLinkRenewalPolicy.canReplace(it.optString("state"))) { "O download mudou de estado. Pause-o antes de trocar o link." }
            check(!it.optBoolean("transferCleanupPending")) {
                "Aguarde a tentativa de limpeza terminar antes de trocar o link."
            }
            require(selectedTask==null || (selectedTask.id==id && BrowserLinkRenewalPolicy.hasSameSourceAndGeneration(
                it.optString("signature"),it.optLong("generation"),
                selectedTask.json.optString("signature"),selectedTask.generation,
            ))) { "A tarefa mudou desde a seleção. Abra a lista e escolha novamente." }
            if(it.optString("destination")!=destination) {
                destinationChanged=true
                previousOutput=it.optString("output")
                previousTransfer=it.optString("transferUri")
                it.put("destination",destination).put("output","").remove("transferUri")
                it.put("restart",true).put("bytes",0).put("total",-1)
            }
            if(sourceChanged) {
                it.remove(EXTERNAL_HTTP_HANDOFF)
                val holdPrefix = !destinationChanged && !it.optBoolean("restart") &&
                    !previousPayload.has("metalinkSources") && !it.optBoolean("hls") &&
                    !it.optBoolean("adaptiveDash") && !it.has("playerCapture") && !newHlsHint &&
                    DownloadFileKind.extension(DownloadHttp.validateUrl(url).path.orEmpty()) !in setOf("m3u8", "mpd") &&
                    normalized == it.optString("expectedHash") &&
                    (normalized.isEmpty() || hashType == it.optString("hashType")) &&
                    canHoldRenewalPrefix(
                        previousUrl, url,
                        sameAuthorizedBrowserSession = previousProfileBound && browserProfileBound &&
                            previousWorkspaceId == workspaceId,
                        bytes = it.optLong("bytes"), total = it.optLong("total", -1),
                        validator = it.optString("validator"), resourceFingerprint = it.optString("rangeFallbackResource"),
                    )
                it.remove(DOWNLOAD_ADAPTIVE_CONNECTION_CAP)
                it.remove(DOWNLOAD_EXTERNAL_INITIAL_GET)
                it.remove(DOWNLOAD_LAST_DNS_STAGE)
                it.remove(EXTERNAL_TRANSFER_TRACE)
                it.remove("effectiveHost")
                if (holdPrefix) {
                    // Only the durable contiguous prefix is eligible. Session-specific sparse
                    // ranges and native playback authorization never migrate to a fresh URL.
                    it.remove("progressiveRanges")
                    it.remove(SPARSE_HTTP_CHECKPOINT)
                } else it.put("restart",true).put("bytes",0).put("total",-1).put("parallelDisabled",false)
                it.remove("hls");it.remove("adaptiveDash");it.remove("playerCapture");it.remove("captureApproved");it.remove("captureProbeStage")
                it.remove("adaptiveStage")
                // The editor probe described the old URL; never show it as
                // the byte count of an entirely different source.
                it.remove("detectedSize");it.remove("detectedSizeExact")
            }
            it.remove("metalinkMirrorIndex")
            it.remove("metalinkFallbackAttempts")
            it.remove(METALINK_RECHECK_PREFIX)
            if(newHlsHint) it.put("hls",true)
            val deadline = serverRetryDeadline(it).takeIf { at -> at > System.currentTimeMillis() } ?: 0L
            // Keep the domain-only diagnostic aligned with the current sealed source.
            it.put("sourceHost",sourceHost)
            it.put("secret",encrypted).put("signature",newSignature).put("expectedHash",normalized)
                .put("hashType",hashType).put("state","QUEUED").put("attempts",0).put("deterministicStreak",0).put("deterministicStreakMark","").put("nextAttempt",deadline)
                .put(DOWNLOAD_SERVER_RETRY_UNTIL,deadline)
            if (deadline == 0L) it.put("lastHttpStatus",-1)
        }
        if(previousOutput.isNotBlank()) runCatching {
            val uri=Uri.parse(previousOutput)
            if(uri.scheme=="file") java.io.File(uri.path!!).delete() else context.contentResolver.delete(uri,null,null)
        }
        if(previousTransfer.isNotBlank() && previousTransfer!=previousOutput) runCatching {
            context.contentResolver.delete(Uri.parse(previousTransfer),null,null)
        }
        if(destinationChanged) partial(id).delete()
        if(sourceChanged) File(directory, ".adaptive-$id").deleteRecursively()
    }
    internal fun cleanupCancelledTransfer(id: String) =
        withTransferMaintenanceLock(id) { cleanupCancelledTransferLocked(id) }

    private fun cleanupCancelledTransferLocked(id: String) {
        val item = get(id) ?: return
        if (item.state != "CANCELLED" || !item.json.optBoolean("transferCleanupPending")) return
        // Split HLS/DASH renditions are private staging files and must not
        // survive an explicit cancellation after the worker releases the task.
        File(directory, ".adaptive-$id").deleteRecursively()
        mutate(id) { if (it.optString("state") == "CANCELLED") it.remove("adaptiveStage") }
        val transfer = item.json.optString("transferUri").takeIf(String::isNotBlank)
        if (transfer == null) {
            mutate(id) { if (it.optString("state") == "CANCELLED") it.remove("transferCleanupPending") }
            return
        }
        val result = DownloadTransferFile(context, this, id).discardForCleanup(Uri.parse(transfer))
        mutate(id) {
            if (it.optString("state") != "CANCELLED" ||
                it.optString("transferUri") != transfer) return@mutate
            if (result.resolved) {
                it.remove("transferCleanupPending")
                it.remove("transferUri")
            } else {
                it.put("message", "O arquivo parcial ainda está na pasta. Autorize novamente a pasta para removê-lo.")
            }
        }
    }

    /** Automatic retention never calls forget(), opens a URI, or touches the file system. */
    internal fun pruneCompletedHistoryPage(cutoff: Long, afterRowId: Long): DownloadHistoryPrunePage =
        db.transaction { connection ->
            val candidates = ArrayList<String>(DownloadHistoryRetentionPolicy.PAGE_SIZE)
            var scanned = 0
            var lastRowId = afterRowId
            connection.rawQuery(
                "SELECT rowid,id,data FROM native_downloads WHERE rowid>? ORDER BY rowid LIMIT ?",
                arrayOf(afterRowId.toString(), DownloadHistoryRetentionPolicy.PAGE_SIZE.toString()),
            ).use { rows ->
                while (rows.moveToNext()) {
                    scanned++
                    lastRowId = rows.getLong(0)
                    val row = try {
                        JSONObject(rows.getString(2))
                    } catch (_: org.json.JSONException) {
                        continue
                    }
                    if (DownloadHistoryRetentionPolicy.isEligible(row, cutoff) &&
                        terminalNoticeSlot(row.opt(TERMINAL_NOTICE))?.let { it.pending == null } == true) {
                        candidates += rows.getString(1)
                    }
                }
            }
            val removed = candidates.filter { id ->
                !DownloadEngine.isTransferActive(id) &&
                    connection.delete("native_downloads", "id=?", arrayOf(id)) == 1
            }
            DownloadHistoryPrunePage(
                removedIds = removed,
                nextRowId = if (scanned == DownloadHistoryRetentionPolicy.PAGE_SIZE) lastRowId else 0L,
            )
        }

    fun forget(id: String) = withTransferMaintenanceLock(id) { forgetLocked(id) }

    /** Hide one completed row for a short undo window. Keep its file and encrypted payload unchanged. */
    internal fun hideCompletedRecord(
        item: DownloadItem,
        scopeProfileId: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): CompletedDownloadRecordUndo = withTransferMaintenanceLock(item.id) {
        require(item.state == "COMPLETE" && item.output.isNotBlank()) { "Somente downloads concluídos podem ser removidos temporariamente." }
        require(scopeProfileId == DEFAULT_BROWSER_PROFILE_ID || isProfileId(scopeProfileId)) { "Perfil de histórico inválido." }
        check(!item.json.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY)) { "Este registro já foi removido." }
        check(!DownloadEngine.isTransferActive(item.id)) { "Aguarde o worker liberar o download." }
        val rowBinding = sessionBinding(item)
        val secretFingerprint = digest(item.json.optString("secret").toByteArray(Charsets.UTF_8))
        val token = UUID.randomUUID().toString()
        val expiresAt = nowMillis + CompletedDownloadRecordUndoPolicy.WINDOW_MILLIS
        val signature = item.json.optString("signature")
        db.transaction { connection ->
            val data = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(item.id)).use {
                check(it.moveToFirst()) { "Download não encontrado" }; JSONObject(it.getString(0))
            }
            check(data.optString("state") == "COMPLETE" &&
                !data.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) &&
                data.optString("signature") == signature && data.optLong("generation") == item.generation &&
                data.optString("output") == item.output &&
                digest(data.optString("secret").toByteArray(Charsets.UTF_8)) == secretFingerprint) {
                "O download mudou; atualize a lista antes de removê-lo."
            }
            // An undo is a history operation, never a request to re-emit a completion.
            terminalNoticeSlot(data.opt(TERMINAL_NOTICE))?.let { data.storeTerminalNotice(it.copy(pending = null)) }
            data.put(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY, true)
                .put(CompletedDownloadRecordUndoPolicy.TOKEN_KEY, token)
                .put(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY, expiresAt)
                .put(CompletedDownloadRecordUndoPolicy.SCOPE_KEY, scopeProfileId)
            check(connection.update("native_downloads", ContentValues().apply {
                put("data", data.toString())
                putNull("signature")
            }, "id=?", arrayOf(item.id)) == 1)
        }
        LocalActivityLog.record(context, ActivityKind.DOWNLOAD, "Registro de download removido temporariamente")
        CompletedDownloadRecordUndo(
            id = item.id, token = token, scopeProfileId = scopeProfileId,
            recordProfileId = rowBinding.workspaceId, generation = item.generation,
            output = item.output, signature = signature, secretFingerprint = secretFingerprint,
            expiresAtMillis = expiresAt,
        )
    }

    /** Restore only the original completed row. Never enqueue, reopen, or touch its output file. */
    internal fun undoCompletedRecord(
        undo: CompletedDownloadRecordUndo,
        currentScopeProfileId: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): DownloadItem = withTransferMaintenanceLock(undo.id) {
        var restored: DownloadItem? = null
        db.transaction { connection ->
            val data = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(undo.id)).use {
                check(it.moveToFirst()) { "O registro não está mais disponível para desfazer." }
                JSONObject(it.getString(0))
            }
            val rowBinding = sessionBinding(DownloadItem(data))
            val duplicateSource = data.optString("signature").let { signature ->
                signature.isNotBlank() && findExistingDownloadId(connection, signature)?.let { it != undo.id } == true
            }
            val duplicateOutput = connection.rawQuery(
                "SELECT data FROM native_downloads WHERE id<>?", arrayOf(undo.id),
            ).use { cursor ->
                var found = false
                while (cursor.moveToNext() && !found) {
                    val other = JSONObject(cursor.getString(0))
                    found = !other.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY) &&
                        other.optString("output") == undo.output
                }
                found
            }
            check(CompletedDownloadRecordUndoPolicy.canRestore(
                state = data.optString("state"),
                hidden = data.optBoolean(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY),
                tokenMatches = data.optString(CompletedDownloadRecordUndoPolicy.TOKEN_KEY) == undo.token &&
                    data.optString(CompletedDownloadRecordUndoPolicy.SCOPE_KEY) == undo.scopeProfileId,
                generationMatches = data.optLong("generation") == undo.generation,
                outputMatches = data.optString("output") == undo.output,
                signatureMatches = data.optString("signature") == undo.signature &&
                    digest(data.optString("secret").toByteArray(Charsets.UTF_8)) == undo.secretFingerprint,
                recordProfileMatches = rowBinding.workspaceId == undo.recordProfileId,
                scopeProfileId = undo.scopeProfileId,
                currentScopeProfileId = currentScopeProfileId,
                expiresAtMillis = data.optLong(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY),
                nowMillis = nowMillis,
                duplicateRecordExists = duplicateSource || duplicateOutput,
            )) { "O histórico mudou, o prazo expirou ou o perfil atual é diferente; este registro não pode ser restaurado." }
            validateDownloadWorkspace(context, rowBinding.workspaceId, rowBinding.browserProfileBound)
            data.remove(CompletedDownloadRecordUndoPolicy.HIDDEN_KEY)
            data.remove(CompletedDownloadRecordUndoPolicy.TOKEN_KEY)
            data.remove(CompletedDownloadRecordUndoPolicy.EXPIRES_KEY)
            data.remove(CompletedDownloadRecordUndoPolicy.SCOPE_KEY)
            check(connection.update("native_downloads", ContentValues().apply {
                put("data", data.toString())
                val signature = queueSignature(data)
                if (signature == null) putNull("signature") else put("signature", signature)
            }, "id=?", arrayOf(undo.id)) == 1)
            restored = DownloadItem(data)
        }
        LocalActivityLog.record(context, ActivityKind.DOWNLOAD, "Registro de download restaurado")
        checkNotNull(restored)
    }

    private fun forgetLocked(id: String) {
        val item=get(id) ?: return
        require(item.state in setOf("COMPLETE", "CANCELLED", "ERROR", "CORRUPT"))
        require(item.state=="COMPLETE" || item.output.isBlank()) { "Conclua ou retome o salvamento antes de remover o registro" }
        check(!DownloadEngine.isTransferActive(id)) { "Aguarde o worker liberar o arquivo antes de remover o registro." }
        if (item.state != "COMPLETE") {
            val transfer = item.json.optString("transferUri").takeIf(String::isNotBlank)
            if (transfer != null) {
                mutate(id) {
                    check(it.optString("state") == item.state &&
                        it.optString("signature") == item.json.optString("signature") &&
                        it.optLong("generation") == item.generation) {
                        "A tarefa mudou; atualize a lista antes de remover o registro."
                    }
                    it.put("transferCleanupPending", true)
                }
                val result = DownloadTransferFile(context, this, id).discardForCleanup(Uri.parse(transfer))
                if (!result.resolved) {
                    mutate(id) {
                        if (it.optString("transferUri") == transfer) {
                            if (it.optString("state") != "CANCELLED") it.remove("transferCleanupPending")
                            it.put("message", "Não foi possível remover o arquivo parcial. Autorize novamente a pasta e tente remover o registro outra vez.")
                        }
                    }
                    throw IllegalStateException("O arquivo parcial ainda está na pasta; a permissão necessária pode ter sido revogada.")
                }
            }
        }
        db.transaction { connection ->
            val data = connection.rawQuery("SELECT data FROM native_downloads WHERE id=?", arrayOf(id)).use {
                check(it.moveToFirst()) { "Download não encontrado" }
                JSONObject(it.getString(0))
            }
            check(data.optString("state") == item.state &&
                data.optString("signature") == item.json.optString("signature") &&
                data.optLong("generation") == item.generation) {
                "A tarefa mudou; atualize a lista antes de remover o registro."
            }
            connection.delete("native_downloads","id=?",arrayOf(id))
        }
        partial(id).delete()
        File(directory, ".adaptive-$id").deleteRecursively()
        LocalActivityLog.record(context, ActivityKind.DOWNLOAD, "Registro de download removido")
    }
    companion object {
        // Process-wide queue snapshot cache. The database commit counter is
        // bumped by every transaction, so an unchanged counter (and no hidden
        // undo record reaching its expiry) proves the parsed rows are still
        // current; the scheduler/UI then reuse them instead of re-reading and
        // re-parsing the whole history every second. Cached rows are shared
        // and must be treated as read-only (all writes go through mutate()).
        private class CachedQueue(
            val db: ReiVexDownloadsDatabase,
            val commits: Long,
            val validUntilMillis: Long,
            val read: DownloadQueueRead,
        )
        @Volatile private var cachedQueue: CachedQueue? = null
        private val interruptedTransferStates = setOf("DOWNLOADING", "VERIFYING", "SAVING")
        private val transferMaintenanceLocks = Array(64) { Any() }
        private fun <T> withTransferMaintenanceLock(id: String, action: () -> T): T {
            val lock = transferMaintenanceLocks[(id.hashCode() and Int.MAX_VALUE) % transferMaintenanceLocks.size]
            return synchronized(lock) { action() }
        }
        fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/** Mark pending even before a worker has created and attached its destination URI. */
internal fun markDownloadCancelled(row: JSONObject): Boolean {
    if (row.optString("state") in setOf("SAVING", "COMPLETE")) return false
    row.put("state", "CANCELLED").put("speed", 0).put("transferCleanupPending", true)
    return true
}

/** Only the attempt that owns verification may publish a mismatch. */
internal fun markDownloadHashMismatch(row: JSONObject, generation: Long, signature: String): Boolean {
    if (row.optString("state") != "VERIFYING" || row.optLong("generation") != generation ||
        row.optString("signature") != signature
    ) return false
    row.put("state", "CORRUPT").put("speed", 0)
        .put("message", "O arquivo recebido não confere com o hash esperado. Reinicie o download para obter outra cópia.")
    return true
}

internal fun downloadSourceSignature(url: String, workspaceId: String, browserProfileBound: Boolean): String =
    if (workspaceId == DEFAULT_BROWSER_PROFILE_ID && !browserProfileBound)
        DownloadStore.digest(url.toByteArray())
    else DownloadStore.digest((url + "\u0000" + workspaceId).toByteArray())

/** Browser cookies are resolved from the encrypted profile reference per URL. */
internal fun downloadHeadersForStorage(
    headers: Map<String, String>,
    browserProfileBound: Boolean,
): Map<String, String> = if (!browserProfileBound) headers.toMap()
    else headers.filterKeys { !it.equals("Cookie", ignoreCase = true) }

private fun validateDownloadWorkspace(context: Context, workspaceId: String, browserProfileBound: Boolean) {
    if (workspaceId == DEFAULT_BROWSER_PROFILE_ID) return
    if (!browserProfileBound || !isProfileId(workspaceId) || BrowserProfileRepository(context).profile(workspaceId) == null)
        throw DownloadSessionUnavailableException()
}

internal interface DownloadSecretCodec {
    fun encrypt(text: String): String
    fun decrypt(text: String): String
}

/** Credential-bearing URLs and headers never appear in logs, WorkData or plaintext preferences. */
internal object DownloadSecrets : DownloadSecretCodec {
    @Synchronized private fun key(): SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val currentAlias = "reivex.downloads"
        (store.getKey(currentAlias,null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("reivex.downloads",KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    override fun encrypt(text: String): String {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE,key())
        return Base64.encodeToString(cipher.iv+cipher.doFinal(text.toByteArray(Charsets.UTF_8)),Base64.NO_WRAP)
    }
    override fun decrypt(text: String): String {
        val bytes=Base64.decode(text,Base64.NO_WRAP)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes.copyOfRange(0,12)))
        return String(cipher.doFinal(bytes.copyOfRange(12,bytes.size)),Charsets.UTF_8)
    }
}
