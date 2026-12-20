package com.reivex.browser.downloads

import android.content.Context
import io.github.edsuns.adblockclient.AdBlockClient
import io.github.edsuns.adblockclient.ResourceType
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Fixed HTTPS subscriptions, last-good cache and an offline snapshot ship with the app. */
internal object BrowserFilterLists {
    private data class ListSource(val id:String,val url:String,val advanced:Boolean)
    private data class Loaded(val source:ListSource,val client:AdBlockClient,val fetchedAt:Long = 0L)
    internal data class UpdateState(
        val sourceStamps: List<Long> = emptyList(),
        val lastAttempt: Long? = null,
        val failedSources: Int = 0,
        val sourceCount: Int = 0,
        val compatibleOnly: Boolean = false,
    )
    private val lock=Any()
    private val updateLock=Mutex()
    @Volatile private var loaded:List<Loaded> = emptyList()
    @Volatile private var fallback:BrowserFallbackBlocker?=null
    @Volatile var diagnostic:String=""; private set
    @Volatile var status="Carregando filtros…"; private set
    private const val MAX_BYTES=12*1024*1024
    @Volatile private var updateGeneration = 0L
    private val mutableUpdates = MutableStateFlow(UpdateState())
    val updates = mutableUpdates.asStateFlow()

    private fun publishUpdates(inputs: List<ListSource>, attempt: Long? = null, failures: Int = 0) {
        val byId = loaded.associateBy { it.source.id }
        mutableUpdates.value = UpdateState(
            inputs.map { byId[it.id]?.fetchedAt ?: 0L },
            attempt,
            failures,
            inputs.size,
            compatibleOnly = fallback != null,
        )
    }

    private fun sources(context:Context):List<ListSource> {
        val json=context.assets.open("browser-filter/sources.json").bufferedReader().use {JSONArray(it.readText())}
        return (0 until json.length()).map {i->json.getJSONObject(i).let {
            ListSource(it.getString("id"),it.getString("url"),it.getBoolean("advanced"))
        }}
    }
    private fun cache(context:Context,s:ListSource)=File(context.filesDir,"browser-filters/${s.id}.txt.gz")

    /** HTTP validators only describe a cached copy actually on disk. */
    internal fun validatorsUsable(cacheExists:Boolean,fetchedAt:Long):Boolean =
        cacheExists && fetchedAt>0L

    // Integrity record per list: SHA-256 of the last accepted download plus
    // its HTTP validators. The sha256 in sources.json pins the bundled
    // snapshot's provenance; it cannot pin updates, which legitimately
    // change, so updates are pinned by host + HTTPS + public DNS (below),
    // sanity-checked against rule-count collapse, and hash-chained here so
    // a tampered cache file is detected and replaced by the bundled copy.
    private fun integrityPrefs(context:Context) =
        context.getSharedPreferences("browser-filter-integrity", Context.MODE_PRIVATE)
    private fun sha256Hex(bytes:ByteArray):String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
    private fun bundled(context:Context,s:ListSource):ByteArray =
        GZIPInputStream(context.assets.open("browser-filter/"+s.id+".filterdata")).use {it.readBytes()}

    private fun loadSource(context:Context,s:ListSource):Loaded {
        val local=cache(context,s)
        if(local.exists()) {
            try {
                // A complete gzip can still contain an invalid or stale filter list.
                // Validate it with the engine before trusting it over the APK copy.
                val bytes=GZIPInputStream(local.inputStream()).use {readListBytes(it)}
                val recorded=integrityPrefs(context).getString(s.id+"-sha256",null)
                if(recorded!=null) {
                    check(recorded==sha256Hex(bytes)) { "Cache de filtros adulterado" }
                } else {
                    // Cache from before integrity records existed: adopt its
                    // hash once (trust on first use), verify from then on.
                    integrityPrefs(context).edit().putString(s.id+"-sha256",sha256Hex(bytes)).apply()
                }
                return client(s,bytes)
                    .copy(fetchedAt = local.lastModified())
            } catch(e:Exception) {
                android.util.Log.w("ReiVexFilters","Cache inválido para "+s.id+"; restaurando lista embarcada",e)
                // The cached copy is not usable, so its HTTP validators must
                // not survive: a later conditional request would answer 304
                // and pin the bundled snapshot forever, never re-downloading
                // the updated list.
                integrityPrefs(context).edit()
                    .remove(s.id+"-sha256").remove(s.id+"-etag")
                    .remove(s.id+"-last-modified").apply()
            }
        }
        return client(s,bundled(context,s))
    }
    private fun readListBytes(input: java.io.InputStream, ensureActive: () -> Unit = {}): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16_384)
        while (true) {
            ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            require(out.size() + count <= MAX_BYTES)
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private fun client(s:ListSource,data:ByteArray):Loaded {
        require(data.size in 1000..MAX_BYTES)
        val text=data.toString(Charsets.UTF_8)
        val header=text.trimStart('\uFEFF',' ','\n','\r','\t')
        require(!header.startsWith('<') && !header.startsWith('{'))
        val engine=AdBlockClient(s.id)
        try {
            engine.loadBasicData(data,true)
            engine.isGenericElementHidingEnabled=true
            require(engine.getFiltersCount()>100)
            return Loaded(s,engine)
        }
        catch(t:Throwable) {engine.close();throw t}
    }
    suspend fun prepare(context:Context):String=withContext(Dispatchers.IO) {
        // A refresh can take time on a slow network. Already loaded engines are
        // immediately usable; opening another tab must not wait for that work.
        if(loaded.isEmpty() && fallback==null)updateLock.withLock {
            if(loaded.isEmpty() && fallback==null) {
                val items=mutableListOf<Loaded>()
                val inputs=sources(context)
                try {
                    for(source in inputs) {
                        try {
                            items+=loadSource(context,source)
                        } catch(c:CancellationException) {throw c}
                        catch(e:Exception) {
                            diagnostic=e.javaClass.simpleName+": "+e.message.orEmpty().take(180)
                            android.util.Log.e("ReiVexFilters","Falha ao carregar lista "+source.id,e)
                        } catch(e:LinkageError) {
                            diagnostic=e.javaClass.simpleName+": "+e.message.orEmpty().take(180)
                            android.util.Log.e("ReiVexFilters","Motor nativo indisponível para "+source.id,e)
                            break
                        }
                    }
                    check(items.any {!it.source.advanced}) {"Nenhuma lista básica de anúncios foi carregada"}
                    synchronized(lock) {
                        loaded=items.toList()
                        status=items.sumOf {it.client.getFiltersCount()}.toString()+
                            " regras • "+items.size+"/"+inputs.size+" listas"
                        publishUpdates(inputs)
                    }
                } catch(t:Throwable) {
                    items.forEach {runCatching {it.client.close()}}
                    if(t is CancellationException)throw t
                    diagnostic=(t.javaClass.simpleName+": "+t.message.orEmpty()).take(240)+
                        (if(diagnostic.isNotBlank())" • "+diagnostic else "")
                    android.util.Log.e("ReiVexFilters","Motor nativo falhou; iniciando regras compatíveis",t)
                    try {
                        val readers=sources(context).map {source ->
                            source.advanced to GZIPInputStream(
                                context.assets.open("browser-filter/"+source.id+".filterdata")
                            ).reader(Charsets.UTF_8)
                        }
                        val compatible=BrowserFallbackBlocker.compile(readers)
                        check(compatible.ruleCount>100) {"Nenhuma regra compatível disponível"}
                        synchronized(lock) {
                            fallback=compatible
                            status="Bloqueio ativo (compatibilidade): "+compatible.ruleCount+
                                " regras • "+compatible.listCount+" listas"
                            publishUpdates(inputs)
                        }
                    } catch(fallbackFailure:Throwable) {
                        status="Bloqueador indisponível"
                        android.util.Log.e("ReiVexFilters","Falha no bloqueador alternativo",fallbackFailure)
                        throw fallbackFailure
                    }
                }
            }
        }
        status
    }

    suspend fun refresh(
        context: Context,
        force: Boolean = true,
        intervalDays: Int = BrowserMaintenancePreferences(context).updateInterval(),
    ): String = withContext(Dispatchers.IO) {
        val generationAtRequest = updateGeneration
        if (loaded.isEmpty() && fallback == null) prepare(context)
        if (loaded.isEmpty() || (!force && intervalDays == 0)) return@withContext status
        updateLock.withLock {
            // A concurrent refresh serves this request as well. Don't download a
            // second complete set when the scheduler and the user meet here.
            if (updateGeneration != generationAtRequest) return@withLock
            val now = System.currentTimeMillis()
            val inputs = sources(context)
            val prior = loaded.associateBy { it.source.id }
            val selected = inputs.filter { source ->
                force || BrowserFilterUpdatePolicy.sourceDue(prior[source.id]?.fetchedAt ?: 0L, now, intervalDays)
            }
            if (selected.isEmpty()) return@withLock
            var failures = 0
            val task = currentCoroutineContext()
            for (s in selected) {
                task.ensureActive()
                val file = cache(context, s)
                try {
                    val prefs=integrityPrefs(context)
                    // Validators only describe the cached copy on disk. If it
                    // is gone (or only the bundled snapshot is loaded), a 304
                    // would keep stale rules forever; fetch unconditionally.
                    val validatorsUsable = validatorsUsable(
                        file.exists(), prior[s.id]?.fetchedAt ?: 0L)
                    var fetched = fetchList(s, task::ensureActive,
                        if(validatorsUsable) prefs.getString(s.id+"-etag",null) else null,
                        if(validatorsUsable) prefs.getString(s.id+"-last-modified",null) else null)
                    if (fetched==null && !file.exists()) {
                        fetched = fetchList(s, task::ensureActive, null, null)
                    }
                    if (fetched==null) {
                        // 304 Not Modified: last-good copy is current.
                        synchronized(lock) {
                            loaded=loaded.map {
                                if(it.source.id==s.id) it.copy(fetchedAt=now) else it
                            }
                        }
                        continue
                    }
                    val bytes=fetched.bytes
                    task.ensureActive()
                    val replacement=client(s,bytes)
                    // A compromised/truncated list that suddenly loses most
                    // rules (e.g. exception rules injected, body swapped)
                    // must not replace the last-good copy.
                    val priorCount=prior[s.id]?.client?.getFiltersCount() ?: 0
                    if(priorCount>1000 && replacement.client.getFiltersCount()<priorCount/2) {
                        replacement.client.close()
                        throw IllegalStateException("Lista de filtros encolheu demais; mantendo a anterior")
                    }
                    try {
                        file.parentFile?.mkdirs()
                        val atomic=android.util.AtomicFile(file)
                        val stream=atomic.startWrite()
                        try {
                            // finishWrite owns/closes the file stream, not the gzip wrapper.
                            GZIPOutputStream(object:java.io.FilterOutputStream(stream) {
                                override fun close() {flush()} // AtomicFile owns the descriptor.
                            }).use {it.write(bytes)}
                            atomic.finishWrite(stream)
                        }catch(t:Throwable){atomic.failWrite(stream);throw t}
                        prefs.edit()
                            .putString(s.id+"-sha256",sha256Hex(bytes))
                            .putString(s.id+"-etag",fetched.etag)
                            .putString(s.id+"-last-modified",fetched.lastModified)
                            .apply()
                        synchronized(lock) {
                            val old=loaded.firstOrNull {it.source.id==s.id}
                            loaded=loaded.filterNot {it.source.id==s.id}+replacement.copy(fetchedAt = file.lastModified())
                            old?.client?.close()
                        }
                    }catch(t:Throwable){replacement.client.close();throw t}
                }catch(c:CancellationException){throw c}
                catch (_: Exception) { failures++ } // Last-good filters remain active.
            }
            synchronized(lock) {
                status = "${loaded.sumOf { it.client.getFiltersCount() }} regras • ${loaded.size}/${inputs.size} listas"
                updateGeneration++
                publishUpdates(inputs, now, failures)
            }
        }
        status
    }

    private val listTransport by lazy {
        okhttp3.OkHttpClient.Builder()
            .cookieJar(okhttp3.CookieJar.NO_COOKIES)
            .authenticator(okhttp3.Authenticator.NONE)
            .followSslRedirects(false)
            // Filter hosts are fixed public endpoints; a DNS answer pointing
            // at the LAN is rebinding, never a legitimate list server.
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String) =
                    DownloadNetworkPolicy.resolvePublicAddresses(hostname)
            })
            .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    private data class FetchedList(val bytes:ByteArray,val etag:String?,val lastModified:String?)

    /** Returns null on 304 (validators still current). */
    private fun fetchList(source: ListSource, ensureActive: () -> Unit,
        etag: String?, lastModified: String?): FetchedList? {
        // Bundled public HTTPS subscriptions only. Never include browser cookies,
        // page headers or account credentials in a subscription request.
        val builder = okhttp3.Request.Builder().url(source.url).get()
        if(!etag.isNullOrBlank()) builder.header("If-None-Match",etag)
        if(!lastModified.isNullOrBlank()) builder.header("If-Modified-Since",lastModified)
        val request = builder.build()
        check(request.url.isHttps)
        return listTransport.newCall(request).execute().use { response ->
            if(response.code==304) return@use null
            val body = checkNotNull(response.body)
            // Redirects may not leave the pinned subscription host: a list
            // that suddenly comes from elsewhere is not the list we trust,
            // however valid its TLS certificate is.
            check(response.code == 200 && response.request.url.isHttps &&
                response.request.url.host.equals(request.url.host,true) &&
                body.contentLength() <= MAX_BYTES)
            FetchedList(
                body.byteStream().use { readListBytes(it, ensureActive) },
                response.header("ETag"),
                response.header("Last-Modified"),
            )
        }
    }
    fun blocked(url:String,page:String,type:ResourceType,advanced:Boolean):Boolean=synchronized(lock) {
        fallback?.let {
            val kind=when(type) {
                ResourceType.CSS -> "stylesheet"
                ResourceType.UNKNOWN -> "other"
                else -> type.name.lowercase()
            }
            return@synchronized it.blocks(url,page,kind,advanced)
        }
        var block=false
        for(item in loaded) {
            if(item.source.advanced && !advanced)continue
            val match=item.client.matches(url,page,type)
            // Explicit exceptions in subscriptions take priority across lists.
            if(match.matchedExceptionRule!=null)return@synchronized false
            block=block||match.shouldBlock
        }
        block
    }
    fun cosmetics(url:String,advanced:Boolean):String=synchronized(lock) {
        fallback?.let {
            return@synchronized JSONObject().put("css",it.css(url,advanced))
                .put("extended",JSONArray()).put("scripts",JSONArray()).toString()
        }
        val css=StringBuilder();val extended=JSONArray();val scripts=JSONArray()
        for(item in loaded) {
            if(item.source.advanced && !advanced)continue
            item.client.getElementHidingSelectors(url)?.takeIf {it.isNotBlank()}?.let {
                css.append(it).append("{display:none!important;}\n")
            }
            if(advanced) {
                item.client.getExtendedCssSelectors(url)?.forEach {extended.put(it+"{display:none!important;}")}
                item.client.getCssRules(url)?.forEach {css.append(it).append('\n')}
                item.client.getScriptlets(url)?.forEach {raw -> parseArguments(raw)?.let {scripts.put(JSONArray(it))}}
            }
        }
        JSONObject().put("css",css.toString()).put("extended",extended).put("scripts",scripts).toString()
    }
    /** Parse strings only: filter list text never becomes arbitrary executable JavaScript. */
    internal fun parseArguments(raw:String):List<String>? {
        if(raw.length>8192)return null
        val result=mutableListOf<String>();var i=0
        while(i<raw.length) {
            while(i<raw.length && raw[i].isWhitespace())i++
            if(i==raw.length)break
            val quote=raw[i++];if(quote!='\'' && quote!='"')return null
            val value=StringBuilder();var closed=false
            while(i<raw.length) {
                val c=raw[i++]
                if(c==quote){closed=true;break}
                if(c=='\\' && i<raw.length) {
                    val next=raw[i++]
                    if(next!=quote && next!='\\')value.append('\\')
                    value.append(next)
                }else value.append(c)
            }
            if(!closed)return null
            result+=value.toString()
            while(i<raw.length && raw[i].isWhitespace())i++
            if(i<raw.length && raw[i++]!=',')return null
        }
        return result.takeIf {it.isNotEmpty()}
    }
}
