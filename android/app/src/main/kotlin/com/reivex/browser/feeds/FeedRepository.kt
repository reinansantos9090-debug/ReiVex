package com.reivex.browser.feeds

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.net.InetAddress
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

class FeedRepository private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val periodicScheduleMutex = Mutex()
    private var loaded = false
    private val mutableSources = MutableStateFlow<List<FeedSource>>(emptyList())
    private val mutableEntries = MutableStateFlow<List<FeedEntry>>(emptyList())
    val sources: StateFlow<List<FeedSource>> = mutableSources.asStateFlow()
    val inbox: StateFlow<List<FeedEntry>> = mutableEntries.asStateFlow()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false)
        .dns(PublicInternetDns)
        .build()

    suspend fun load() = withContext(Dispatchers.IO) { mutex.withLock { loadLocked() } }

    suspend fun addSource(title: String, rawUrl: String): FeedSource = withContext(Dispatchers.IO) {
        val safeUrl = validateFeedUrl(rawUrl)
        val name = title.trim().take(100).ifBlank { URI(safeUrl).host ?: "Feed" }
        mutex.withLock {
            loadLocked()
            require(mutableSources.value.none { it.url == safeUrl }) { "Essa fonte já foi adicionada." }
            require(mutableSources.value.size < MAX_FEED_SOURCES) { "Limite de $MAX_FEED_SOURCES fontes atingido." }
            FeedSource(title = name, url = safeUrl).also { source ->
                persist(sources = mutableSources.value + source)
            }
        }
    }

    suspend fun removeSource(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            persist(mutableSources.value.filterNot { it.id == id }, mutableEntries.value.filterNot { it.sourceId == id })
            prefs.edit().remove("rules_$id").apply()
        }
    }

    suspend fun setSourceEnabled(id: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            persist(mutableSources.value.map { if (it.id == id) it.copy(enabled = enabled) else it })
        }
    }

    suspend fun rules(sourceId: String): FeedRules = withContext(Dispatchers.IO) {
        load()
        decodeRules(prefs.getString("rules_$sourceId", null))
    }

    suspend fun saveRules(sourceId: String, rules: FeedRules) = withContext(Dispatchers.IO) {
        val normalized = rules.normalized()
        mutex.withLock {
            loadLocked()
            require(mutableSources.value.any { it.id == sourceId }) { "Fonte não encontrada." }
            prefs.edit().putString("rules_$sourceId", encodeRules(normalized).toString()).apply()
            val filtered = mutableEntries.value.filter { entry -> entry.sourceId != sourceId || normalized.accepts(entry) }
            persist(mutableSources.value, filtered)
        }
    }

    suspend fun setPeriodicSync(enabled: Boolean) = withContext(Dispatchers.IO) {
        periodicScheduleMutex.withLock {
            check(prefs.edit().putBoolean(KEY_PERIODIC, enabled).commit()) {
                "Não foi possível salvar a preferência de sincronização."
            }
            reconcilePeriodicSyncLocked()
        }
    }

    /** Restore or cancel the durable periodic work to match the persisted user choice. */
    suspend fun reconcilePeriodicSync() = withContext(Dispatchers.IO) {
        periodicScheduleMutex.withLock { reconcilePeriodicSyncLocked() }
    }

    private fun reconcilePeriodicSyncLocked() {
        if (!prefs.contains(KEY_PERIODIC)) return
        val manager = WorkManager.getInstance(context)
        val states = manager.getWorkInfosForUniqueWork(PERIODIC_WORK).get().map { it.state }
        val enabled = periodicSyncEnabled()
        if (!enabled && states.any { !it.isFinished }) {
            manager.cancelUniqueWork(PERIODIC_WORK).result.get()
        } else if (shouldSchedulePeriodicFeedWork(enabled, states)) {
            manager.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, periodicRequest())
                .result.get()
        }
    }

    private fun periodicRequest() =
        PeriodicWorkRequestBuilder<FeedSyncWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
            .build()

    fun periodicSyncEnabled(): Boolean = prefs.getBoolean(KEY_PERIODIC, false)

    suspend fun syncAll(): Int = withContext(Dispatchers.IO) {
        load()
        var added = 0
        var failures = 0
        mutableSources.value.filter { it.enabled }.forEach { source ->
            try { added += sync(source.id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failures++ }
        }
        if (failures > 0) throw IllegalArgumentException("$failures fonte(s) não responderam. As outras foram atualizadas.")
        added
    }

    suspend fun sync(sourceId: String): Int = withContext(Dispatchers.IO) {
        load()
        val source = mutableSources.value.firstOrNull { it.id == sourceId } ?: return@withContext 0
        if (!source.enabled) return@withContext 0
        val feedUrl = validateFeedUrl(source.url)
        val request = Request.Builder().url(feedUrl).header("Accept", "application/atom+xml, application/rss+xml, application/xml, text/xml;q=0.9, */*;q=0.1")
            .header("User-Agent", "ReiVex-FeedReader/1.0").get().build()
        val response = client.newCall(request).execute()
        val payload = response.use { r ->
            require(r.isSuccessful) { "O servidor respondeu HTTP ${r.code}. Redirecionamentos não são seguidos." }
            val body = requireNotNull(r.body) { "A resposta veio vazia." }
            require(body.contentLength() <= MAX_FEED_RESPONSE_BYTES || body.contentLength() == -1L) { "Feed excede 1 MiB." }
            val bytes = body.byteStream().use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    require(total <= MAX_FEED_RESPONSE_BYTES) { "Feed excede 1 MiB." }
                    output.write(buffer, 0, read)
                }
                output.toByteArray()
            }
            bytes
        }
        val parsed = FeedParser.parse(payload)
        mutex.withLock {
            loadLocked()
            val current = mutableSources.value.firstOrNull { it.id == sourceId && it.enabled } ?: return@withLock 0
            val rules = decodeRules(prefs.getString("rules_$sourceId", null))
            val existing = mutableEntries.value.mapTo(HashSet()) { it.id }
            val fresh = parsed.entries.mapNotNull { item ->
                val link = resolveHttpUrl(feedUrl, item.link)
                val enclosure = resolveHttpUrl(feedUrl, item.enclosureUrl)
                val id = sha256("${sourceId}\n${enclosure ?: link ?: item.title}")
                if (!existing.add(id)) return@mapNotNull null
                val entry = FeedEntry(id, sourceId, parsed.title ?: current.title, item.title, item.summary,
                    link, enclosure, item.enclosureMime, item.publishedAt)
                if (!rules.accepts(entry)) null else entry
            }
            if (fresh.isNotEmpty()) persist(mutableSources.value, (fresh + mutableEntries.value).take(MAX_FEED_ITEMS))
            fresh.size
        }
    }

    suspend fun markReviewed(id: String, reviewed: Boolean = true) = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadLocked()
            persist(mutableSources.value, mutableEntries.value.map { if (it.id == id) it.copy(reviewed = reviewed) else it })
        }
    }

    suspend fun clearInbox() = withContext(Dispatchers.IO) { mutex.withLock { loadLocked(); persist(mutableSources.value, emptyList()) } }

    private fun loadLocked() {
        if (loaded) return
        mutableSources.value = decodeSources(prefs.getString(KEY_SOURCES, null))
        mutableEntries.value = decodeEntries(prefs.getString(KEY_ENTRIES, null))
        loaded = true
    }

    private fun persist(sources: List<FeedSource>, entries: List<FeedEntry> = mutableEntries.value) {
        prefs.edit().putString(KEY_SOURCES, encodeSources(sources).toString()).putString(KEY_ENTRIES, encodeEntries(entries).toString()).apply()
        mutableSources.value = sources
        mutableEntries.value = entries
    }

    private fun encodeSources(items: List<FeedSource>) = JSONArray().also { array -> items.forEach { array.put(JSONObject().put("id",it.id).put("title",it.title).put("url",it.url).put("enabled",it.enabled).put("added",it.addedAt)) } }
    private fun encodeEntries(items: List<FeedEntry>) = JSONArray().also { array -> items.forEach { array.put(JSONObject().put("id",it.id).put("source",it.sourceId).put("sourceTitle",it.sourceTitle).put("title",it.title).put("summary",it.summary).put("link",it.link).put("enclosure",it.enclosureUrl).put("mime",it.enclosureMime).put("published",it.publishedAt).put("discovered",it.discoveredAt).put("reviewed",it.reviewed)) } }
    private fun decodeSources(raw: String?): List<FeedSource> = runCatching {
        val array = JSONArray(raw ?: "[]")
        (0 until array.length()).asSequence().mapNotNull { index ->
            val row = array.optJSONObject(index) ?: return@mapNotNull null
            runCatching {
                val id = row.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
                FeedSource(id, row.optString("title"), validateFeedUrl(row.optString("url")),
                    row.optBoolean("enabled", true), row.optLong("added"))
            }.getOrNull()
        }.take(MAX_FEED_SOURCES).toList()
    }.getOrDefault(emptyList())
    private fun decodeEntries(raw: String?) = runCatching { JSONArray(raw ?: "[]").let { arr -> (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { o -> FeedEntry(o.optString("id"),o.optString("source"),o.optString("sourceTitle"),o.optString("title"),o.optString("summary"),o.optString("link").ifBlank { null },o.optString("enclosure").ifBlank { null },o.optString("mime").ifBlank { null },o.optString("published").ifBlank { null },o.optLong("discovered"),o.optBoolean("reviewed")) } }.take(MAX_FEED_ITEMS) } }.getOrDefault(emptyList())

    companion object {
        private const val PREFS = "reivex_feed_reader_v1"
        private const val KEY_SOURCES = "sources"
        private const val KEY_ENTRIES = "entries"
        private const val KEY_PERIODIC = "periodic_sync"
        private const val PERIODIC_WORK = "reivex_feed_periodic_sync"
        @Volatile private var instance: FeedRepository? = null
        fun get(context: Context): FeedRepository = instance ?: synchronized(this) {
            instance ?: FeedRepository(context.applicationContext).also { instance = it }
        }
    }
}

data class FeedRules(val includeTerms: List<String> = emptyList(), val excludeTerms: List<String> = emptyList()) {
    fun normalized() = FeedRules(includeTerms.map(String::trim).filter(String::isNotBlank).distinctBy { it.lowercase(Locale.ROOT) }.take(20).map { it.take(80) },
        excludeTerms.map(String::trim).filter(String::isNotBlank).distinctBy { it.lowercase(Locale.ROOT) }.take(20).map { it.take(80) })
    fun accepts(entry: FeedEntry): Boolean {
        val haystack = "${entry.title} ${entry.summary}".lowercase(Locale.ROOT)
        return excludeTerms.none { it.isNotBlank() && haystack.contains(it.lowercase(Locale.ROOT)) } &&
            (includeTerms.isEmpty() || includeTerms.any { it.isNotBlank() && haystack.contains(it.lowercase(Locale.ROOT)) })
    }
}

internal fun shouldSchedulePeriodicFeedWork(enabled: Boolean, workStates: List<androidx.work.WorkInfo.State>): Boolean =
    enabled && workStates.none { it == androidx.work.WorkInfo.State.ENQUEUED ||
        it == androidx.work.WorkInfo.State.BLOCKED || it == androidx.work.WorkInfo.State.RUNNING }

internal fun validateFeedUrl(raw: String): String {
    val value = raw.trim()
    require(value.length in 1..2048) { "Endereço RSS/Atom vazio ou longo demais." }
    val uri = runCatching { URI(value) }.getOrElse { throw IllegalArgumentException("Informe um endereço RSS/Atom válido.") }
    require(uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) { "Só são aceitos endereços HTTP ou HTTPS." }
    require(uri.userInfo == null && uri.host != null && uri.host.length <= 253) { "O endereço contém host inválido ou credenciais." }
    val host = uri.host.lowercase(Locale.ROOT).trimEnd('.')
    require(host != "localhost" && !host.endsWith(".localhost") && !host.endsWith(".local") && !host.endsWith(".internal")) { "Endereços locais não são aceitos." }
    require(!host.matches(Regex("[0-9.]+")) && !host.contains(':')) { "Endereços IP diretos não são aceitos." }
    require(uri.port == -1 || uri.port in 1..65535) { "Porta inválida." }
    return uri.normalize().toASCIIString()
}

private object PublicInternetDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = Dns.SYSTEM.lookup(hostname)
        require(addresses.isNotEmpty() && addresses.all(::isPublicAddress)) { "O host da fonte resolve para um endereço de rede privada." }
        return addresses
    }
}

private fun isPublicAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return false
    val bytes = address.address.map { it.toInt() and 0xff }
    if (bytes.size == 16) {
        if ((bytes[0] and 0xfe) == 0xfc) return false // unique-local IPv6
        if (bytes.take(10).all { it == 0 } && bytes[10] == 0xff && bytes[11] == 0xff) {
            val a = bytes[12]; val b = bytes[13]
            if (a == 0 || a == 10 || a == 127 || a >= 224 || (a == 169 && b == 254) || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 100 && b in 64..127)) return false
        }
    }
    if (bytes.size == 4) {
        val a = bytes[0]; val b = bytes[1]
        if (a == 0 || a == 10 || a == 127 || a >= 224 || (a == 169 && b == 254) || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 100 && b in 64..127)) return false
    }
    return true
}

private fun resolveHttpUrl(base: String, value: String?): String? {
    if (value.isNullOrBlank()) return null
    return runCatching {
        val resolved = URI(base).resolve(value.trim()).normalize()
        validateFeedUrl(resolved.toString())
    }.getOrNull()
}

private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
private fun encodeRules(rules: FeedRules) = JSONObject().put("include", JSONArray(rules.includeTerms)).put("exclude", JSONArray(rules.excludeTerms))
private fun decodeRules(raw: String?): FeedRules = runCatching { JSONObject(raw ?: "{}").let { obj -> FeedRules((0 until obj.optJSONArray("include").let { it?.length() ?: 0 }).mapNotNull { obj.optJSONArray("include")?.optString(it) }, (0 until obj.optJSONArray("exclude").let { it?.length() ?: 0 }).mapNotNull { obj.optJSONArray("exclude")?.optString(it) }).normalized() } }.getOrDefault(FeedRules())

class FeedSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val repository = FeedRepository.get(applicationContext)
        if (!repository.periodicSyncEnabled()) return Result.success()
        return try { repository.syncAll(); Result.success() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (runAttemptCount < 2) Result.retry() else Result.success() }
    }
}
