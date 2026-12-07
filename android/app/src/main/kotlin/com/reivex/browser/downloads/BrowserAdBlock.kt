package com.reivex.browser.downloads
import com.reivex.browser.diagnostics.BrowserDiagnosticSelection
import com.reivex.browser.diagnostics.DiagnosticEvent
import com.reivex.browser.diagnostics.ReiVexDiagnostics

import android.content.Context
import android.webkit.WebView
import android.webkit.WebResourceRequest
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.edsuns.adblockclient.ResourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import org.json.JSONObject

/** Subscription-backed native filtering, separate from the media downloader. */
internal object BrowserAdBlock {
    @Volatile var mode="balanced"
    @Volatile private var ready=false
    private val siteExceptionLock = Any()
    @Volatile private var siteExceptionSnapshot: Map<String, Set<String>> = emptyMap()

    /** Publish a defensive immutable snapshot for WebView's request interception threads. */
    fun updateSiteExceptions(profileId: String, origins: Set<String>) {
        if (profileId.isBlank() || profileId.length > 128) return
        synchronized(siteExceptionLock) {
            if (siteExceptionSnapshot[profileId].orEmpty() == origins) return
            val clean = BrowserSiteAdExceptionPolicy.canonicalize(origins)
            val next = siteExceptionSnapshot.toMutableMap()
            if (clean.isEmpty()) next.remove(profileId)
            else next[profileId] = java.util.Collections.unmodifiableSet(LinkedHashSet(clean))
            siteExceptionSnapshot = java.util.Collections.unmodifiableMap(next)
        }
    }
    suspend fun prepare(context: Context, useNativeEngine: Boolean = true): String {
        if (!useNativeEngine) {
            BrowserCustomHosts.load(context)
            return "Motor nativo isolado para diagnóstico."
        }
        return try {
            BrowserCustomHosts.load(context)
            val result=BrowserFilterLists.prepare(context)
            ready=true
            result
        } catch(t:Throwable) {
            ready=false
            throw t
        }
    }
    suspend fun refresh(context:Context)=BrowserFilterLists.refresh(context)
    val status:String get()=BrowserFilterLists.status
    val diagnostic:String get()=BrowserFilterLists.diagnostic
    fun host(url:String)=runCatching {URI(url).host.orEmpty().lowercase().trimEnd('.')}.getOrDefault("")
    fun related(a:String,b:String):Boolean {
        val x=host(a);val y=host(b)
        return x.isNotBlank() && y.isNotBlank() && (x==y || x.endsWith(".$y") || y.endsWith(".$x"))
    }
    fun blocked(
        url:String,
        selected:String=mode,
        page:String=url,
        type:ResourceType=ResourceType.UNKNOWN,
        profileId:String?=null,
        privateMode:Boolean=false,
        exceptionInitiatorPage:String?=null,
        useNativeEngine:Boolean=true,
    ):Boolean {
        if(selected=="off" || (useNativeEngine && !ready) || !url.startsWith("http"))return false
        if(BrowserVerificationPolicy.isVerificationResource(url,page))return false
        // Never block top-level document navigation as a side effect of ad rules.
        if(type==ResourceType.DOCUMENT)return false
        if (BrowserSiteAdExceptionPolicy.bypassesNetworkFilter(
                profileId, privateMode, page, type, siteExceptionSnapshot, exceptionInitiatorPage,
            )) return false
        if(selected=="balanced") {
            val kind=when(type) {
                ResourceType.CSS -> "stylesheet"
                ResourceType.UNKNOWN -> "other"
                else -> type.name.lowercase()
            }
            if(BrowserVerificationPolicy.isEssentialInBalanced(url,page,kind))return false
        }
        return BrowserCustomHosts.blocked(url) || (useNativeEngine && BrowserFilterLists.blocked(url,page,type,selected=="advanced"))
    }
    fun blocked(request:WebResourceRequest,page:String,profileId:String?=null,privateMode:Boolean=false,useNativeEngine:Boolean=true):Boolean {
        val headers=request.requestHeaders
        val dest=headers.entries.firstOrNull {it.key.equals("Sec-Fetch-Dest",true)}?.value
        val type=when {
            request.isForMainFrame -> ResourceType.DOCUMENT
            dest=="iframe" || dest=="frame" -> ResourceType.SUBDOCUMENT
            dest=="script" -> ResourceType.SCRIPT
            dest=="style" -> ResourceType.CSS
            dest=="image" -> ResourceType.IMAGE
            dest=="font" -> ResourceType.FONT
            dest=="video" || dest=="audio" -> ResourceType.MEDIA
            else -> ResourceType.from(request)
        }
        val referrer=headers.entries.firstOrNull {it.key.equals("Referer",true)}?.value
        return blocked(request.url.toString(),page=referrer ?: page,type=type,profileId=profileId,
            privateMode=privateMode,useNativeEngine=useNativeEngine,exceptionInitiatorPage=page.takeIf {
                referrer != null && BrowserSiteAdExceptionPolicy.isKnownSubresourceDestination(dest)
            })
    }
    fun install(context: Context, view: WebView, replies: BrowserCosmeticReplyLifetime, isolation: BrowserDiagnosticSelection) {
        if(!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))return
        // Same bridge discipline as media capture: bounded input, origin checked,
        // no enqueue/file/network operations exposed to page JavaScript.
        if (isolation.cosmeticListener) WebViewCompat.addWebMessageListener(view,"ReiVexFilters",setOf("*")) { _,msg,origin,mainFrame,reply ->
            if(msg.type!=androidx.webkit.WebMessageCompat.TYPE_STRING)return@addWebMessageListener
            val raw=msg.data ?: return@addWebMessageListener
            if(raw.length>16384 || origin.scheme !in setOf("http","https"))return@addWebMessageListener
            val url=runCatching {JSONObject(raw).getString("url")}.getOrNull() ?: return@addWebMessageListener
            if(!runCatching {DownloadHttp.sameOrigin(java.net.URL(url),java.net.URL(origin.toString()))}.getOrDefault(false))
                return@addWebMessageListener
            val stamp = if (ReiVexDiagnostics.allowSample(DiagnosticEvent.COSMETIC_REQUEST)) replies.trace.stamp(mainFrame) else null
            stamp?.record(DiagnosticEvent.COSMETIC_REQUEST)
            replies.request(
                resolve = {
                    withContext(Dispatchers.IO) {
                        if (mode == "off" || !isolation.nativeAdBlock || !ready ||
                            BrowserVerificationPolicy.isVerificationResource(url, url)
                        ) "{}"
                        else BrowserFilterLists.cosmetics(url, mode == "advanced")
                    }
                },
                reply = { data ->
                    if (isolation.cosmeticReply) {
                        stamp?.record(DiagnosticEvent.COSMETIC_REPLY)
                        reply.postMessage(data)
                        stamp?.record(DiagnosticEvent.COSMETIC_REPLY_RETURNED)
                    } else stamp?.record(DiagnosticEvent.COSMETIC_REPLY_SKIPPED)
                },
            )?.let { job ->
                if (stamp != null) job.invokeOnCompletion { failure ->
                    if (failure is kotlinx.coroutines.CancellationException)
                        stamp.record(DiagnosticEvent.COSMETIC_REQUEST_CANCELLED)
                }
            }
        }
        if (isolation.cosmeticListener) replies.trace.record(DiagnosticEvent.COSMETIC_SETUP, 1)
        if (!isolation.cosmeticScript) return
        val libraries=context.assets.open("browser-filter/extended-css.min.js").bufferedReader().use {it.readText()}+
            "\n"+context.assets.open("browser-filter/scriptlets.min.js").bufferedReader().use {it.readText()}
        val script="""
            (()=>{
              if(!window.ReiVexFilters)return;
              const verificationHost=location.hostname.toLowerCase();
              const verificationPath=location.pathname.toLowerCase();
              if(verificationHost==='challenges.cloudflare.com' ||
                 (verificationPath.startsWith('/cdn-cgi/challenge-platform/')) ||
                 ((verificationHost==='www.google.com'||verificationHost==='www.recaptcha.net'||verificationHost==='recaptcha.net'||verificationHost==='www.gstatic.com') &&
                   verificationPath.startsWith('/recaptcha/')) ||
                 (verificationHost==='hcaptcha.com'||verificationHost.endsWith('.hcaptcha.com')))return;
              var scriptlets;
              $libraries
              let last='';
              window.ReiVexFilters.onmessage=e=>{try{
                const d=JSON.parse(e.data);if(last===e.data)return;last=e.data;
                const verificationPresent=()=> {
                  const h=location.hostname.toLowerCase(),p=location.pathname.toLowerCase();
                  return h==='challenges.cloudflare.com' ||
                    p.startsWith('/cdn-cgi/challenge-platform/') ||
                    !!document.querySelector('.cf-turnstile,.g-recaptcha,.h-captcha,#challenge-stage,iframe[src*="challenges.cloudflare.com"],iframe[src*="recaptcha"],iframe[src*="hcaptcha.com"]');
                };
                const apply=()=>{
                  if(verificationPresent()){
                    document.getElementById('__rei_filter_css')?.remove();
                    return;
                  }
                  let style=document.getElementById('__rei_filter_css');
                  if(!style){style=document.createElement('style');style.id='__rei_filter_css';(document.head||document.documentElement).appendChild(style);}
                  style.textContent=d.css||'';
                  if(d.extended&&d.extended.length)try{new ExtendedCss({styleSheet:d.extended.join('\n')}).apply();}catch(e){}
                  (d.scripts||[]).forEach(args=>{try{
                    const code=scriptlets.invoke({name:args[0],args:args.slice(1)});
                    if(code)new Function(code)();
                  }catch(e){}});
                };
                if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',apply,{once:true});else apply();
              }catch(e){}};
              const request=()=>{try{window.ReiVexFilters.postMessage(JSON.stringify({url:location.href}));}catch(e){}};
              request();document.addEventListener('DOMContentLoaded',request,{once:true});
            })();
        """.trimIndent()
        WebViewCompat.addDocumentStartJavaScript(view,script,setOf("*"))
        replies.trace.record(DiagnosticEvent.COSMETIC_SETUP, 2)
    }
}
