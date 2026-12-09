package com.reivex.browser.downloads

import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI
import java.util.UUID

/** User-gesture-only DOM anchor paging. It has no bridge, network client, or storage. */
internal class BrowserPackageLinkPaging {
    data class Context(
        val pageUrl: String,
        val profileId: String,
        val navigationEpoch: Int,
        val webViewKey: Any,
        val isMainFrame: Boolean = true,
        val privateMode: Boolean = false,
    )

    enum class ReadBlock(val description: String) {
        CONTEXT("A leitura local não está disponível nesta guia agora."),
        HTTPS("A leitura local requer uma página HTTPS válida."),
        ADDRESS_LENGTH("O endereço desta página ultrapassa o limite da leitura local."),
        CUSTOM_HEADERS("A leitura local não está disponível nesta página com cabeçalhos personalizados."),
        JAVASCRIPT("A leitura local requer JavaScript ativado nesta página."),
    }

    fun readBlock(
        context: Context,
        hasCustomHeaders: Boolean = false,
        javaScriptEnabled: Boolean = true,
    ): ReadBlock? {
        if (!context.isMainFrame || context.privateMode || context.profileId.isBlank() ||
            context.navigationEpoch < 0
        ) return ReadBlock.CONTEXT
        if (context.pageUrl.length > MAX_URL_LENGTH) return ReadBlock.ADDRESS_LENGTH
        val address = runCatching { URI(context.pageUrl) }.getOrNull()
        if (context.pageUrl.length < 8 || address == null || address.isOpaque ||
            !address.scheme.equals("https", true) || address.rawUserInfo != null ||
            address.host.isNullOrBlank() || address.port !in -1..65535
        ) return ReadBlock.HTTPS
        if (hasCustomHeaders) return ReadBlock.CUSTOM_HEADERS
        if (!javaScriptEnabled) return ReadBlock.JAVASCRIPT
        return null
    }

    fun completionMessage(replacing: Boolean, finished: Boolean, newCount: Int): String = when {
        replacing && newCount == 0 && finished -> "Nenhum link compatível foi encontrado nesta leitura."
        replacing && newCount == 0 -> "Nenhum link compatível neste bloco. Você pode carregar mais."
        replacing && finished -> "Lista refeita com os links encontrados. Confira sua seleção."
        replacing -> "Lista refeita com este bloco. Você pode carregar mais links."
        finished -> "Leitura local concluída. Confira a seleção antes de confirmar."
        newCount == 0 -> "Nenhum link novo neste bloco. Você pode carregar mais."
        else -> "+$newCount links disponíveis. A seleção anterior foi mantida."
    }

    data class Cursor internal constructor(
        internal val sessionId: String,
        internal val position: Int,
        internal val context: Context,
    )

    data class Link(val url: String, val format: String, val knownBytes: Long? = null)

    data class Page(
        val links: List<Link>,
        val next: Cursor?,
        val finished: Boolean,
        val invalidated: Boolean,
        val scannedNodes: Int,
        val skippedAnchors: Int,
    )

    private val sessions = mutableMapOf<String, Cursor>()

    @Synchronized
    fun begin(context: Context, userGesture: Boolean): Cursor? {
        if (!userGesture || readBlock(context) != null) return null
        // One active cursor per instance keeps abandoned user sessions bounded.
        sessions.clear()
        val id = UUID.randomUUID().toString().replace("-", "")
        return Cursor(id, 0, context).also { sessions[id] = it }
    }

    /** Pass the result to WebView.evaluateJavascript only in response to a user action. */
    @Synchronized
    fun script(context: Context, cursor: Cursor, userGesture: Boolean): String? {
        if (!userGesture || !sameContext(cursor.context, context) || sessions[cursor.sessionId] != cursor) {
            sessions.remove(cursor.sessionId)
            return null
        }
        return buildScript(cursor)
    }

    /** Decode evaluateJavascript's JSON-encoded result and advance only this cursor. */
    @Synchronized
    fun decode(context: Context, cursor: Cursor, userGesture: Boolean, rawResult: String?): Page? {
        if (!userGesture || readBlock(context) != null ||
            !sameContext(cursor.context, context) || sessions[cursor.sessionId] != cursor ||
            rawResult.isNullOrBlank() || rawResult.length > MAX_RESULT_CHARS
        ) {
            sessions.remove(cursor.sessionId)
            return null
        }
        val payload = runCatching {
            when (val decoded = JSONTokener(rawResult).nextValue()) {
                is String -> JSONObject(decoded)
                is JSONObject -> decoded
                else -> error("Invalid JavaScript result")
            }
        }.getOrNull() ?: run { sessions.remove(cursor.sessionId); return null }

        if (payload.optString("session") != cursor.sessionId ||
            payload.optString("page") != cursor.context.pageUrl ||
            payload.optInt("position", -1) != cursor.position
        ) {
            sessions.remove(cursor.sessionId)
            return null
        }
        if (payload.optBoolean("stale")) {
            sessions.remove(cursor.sessionId)
            return Page(emptyList(), null, finished = false, invalidated = true,
                scannedNodes = 0, skippedAnchors = 0)
        }

        val scanned = payload.optInt("scanned", -1)
        val skipped = payload.optInt("skipped", -1)
        val claimedDone = payload.optBoolean("done")
        val nextPosition = payload.optInt("nextPosition", -1)
        if (scanned !in 0..MAX_NODES_PER_CALL || skipped !in 0..MAX_NODES_PER_CALL ||
            nextPosition != cursor.position + scanned || (!claimedDone && scanned == 0)
        ) {
            sessions.remove(cursor.sessionId)
            return null
        }

        val array = payload.optJSONArray("links") ?: run {
            sessions.remove(cursor.sessionId)
            return null
        }
        if (array.length() > PAGE_SIZE) {
            sessions.remove(cursor.sessionId)
            return null
        }
        var rejectedInPayload = 0
        val links = buildList {
            val seen = mutableSetOf<String>()
            var filtered = 0
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index)
                if (item == null) {
                    filtered++
                    continue
                }
                val url = item.optString("url")
                val evidence = item.optString("evidence")
                val format = acceptedFormat(url, evidence)
                if (format == null || !seen.add(url)) filtered++ else add(Link(url, format))
            }
            rejectedInPayload = filtered
        }

        val done = claimedDone && scanned < MAX_NODES_PER_CALL && array.length() < PAGE_SIZE
        val next = if (done) {
            sessions.remove(cursor.sessionId)
            null
        } else {
            Cursor(cursor.sessionId, nextPosition, cursor.context).also {
                sessions[cursor.sessionId] = it
            }
        }
        return Page(links, next, finished = done, invalidated = false,
            scannedNodes = scanned, skippedAnchors = skipped + rejectedInPayload)
    }

    @Synchronized
    fun invalidate(cursor: Cursor) {
        sessions.remove(cursor.sessionId)
    }

    /** Evaluate in the cursor's WebView when the user closes or completes paging. */
    fun cleanupScript(cursor: Cursor): String {
        val key = JSONObject.quote("__reivexPackageLinkPagingState")
        val session = JSONObject.quote(cursor.sessionId)
        val page = JSONObject.quote(cursor.context.pageUrl)
        return """
            (function(){
              if(location.href!==$page || window!==window.top)return false;
              const state=window[$key];
              if(!state || state.session!==$session)return false;
              try{state.observer.disconnect();}catch(e){}
              delete window[$key];
              return true;
            })();
        """.trimIndent()
    }

    private fun sameContext(a: Context, b: Context): Boolean =
        a.pageUrl == b.pageUrl && a.profileId == b.profileId &&
            a.navigationEpoch == b.navigationEpoch && a.webViewKey === b.webViewKey &&
            a.isMainFrame == b.isMainFrame && a.privateMode == b.privateMode

    private fun acceptedFormat(url: String, evidence: String): String? {
        if (url.length !in 8..MAX_URL_LENGTH) return null
        val uri = runCatching { DownloadHttp.validateUrl(url) }.getOrNull() ?: return null
        if (uri.rawUserInfo != null ||
            !(uri.scheme.equals("http", true) || uri.scheme.equals("https", true))
        ) return null
        val path = uri.path.orEmpty().lowercase()
        val extensionFormat = when {
            path.endsWithAny(".m3u8") -> "hls"
            path.endsWithAny(".mpd") -> "dash"
            path.endsWithAny(".mp4", ".mkv", ".webm", ".m4v", ".mov", ".ts", ".m2ts") -> "video"
            path.endsWithAny(".mp3", ".m4a", ".aac", ".ogg", ".oga", ".opus", ".wav", ".flac") -> "audio"
            path.endsWithAny(".vtt", ".srt", ".ass", ".ssa", ".ttml") -> "subtitle"
            path.endsWithAny(".pdf", ".epub", ".zip") -> "file"
            else -> null
        }
        if (evidence == "extension" && extensionFormat != null &&
            BrowserDownloadTargetPolicy.allows(url)
        ) return extensionFormat
        if (evidence == "download-attribute" && BrowserDownloadTargetPolicy.allows(url)) return extensionFormat ?: "file"
        return null
    }

    private fun String.endsWithAny(vararg suffixes: String): Boolean = suffixes.any { endsWith(it) }

    private fun buildScript(cursor: Cursor): String {
        val key = JSONObject.quote("__reivexPackageLinkPagingState")
        val session = JSONObject.quote(cursor.sessionId)
        val page = JSONObject.quote(cursor.context.pageUrl)
        val position = cursor.position
        return """
            (function(){
              const KEY=$key, SESSION=$session, PAGE=$page, POSITION=$position;
              const PAGE_SIZE=$PAGE_SIZE, NODE_BUDGET=$MAX_NODES_PER_CALL;
              const MAX_ANCESTORS=$MAX_ANCESTORS, MAX_MUTATION_SCAN=$MAX_MUTATION_SCAN;
              const current=()=>location.href===PAGE && location.protocol==='https:' && window===window.top;
              if(!current())return JSON.stringify({session:SESSION,page:PAGE,position:POSITION,stale:true});
              let state=window[KEY];
              if(state && state.session!==SESSION){
                try{state.observer.disconnect();}catch(e){}; delete window[KEY]; state=null;
              }
              if(!state){
                state={session:SESSION,walker:document.createTreeWalker(document.documentElement,NodeFilter.SHOW_ELEMENT),
                  position:0,stale:false,observer:null};
                let mutationBudget=MAX_MUTATION_SCAN;
                const relevantNode=n=>{
                  if(!n || n.nodeType!==1)return false;
                  if(n.localName==='a')return true;
                  const walker=document.createTreeWalker(n,NodeFilter.SHOW_ELEMENT);
                  let child=null;
                  while(mutationBudget>0 && (child=walker.nextNode())){
                    mutationBudget--;
                    if(child.localName==='a')return true;
                  }
                  return mutationBudget<=0 || !!child;
                };
                state.observer=new MutationObserver(records=>{
                  if(records.length>MAX_MUTATION_SCAN){state.stale=true;return;}
                  mutationBudget=MAX_MUTATION_SCAN;
                  for(const r of records){
                    if(r.type==='attributes' &&
                      ((r.target.localName==='base' && r.attributeName==='href') || relevantNode(r.target))){
                      state.stale=true;break;
                    }
                    if(r.type==='childList'){
                      let changed=false;
                      for(const nodes of [r.addedNodes,r.removedNodes]){
                        for(let i=0;i<nodes.length;i++){
                          if(mutationBudget<=0 || relevantNode(nodes[i])){changed=true;break;}
                        }
                        if(changed)break;
                      }
                      if(changed){state.stale=true;break;}
                    }
                  }
                });
                state.observer.observe(document.documentElement,{subtree:true,childList:true,attributes:true,
                  attributeFilter:['href','download','hidden','style','class','aria-hidden']});
                window[KEY]=state;
              }
              if(state.stale || state.position!==POSITION){
                try{state.observer.disconnect();}catch(e){}; delete window[KEY];
                return JSON.stringify({session:SESSION,page:PAGE,position:POSITION,stale:true});
              }
              const links=[]; let skipped=0, scanned=0, done=false, node=null;
              const visible=a=>{
                try{
                  let depth=0;
                  for(let n=a;n&&n.nodeType===1;n=n.parentElement){
                    if(++depth>MAX_ANCESTORS)return false;
                    if(n.hidden||n.getAttribute('aria-hidden')==='true')return false;
                    const s=getComputedStyle(n);
                    if(s.display==='none'||s.visibility==='hidden'||Number(s.opacity)===0)return false;
                  }
                  const r=a.getBoundingClientRect();return r.width>0&&r.height>0&&a.getClientRects().length>0;
                }catch(e){return false;}
              };
              const formatPath=p=>/\.(m3u8|mpd|mp4|mkv|webm|m4v|mov|ts|m2ts|mp3|m4a|aac|ogg|oga|opus|wav|flac|vtt|srt|ass|ssa|ttml|pdf|epub|zip)$/i.test(p);
              while(scanned<NODE_BUDGET && links.length<PAGE_SIZE){
                node=state.walker.nextNode();
                if(!node){done=true;break;}
                scanned++; state.position++;
                if(node.localName!=='a')continue;
                try{
                  const raw=node.getAttribute('href');
                  if(!raw){skipped++;continue;}
                  const u=new URL(raw,location.href);
                  if(!['http:','https:'].includes(u.protocol)||u.username||u.password||u.href.length>$MAX_URL_LENGTH){skipped++;continue;}
                  const byExtension=formatPath(u.pathname);
                  const hasDownload=node.hasAttribute('download');
                  if(!byExtension&&!hasDownload){skipped++;continue;}
                  if(!visible(node)){skipped++;continue;}
                  links.push({url:u.href,evidence:byExtension?'extension':'download-attribute',bytes:null});
                }catch(e){skipped++;}
              }
              if(links.length>=PAGE_SIZE||scanned>=NODE_BUDGET)done=false;
              const result={session:SESSION,page:PAGE,position:POSITION,nextPosition:state.position,
                links:links,scanned:scanned,skipped:skipped,done:done,stale:state.stale};
              if(done){try{state.observer.disconnect();}catch(e){};delete window[KEY];}
              return JSON.stringify(result);
            })();
        """.trimIndent()
    }

    private companion object {
        const val PAGE_SIZE = 48
        const val MAX_NODES_PER_CALL = 4096
        const val MAX_ANCESTORS = 32
        const val MAX_MUTATION_SCAN = 128
        const val MAX_URL_LENGTH = 4096
        const val MAX_RESULT_CHARS = 512 * 1024
    }
}
