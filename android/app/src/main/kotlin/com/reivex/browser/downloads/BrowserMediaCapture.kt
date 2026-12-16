package com.reivex.browser.downloads

import android.net.Uri
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject

/** A bounded URL-only message channel. Pages cannot enqueue, read files or obtain app secrets. */
internal object BrowserMediaCapture {
    fun install(
        web: WebView,
        onMedia: (String,PlayerMediaCandidate?)->Unit,
        onOption: (BrowserMediaOption)->Unit,
        onDownload: (BrowserMediaOption,String)->Unit = { _,_ -> },
        captureSubtitles: Boolean = false,
        acceptOrigin: (String) -> Boolean = { true },
    ): ((Set<String>) -> Unit)? {
        if(!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return null
        WebViewCompat.addWebMessageListener(web,"ReiVexMedia",setOf("*")) { _,message,sourceOrigin,_,_ ->
            if(sourceOrigin.scheme !in setOf("http","https") || !acceptOrigin(sourceOrigin.toString()))return@addWebMessageListener
            if(message.type!=androidx.webkit.WebMessageCompat.TYPE_STRING)return@addWebMessageListener
            val raw=message.data ?: return@addWebMessageListener
            if(raw.length>32768)return@addWebMessageListener
            runCatching {
                val obj=JSONObject(raw)
                val frame=obj.optString("frame")
                if(frame.length !in 1..100)return@runCatching
                if(obj.optString("kind")=="clear") {onMedia(frame,null);return@runCatching}
                if(obj.optString("kind") in setOf("option","download")) {
                    val option=BrowserMediaOption.parse(obj) ?: return@runCatching
                    if(!DownloadHttp.sameOrigin(java.net.URL(option.page),java.net.URL(sourceOrigin.toString())))return@runCatching
                    if(obj.optString("kind")=="download")onDownload(option,
                        obj.optString("title").take(240).filterNot {it.isISOControl()}) else onOption(option)
                    return@runCatching
                }
                val item=PlayerMediaCandidate.parse(obj) ?: return@runCatching
                // Referrer must belong to the document that emitted the player evidence.
                if(!DownloadHttp.sameOrigin(java.net.URL(item.page),java.net.URL(sourceOrigin.toString())))return@runCatching
                onMedia(frame,item)
            }
        }
        val subtitles = if (captureSubtitles) "window.__reiSubtitlesEnabled=true;\n" else ""
        var registration: ScriptHandler? = null
        return { disabled ->
            registration?.remove()
            val origins = JSONArray(BrowserDetectionRules.clean(disabled)).toString()
            val script = "(() => { if ($origins.includes(location.origin)) return; " + subtitles + SCRIPT + " })();"
            registration = WebViewCompat.addDocumentStartJavaScript(web, script, setOf("*"))
        }
    }
    val SCRIPT="""
(() => {
  if(window.__reiMainPlayer)return;window.__reiMainPlayer=true;
  const frameId=Math.random().toString(36).slice(2)+Date.now().toString(36);
  let frame={known:window===window.top,allowed:window===window.top,interactionAllowed:window===window.top,width:innerWidth,height:innerHeight};
  let lastKey='',lastSent=0,lastPlayer=null,scheduled=false,lastEmbeddedScan=0,lastIntentAnchorScan=0;
  const manifests=new Map(),masters=new Map(),hlsSegments=new Map(),emittedOptions=new Map(),directMedia=new Map();
  const badUrl=raw=>{try{const u=new URL(raw,location.href),d=/(?:^|[\/_.-])(\d{2,4})x(\d{2,4})(?=[\/_. -]|${'$'})/i.exec(u.pathname);
    const landing=/(?:^|\/)(?:pre)?landers?(?:\/|$)/i.test(u.pathname)&&/\.(?:php|aspx|jsp|html?)$/i.test(u.pathname);
    return landing||!/^https?:${'$'}/.test(u.protocol)||/(^|\.)(doubleclick\.net|googlesyndication\.com|adnxs\.com|adsterra\.com|popads\.net)${'$'}/.test(u.hostname)||/(?:^|\/)(ads?|advert(isement)?s?|banners?|preroll)(?:\/|[_.-]|${'$'})/i.test(u.pathname)||(d&&Number(d[1])/Number(d[2])>4);
  }catch(e){return true}};
  const transportFragment=url=>/\.(?:m4s|cmfa|cmfv|cmft|cmf)$/i.test(url.pathname);
  const hlsSegmentKey=raw=>{try{const u=new URL(raw,location.href);u.hash='';return u.href;}catch(e){return '';}};
  const isManifestSegment=raw=>{const key=hlsSegmentKey(raw);return !!key&&hlsSegments.has(key);};
  const cleanMime=value=>String(value||'').split(';',1)[0].trim().toLowerCase();
  const supportedAudio=mime=>/^audio\/(?:mpeg|mp4|aac|ogg|opus|wav|x-wav|flac|webm)$/.test(mime);
  const audioTypes={mp3:'audio/mpeg',m4a:'audio/mp4',aac:'audio/aac',ogg:'audio/ogg',
    oga:'audio/ogg',opus:'audio/opus',wav:'audio/wav',flac:'audio/flac',aif:'audio/aiff',aiff:'audio/aiff',wma:'audio/x-ms-wma'};
  const adElement=e=>{try{for(let n=e;n&&n.nodeType===1;n=n.parentElement||(n.getRootNode&&n.getRootNode().host)){if(/(?:^|[\s_-])(ad|ads|advert|advertisement|banner|preroll)(?:${'$'}|[\s_-])/i.test((n.id||'')+' '+(typeof n.className==='string'?n.className:'')))return true;}return false;}catch(e){return true}};
  const renderedParent=e=>e&&(e.parentElement||(e.getRootNode&&e.getRootNode().host))||null;
  const usedVideos=new WeakMap();
  const videoUrl=v=>String(v.currentSrc||v.src||'');
  const rememberInteraction=v=>{
    if(v&&v.tagName==='VIDEO'&&!adElement(v)&&rect(v))
      usedVideos.set(v,{time:Date.now(),url:videoUrl(v)});
  };
  const recentlyUsed=v=>{
    const used=usedVideos.get(v),url=videoUrl(v);
    if(!used||Date.now()-used.time>120000||(used.url&&used.url!==url))return false;
    if(!used.url&&url)used.url=url;
    return true;
  };
  let shadowVideos=[],lastShadowScan=0;
  const mediaVideos=()=>{
    const visible=Array.from(document.querySelectorAll('video')).slice(0,64);
    const now=Date.now();
    if(now-lastShadowScan>=1600&&typeof document.createTreeWalker==='function'){
      lastShadowScan=now;shadowVideos=[];
      // Never pierce closed roots. Cap work per pass and remember only video elements.
      const roots=[document];let inspected=0;
      for(let i=0;i<roots.length&&inspected<1400&&shadowVideos.length<32;i++){
        const walk=document.createTreeWalker(roots[i],1);
        for(let e;(e=walk.nextNode())&&inspected++<1400;){
          if(i>0&&e.tagName==='VIDEO'&&shadowVideos.length<32)shadowVideos.push(e);
          if(e.shadowRoot&&roots.length<24)roots.push(e.shadowRoot);
        }
      }
    }
    return visible.concat(shadowVideos.filter(v=>v.isConnected)).slice(0,96);
  };
  const playerEvidence=(v,r)=>{
    if(!r||adElement(v)||v.mediaKeys||v.readyState<1||!Number.isFinite(v.duration)||v.duration<=0||
        v.videoWidth<1||v.videoHeight<1||(v.autoplay&&v.muted&&v.loop))return 0;
    const w=Math.min(r.width,frame.width),h=Math.min(r.height,frame.height),aspect=v.videoWidth/v.videoHeight;
    if((frame.allowed||frame.interactionAllowed)&&recentlyUsed(v)&&w>=80&&h>=64&&
        v.videoWidth>=64&&v.videoHeight>=48&&aspect>=0.25&&aspect<=4)return 2;
    return frame.allowed&&v.duration>=120&&v.videoWidth>=160&&v.videoHeight>=90&&
        aspect>=0.45&&aspect<=3.2&&w>=200&&h>=110?1:0;
  };
  const matchesDuration=(expected,actual)=>{
    if(!Number.isFinite(expected)||!Number.isFinite(actual)||expected<=0||actual<=0)return false;
    const tolerance=Math.max(expected>=120?10:Math.min(0.5,expected*0.20),expected*0.02);
    return Math.abs(expected-actual)<=tolerance;
  };
  const renderedBox=e=>{try{
    for(let n=e;n&&n.nodeType===1;n=renderedParent(n)){const s=getComputedStyle(n);if(s.display==='none'||s.visibility==='hidden'||Number(s.opacity)===0)return null;}
    const box=e.getBoundingClientRect();
    return box.width>0&&box.height>0?box:null;
  }catch(e){return null}};
  const rect=e=>{try{
    const r=renderedBox(e);
    if(!r)return null;
    const left=Math.max(0,r.left),right=Math.min(innerWidth,r.right),top=Math.max(0,r.top),bottom=Math.min(innerHeight,r.bottom);
    return right>left&&bottom>top?{left,right,top,bottom,width:right-left,height:bottom-top}:null;
  }catch(e){return null}};
  const message=obj=>{try{if(window.ReiVexMedia)window.ReiVexMedia.postMessage(JSON.stringify({...obj,frame:frameId,page:location.href}));}catch(e){}};
  const children=()=>Array.from(document.querySelectorAll('iframe,frame'));
  const sendFrame=e=>{try{const r=rect(e);e.contentWindow.postMessage({type:'REI_FRAME_INFO',known:frame.known,allowed:frame.allowed&&!!r&&r.width>=200&&r.height>=110&&!adElement(e),interactionAllowed:(frame.allowed||frame.interactionAllowed)&&!!r&&r.width>=80&&r.height>=64&&!adElement(e),width:r?Math.min(r.width,frame.width):0,height:r?Math.min(r.height,frame.height):0},'*');}catch(e){}};
  const schedule=()=>{if(!scheduled){scheduled=true;setTimeout(()=>{scheduled=false;scan();scanOptions(false);children().forEach(sendFrame);},200);}};
  const clear=()=>{lastPlayer=null;if(lastKey){message({kind:'clear'});lastKey='';}};

  // Candidates come from bounded player configuration and media resources.
  // The scanner never starts playback, clicks quality controls, or bypasses
  // server access controls.
  const mediaFormat=raw=>{try{
    const path=new URL(raw,location.href).pathname.toLowerCase();
    if(path.endsWith('.m3u8'))return 'hls';
    if(path.endsWith('.mpd'))return 'dash';
    if(['.mp4','.mkv','.webm','.mov','.m4v','.ts','.m2ts','.avi','.wmv','.flv','.3gp','.mpeg','.mpg'].some(x=>path.endsWith(x)))return 'video';
    return '';
  }catch(e){return ''}};
  const validVideoHeight=value=>{const height=Number(value);return Number.isInteger(height)&&height>=90&&height<=4320?height:null;};
  const qualityFrom=(label,url)=>{const raw=String(label||'').trim(),plain=validVideoHeight(raw),text=(plain!==null?raw+'p':raw)+' '+String(url||'');
    let m=/(?:^|[^0-9])(\d{2,4})\s*p(?![a-z])/i.exec(text);
    let height=m?validVideoHeight(m[1]):null;if(height!==null)return height+'p';
    m=/(\d{2,4})\s*[x×]\s*(\d{2,4})(?!\d)/i.exec(text);
    height=m?validVideoHeight(m[2]):null;if(height!==null)return height+'p';
    m=/(?:quality|label|resolution|res|height|q)["']?\s*[=:/_-]\s*["']?(\d{2,4})(?:p)?(?!\d)/i.exec(text);
    height=m?validVideoHeight(m[1]):null;if(height!==null)return height+'p';
    try{
      const parsed=new URL(String(url||''),location.href);
      for(const key of ['quality','resolution','res','height','q','label']){
        const value=parsed.searchParams.get(key)||'';
        m=/(?:^|[^0-9])(\d{2,4})\s*p?(?!\d)/i.exec(value);
        height=m?validVideoHeight(m[1]):null;if(height!==null)return height+'p';
      }
      m=/(?:^|[-_/])(\d{2,4})\s*p?(?:[-_/]|\.(?:m3u8|mp4|webm)(?![a-z]))/i.exec(parsed.pathname);
      height=m?validVideoHeight(m[1]):null;
    }catch(e){}
    return height!==null?height+'p':'Qualidade não informada';
  };
  const sendOption=(raw,label,origin,separateAudio=false,mimeHint='',masterUrl='',estimatedBytes=0)=>{try{
    if(!frame.known||!frame.allowed)return;
    const target=new URL(raw,location.href),url=target.href;
    if(target.username||target.password||transportFragment(target))return;
    const hint=cleanMime(mimeHint);
    const format=(origin==='source-audio'&&supportedAudio(hint)?'audio':mediaFormat(url))||
      (hint.includes('mpegurl')?'hls':hint.includes('dash+xml')?'dash':
        hint.startsWith('video/')?'video':supportedAudio(hint)?'audio':origin==='visible-video'?'video':'');
    if(!format||badUrl(url)||url.length>16384)return;
    const quality=qualityFrom(label,url);
    const resolvedHint=hint||(format==='video'?'video/mp4':'');
    const key=url+'|'+quality+'|'+masterUrl+'|'+estimatedBytes,now=Date.now();
    if(emittedOptions.get(key)&&now-emittedOptions.get(key)<4000)return;
    if(emittedOptions.size>=96)emittedOptions.clear();
    emittedOptions.set(key,now);
    message({kind:'option',url,quality,format,origin,separateAudio:!!separateAudio,mimeHint:resolvedHint,masterUrl,estimatedBytes});
  }catch(e){}};
  const qualityContext=snippet=>{
    const values=Array.from((snippet||'').matchAll(/(?:label|quality|resolution|res|height)["']?\s*[:=]\s*["']?\s*(\d{2,4})\s*p?(?!\d)/gi),m=>{
      const height=validVideoHeight(m[1]);return height!==null?height+'p':'';
    }).filter(Boolean);
    const unique=Array.from(new Set(values));return unique.length===1?unique[0]:'';
  };
  const qualityInEntry=(text,start,end)=>{
    const open=text.lastIndexOf('{',start),close=text.indexOf('}',end);
    if(open>=0&&close>=end&&close-open<=4096){
      const quality=qualityContext(text.slice(open,close+1));if(quality)return quality;
    }
    return qualityContext(text.slice(Math.max(0,start-160),Math.min(text.length,end+160)));
  };
  const emitEmbedded=(raw,label='',mimeHint='',estimatedBytes=0)=>{try{
    const url=String(raw||'').replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
    const hint=String(mimeHint||'').toLowerCase(),format=mediaFormat(url)||
      (hint.includes('mpegurl')?'hls':hint.includes('dash+xml')?'dash':hint.startsWith('video/')?'video':
        qualityFrom(label,url)!=='Qualidade não informada'?'video':'');
    if(!format)return;
    const quality=qualityFrom(label,url);
    if(format==='video'&&quality==='Qualidade não informada')return;
    sendOption(url,label||quality,'source',false,hint||
      (format==='hls'?'application/vnd.apple.mpegurl':format==='dash'?'application/dash+xml':'video/mp4'),'',estimatedBytes);
  }catch(e){}};
  const explicitSize=value=>{try{
    if(!value||typeof value!=='object'||Array.isArray(value))return 0;
    for(const key of Object.keys(value).slice(0,100)){
      const normalized=key.replace(/[_-]/g,'').toLowerCase();
      if(!/^(filesize|filesizebytes|contentsize|contentlength|totalsize|totalbytes|bytes|size)$/.test(normalized))continue;
      const raw=value[key];let bytes=0;
      if(typeof raw==='number'&&Number.isFinite(raw))bytes=raw;
      else if(typeof raw==='string'){
        const match=/^\s*(\d+(?:[.,]\d+)?)\s*(B|KB|MB|GB|TB|KiB|MiB|GiB|TiB)?\s*$/i.exec(raw);
        if(match){const n=Number(match[1].replace(',','.')),unit=(match[2]||'B').toLowerCase();
          const factor={b:1,kb:1000,mb:1e6,gb:1e9,tb:1e12,kib:1024,mib:1048576,gib:1073741824,tib:1099511627776}[unit]||1;
          bytes=n*factor;}
      }
      if(Number.isFinite(bytes)&&bytes>=1048576&&bytes<=2*1024*1024*1024*1024)return Math.round(bytes);
    }
  }catch(e){}return 0;};
  const scanStructured=(root,inherited='',mimeHint='')=>{try{
    const state={visited:0,emitted:0,seen:new Set()};
    const walk=(value,quality,mime,depth,inheritedBytes=0)=>{
      if(depth>10||state.visited++>=1800||state.emitted>=48||value==null)return;
      if(typeof value==='string'){
        const normalized=value.replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
        if(mediaFormat(normalized)||(mime&&/^(?:https?:|\/\/|\/|\.\.?\/)/i.test(normalized))){
          const key=normalized+'|'+quality;if(!state.seen.has(key)){state.seen.add(key);emitEmbedded(normalized,quality,mime,inheritedBytes);state.emitted++;}
        }else if(normalized.length<=65536&&/^\s*[\[{]/.test(normalized)){
          try{walk(JSON.parse(normalized),quality,mime,depth+1,inheritedBytes);}catch(e){}
        }
        return;
      }
      if(Array.isArray(value)){value.slice(0,160).forEach(item=>walk(item,quality,mime,depth+1,inheritedBytes));return;}
      if(typeof value!=='object')return;
      const localBytes=explicitSize(value)||inheritedBytes;
      let localMime=mime;const qualityValues=[];
      Object.keys(value).slice(0,100).forEach(key=>{
        const val=value[key],normalizedKey=key.replace(/[_-]/g,'').toLowerCase();
        if(/^(?:label|quality|resolution|res|height)$/.test(normalizedKey)&&['string','number'].includes(typeof val)){
          const q=qualityFrom(key+':'+String(val),'');if(q!=='Qualidade não informada')qualityValues.push(q);
        }
        if(/^(?:type|mime|mimetype|contenttype)$/.test(normalizedKey)&&typeof val==='string'&&/(?:video\/|mpegurl|dash\+xml)/i.test(val))localMime=val;
      });
      const unique=Array.from(new Set(qualityValues)),current=(unique.length===1?unique[0]:'')||quality;
      Object.keys(value).slice(0,100).forEach(key=>{
        const child=value[key],normalizedKey=key.replace(/[_-]/g,'').toLowerCase(),keyQuality=qualityFrom(key,'');
        if(typeof child==='string'&&(/^(?:src|file|url|source|stream|manifest|playlist|hls|dash|video|media|link|srcurl|videourl|sources|files|renditions|variants|tracks)$/.test(normalizedKey)||keyQuality!=='Qualidade não informada')){
          const normalized=child.replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
          const sourceKey=/^(?:src|file|url|source|stream|manifest|playlist|hls|dash|video|media|link|srcurl|videourl|sources|files|renditions|variants|tracks)$/.test(normalizedKey);
          if(mediaFormat(normalized)||localMime||(sourceKey&&qualityFrom(keyQuality!=='Qualidade não informada'?keyQuality:current,'')!=='Qualidade não informada'))
            walk(normalized,keyQuality!=='Qualidade não informada'?keyQuality:current,localMime,depth+1,localBytes);
        }else if(typeof child==='object'&&child!==null)walk(child,current,localMime,depth+1,localBytes);
      });
    };
    walk(root,inherited,mimeHint,0);
  }catch(e){}};
  const scanTextForSources=raw=>{try{
    if(typeof raw!=='string'||!raw||raw.length>1048576)return;
    try{scanStructured(JSON.parse(raw));}catch(e){}
    const text=raw.replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
    const pattern=/(?:https?:\/\/|\/\/|\/)[^"'\\\s<>]{1,1536}?\.(?:m3u8|mpd|mp4|mkv|webm|mov|m4v|ts|m2ts)(?:\?[^"'\\\s<>]{0,2048})?/gi;
    let match,count=0;
    while((match=pattern.exec(text))&&count++<48){
      const quality=qualityInEntry(text,match.index,pattern.lastIndex);
      emitEmbedded(match[0],quality);
    }
    // Extensionless signed player URLs only pass when the page exposes both a
    // source field and an explicit quality label nearby.
    const declared=/(?:"|')?(?:src|file|url|source|stream|playlist|hls|dash|videoUrl|srcUrl)(?:"|')?\s*[:=]\s*(?:"|')((?:https?:)?\/\/[^"'\\\s<>]{8,2048})(?:"|')/gi;
    let entry,declaredCount=0;
    while((entry=declared.exec(text))&&declaredCount++<48){
      const quality=qualityInEntry(text,entry.index,declared.lastIndex);
      if(quality)emitEmbedded(entry[1],quality);
    }
  }catch(e){}};
  // A response branch is optional observation. Never queue cloned bodies or let
  // unrelated JSON responses use the slots reserved for media manifests.
  const mediaReads={active:0,limit:3}, metadataReads={active:0,limit:2};
  const readObservedText=async(response,limit,pool,consume)=>{let reader,timer,complete=false,expired=false;
    if(pool.active>=pool.limit)return;
    pool.active++;
    try{
      const clone=response.clone();if(!clone.body||!clone.body.getReader)return;
      reader=clone.body.getReader();
      const cancel=()=>{try{Promise.resolve(reader.cancel()).catch(()=>{});}catch(e){}};
      timer=setTimeout(()=>{if(!complete){expired=true;cancel();}},5000);
      const decoder=new TextDecoder();let text='',bytes=0;
      while(!expired){
        const part=await reader.read();if(expired)return;if(part.done)break;
        bytes+=part.value.byteLength;
        if(bytes>limit){cancel();return;}
        text+=decoder.decode(part.value,{stream:true});
      }
      if(expired)return;
      complete=true;
      consume(text+decoder.decode());
    }catch(e){}finally{
      complete=true;
      if(timer!==undefined)clearTimeout(timer);
      try{if(reader)reader.releaseLock();}catch(e){}
      pool.active--;
    }
  };
  const readSmallText=(response,limit,pool=metadataReads)=>readObservedText(response,limit,pool,scanTextForSources);
  const downloadableExtension=path=>/\.(?:zip|rar|7z|tar|gz|bz2|xz|zst|tgz|pdf|epub|doc|docx|xls|xlsx|ppt|pptx|odt|ods|odp|rtf|txt|csv|md|apk|apks|apkm|xapk|aab|exe|msi|dmg|deb|rpm|jar|iso|srt|ass|ssa|vtt|ttml|png|jpe?g|webp|gif|avif|hei[cf]|bmp|svg|tiff?|ico|mp4|mkv|webm|mov|avi|wmv|flv|3gp|m4v|mpeg|mpg|mp3|m4a|aac|ogg|oga|opus|wav|flac|aiff?|wma|m3u8|mpd)${'$'}/i.exec(path)?.[0]?.slice(1).toLowerCase();
  const offerDownloadLink=(anchor,explicit,visibleOnly=false)=>{try{
    const url=new URL(anchor.getAttribute('href'),location.href);
    if(url.username||url.password||badUrl(url.href)||url.href.length>16384)return false;
    const ext=downloadableExtension(url.pathname);
    const leaf=url.pathname.split('/').pop()||'';
    const declared=leaf&&!leaf.includes('.')?cleanMime(anchor.getAttribute('type')):'';
    // A type attribute is only a suggestion for an extensionless URL.
    // Existing extension and download handling remain independent of the hint.
    const documentMime=declared==='application/pdf'||declared==='application/epub+zip'?declared:'';
    if(!explicit&&!ext&&!documentMime)return false;
    if(adElement(anchor)||!((explicit||visibleOnly)?rect(anchor):renderedBox(anchor)))return false;
    const audioMime=ext&&Object.prototype.hasOwnProperty.call(audioTypes,ext)?audioTypes[ext]:'';
    const mimeHint = documentMime || audioMime;
    const format=mediaFormat(url.href)||(audioMime?'audio':'file');
    const key='anchor|'+url.href,now=Date.now();
    if(emittedOptions.has(key)&&now-emittedOptions.get(key)<4000)return false;
    if(emittedOptions.size>=96)emittedOptions.clear();
    emittedOptions.set(key,now);
    message({kind:'option',url:url.href,quality:qualityFrom('',url.href),format,origin:'download-link',mimeHint});
    return true;
  }catch(e){return false}};
  // Only the top page receives automatic, bounded discovery of explicitly
  // labelled direct links; the picker still performs the broader scan.
  let intentAnchorScanPending=false;
  const runIntentAnchorScan=()=>{
    intentAnchorScanPending=false;lastIntentAnchorScan=Date.now();
    const anchors=document.links||document.querySelectorAll('a[href]');
    let found=0;
    for(let i=0;i<anchors.length&&i<96&&found<12;i++){
      const anchor=anchors[i];
      if(anchor.tagName!=='A'||anchor.getAttribute('download')!==null)continue;
      const rel=String(anchor.getAttribute('rel')||'').toLowerCase().split(/\s+/);
      const labelled=[anchor.getAttribute('aria-label'),anchor.getAttribute('title'),anchor.textContent]
        .some(text=>/^(?:baixar|baixe|download|descarregar)(?!\w)/i.test(String(text||'').trim().slice(0,80)));
      if((labelled||rel.includes('download'))&&offerDownloadLink(anchor,false,true))found++;
    }
  };
  const scheduleIntentAnchorScan=()=>{
    if(intentAnchorScanPending)return;
    const remaining=1500-(Date.now()-lastIntentAnchorScan);
    if(remaining<=0)runIntentAnchorScan();
    else {intentAnchorScanPending=true;setTimeout(runIntentAnchorScan,remaining);}
  };
  const scanOptions=(prepareMasters=false)=>{try{
    if(!frame.known||!frame.allowed)return;
    const visible=mediaVideos().filter(v=>{
      const r=rect(v);return r&&!adElement(v)&&((r.width>=200&&r.height>=110)||playerEvidence(v,r)===2);
    }).slice(0,8);
    if(window.__reiSubtitlesEnabled && window===window.top) {
      const tracks=visible.flatMap(v=>Array.from(v.querySelectorAll('track[src]'))).slice(0,24);
      for(const t of tracks) try {
        if(!/^(subtitles|captions)$/i.test(t.kind))continue;
        const url=new URL(t.src,location.href);
        if(!/\.(vtt|srt|ass|ssa|ttml)$/i.test(url.pathname)||badUrl(url.href))continue;
        const key='subtitle:'+url.href, now=Date.now();
        if(emittedOptions.has(key)&&now-emittedOptions.get(key)<4000)continue;
        if(emittedOptions.size>=96&&!emittedOptions.has(key))emittedOptions.delete(emittedOptions.keys().next().value);
        emittedOptions.set(key,now);
        message({kind:'option',url:url.href,format:'subtitle',origin:'subtitle-track',
          quality:String(t.label||t.srclang||'Legenda').slice(0,48)});
      }catch(e){}
    }
    const sources=new Set(),pendingMasters=new Set();
    const offer=(raw,label,origin,mimeHint='')=>{try{
      if(!raw)return;
      const url=new URL(raw,location.href).href;
      const hint=String(mimeHint||'').toLowerCase();
      const format=mediaFormat(url)||
        (hint.includes('mpegurl')?'hls':hint.includes('dash+xml')?'dash':hint.startsWith('video/')?'video':
          qualityFrom(label,url)!=='Qualidade não informada'&&['source','quality-link'].includes(origin)?'video':'');
      if(!format&&origin!=='visible-video')return;
      if(badUrl(url))return;
      sources.add(url);
      if(format==='hls')pendingMasters.add(url);
      sendOption(url,label,origin,false,hint);
    }catch(e){}};
    // Many pages keep every rendition in an inline player configuration and
    // only attach the selected rendition to <video> after Play. Read bounded,
    // already-loaded page data without executing scripts or interacting with
    // the player. Require a media URL and, for direct files, a nearby quality
    // label so unrelated links in scripts are not offered as downloads.
    if(prepareMasters||Date.now()-lastEmbeddedScan>=1500){
      lastEmbeddedScan=Date.now();
      let scriptBudget=0;
      Array.from(document.scripts).slice(0,64).forEach(script=>{
        let text=script.textContent||'';
        const jsonScript=/(?:application|text)\/(?:[a-z0-9.+-]*\+)?json/i.test(script.type||'');
        if(!text||text.length>131072||scriptBudget+text.length>524288||
          (!jsonScript&&!/(?:\.m3u8|\.mpd|\.mp4|\.mkv|\.webm|\.m4v)/i.test(text)))return;
        scriptBudget+=text.length;
        if(jsonScript){try{scanStructured(JSON.parse(text));}catch(e){}}
        text=text.replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
        const pattern=/(?:https?:\/\/|\/\/|\/)[^"'\\\s<>]{1,1536}?\.(?:m3u8|mpd|mp4|mkv|webm|mov|m4v|ts|m2ts)(?:\?[^"'\\\s<>]{0,2048})?/gi;
        let match,count=0;
        while((match=pattern.exec(text))&&count++<48){
          emitEmbedded(match[0],qualityInEntry(text,match.index,pattern.lastIndex));
        }
      });
      // Resource Timing also sees manifests/files loaded by page scripts and
      // players that do not use fetch/XHR. A master playlist is useful even
      // before the video element is mounted; its renditions are expanded after
      // the user explicitly requests intelligent download.
      try{
        performance.getEntriesByType('resource').slice(-160).forEach(entry=>{
          const url=entry&&entry.name||'',format=mediaFormat(url);
          if(format==='hls'||format==='dash')emitEmbedded(url,'');
          else if(format==='video'&&/\.(?:mp4|mkv|webm|mov|m4v)(?:[?#]|$)/i.test(url)&&
            qualityFrom('',url)!=='Qualidade não informada')emitEmbedded(url,'');
        });
      }catch(e){}
      // Some embeds store rendition URLs in page markup instead of script
      // blocks or data attributes. Inspect only the bounded loaded document.
      try{
        const markup=document.documentElement&&document.documentElement.outerHTML||'';
        if(markup.length<=1048576)scanTextForSources(markup);
      }catch(e){}
    }
    visible.forEach(v=>{
      offer(v.currentSrc||v.src,v.getAttribute('data-quality')||v.getAttribute('data-res')||(v.readyState>=1&&v.videoHeight?v.videoHeight+'p':''),'visible-video');
      v.querySelectorAll('source[src]').forEach(source=>{
        offer(source.src,source.getAttribute('label')||source.getAttribute('res')||
          source.getAttribute('data-quality')||source.getAttribute('size')||'','source',
          source.getAttribute('type')||'');
      });
    });
    // Native audio elements can declare a real source without a fetch/XHR or
    // a file extension. Offer visible players' sources without loading them.
    Array.from(document.querySelectorAll('audio')).slice(0,16).forEach(audio=>{
      if(adElement(audio)||!rect(audio))return;
      const offerAudio=(raw,type)=>{try{
        if(!raw)return;
        const url=new URL(raw,location.href);
        const ext=/\.([a-z0-9]+)$/i.exec(url.pathname)?.[1]?.toLowerCase();
        const mime=cleanMime(type)||(ext&&Object.prototype.hasOwnProperty.call(audioTypes,ext)?audioTypes[ext]:'');
        if(supportedAudio(mime))sendOption(url.href,'','source-audio',false,mime);
      }catch(e){}};
      offerAudio(audio.currentSrc||audio.src,audio.getAttribute('type'));
      Array.from(audio.querySelectorAll('source[src]')).slice(0,8).forEach(source=>
        offerAudio(source.src,source.getAttribute('type')));
    });
    if(!prepareMasters&&parent===window)scheduleIntentAnchorScan();
    // The picker still discovers unlabelled direct links below the fold.
    if(prepareMasters){
      const anchors=document.querySelectorAll('a[href]');
      let found=0;
      for(let i=0;i<anchors.length&&i<512&&found<64;i++){
        if(offerDownloadLink(anchors[i],false))found++;
      }
    }
    Array.from(document.querySelectorAll('a[download][href]')).slice(0,64)
      .forEach(anchor=>offerDownloadLink(anchor,true));
    // Inspect declared source attributes even when a site has not created its
    // <video> element yet. Limit the scan and reject ad-marked subtrees.
    Array.from(document.querySelectorAll('video,source,[data-src],[data-url],[data-file],[data-video],[data-hls],[data-mpd],[data-source],[data-quality][href],a[download][href]'))
      .slice(0,240).forEach(node=>{
        if(adElement(node))return;
        const mediaNode=node.matches('video,source')||!!node.closest('.jwplayer,.video-js,.plyr,.fluid_video_wrapper,.clappr,.artplayer-app,.dplayer,.shaka-video-container,[data-player]');
        const declared=node.matches('[data-quality],[data-res],[data-file],[data-video],[data-hls],[data-mpd],[data-source],source,video,a[download]');
        if(!mediaNode&&!declared)return;
        const raw=node.getAttribute('src')||node.getAttribute('data-src')||node.getAttribute('data-url')||
          node.getAttribute('data-file')||node.getAttribute('data-video')||node.getAttribute('data-hls')||
          node.getAttribute('data-mpd')||node.getAttribute('data-source')||node.getAttribute('href');
        if(!raw)return;
        const label=node.getAttribute('label')||node.getAttribute('data-quality')||node.getAttribute('data-res')||
          node.getAttribute('res')||node.getAttribute('size')||node.textContent||'';
        offer(raw,label,'quality-link',node.getAttribute('type')||node.getAttribute('data-type')||'');
      });
    // Read the existing player's declared renditions, including closed quality
    // menus. Never click controls or manufacture a URL by replacing 720 with 360.
    const playerRoots=new Set();
    visible.forEach(v=>{
      const root=v.closest('.jwplayer,.video-js,.plyr,.fluid_video_wrapper,.clappr,.artplayer-app,.dplayer,.shaka-video-container,[data-player]')||v.parentElement;
      if(root&&!adElement(root))playerRoots.add(root);
    });
    Array.from(document.querySelectorAll('.jwplayer,.video-js,.plyr,.fluid_video_wrapper,.clappr,.artplayer-app,.dplayer,.shaka-video-container,[data-player]'))
      .slice(0,32).forEach(root=>{const r=rect(root);if(r&&r.width>=180&&r.height>=90&&!adElement(root))playerRoots.add(root);});
    Array.from(playerRoots).slice(0,32).forEach(root=>{
      const declared=(raw,label,type='')=>offer(raw,label,'source',type||'video/mp4');
      root.querySelectorAll('video[src],source[src],[data-src],[data-url],[data-file],[data-video],[data-hls],[data-mpd],[data-source],select option[value]')
        .forEach(node=>{
          const raw=node.getAttribute('src')||node.getAttribute('data-src')||node.getAttribute('data-url')||
            node.getAttribute('data-file')||node.getAttribute('data-video')||node.getAttribute('data-hls')||
            node.getAttribute('data-mpd')||node.getAttribute('data-source')||node.getAttribute('value');
          if(!raw||!/^https?:|^\/|^\.\.\//i.test(raw))return;
          // Unlike <source>, controls must carry an explicit quality label.
          const label=node.getAttribute('label')||node.getAttribute('data-quality')||node.getAttribute('data-res')||node.getAttribute('res')||node.getAttribute('size')||node.textContent||'';
          if(node.tagName!=='SOURCE'&&qualityFrom(label,'')==='Qualidade não informada')return;
          declared(raw,label,node.getAttribute('type')||'');
        });
      try{
        if(root.classList.contains('jwplayer')&&typeof window.jwplayer==='function'){
          const player=window.jwplayer(root.id),entry=player.getPlaylistItem();
          if(entry&&Array.isArray(entry.sources))entry.sources.slice(0,32).forEach(source=>
            declared(source.file,source.label||source.height||'',source.type&&source.type.includes('/')?source.type:''));
        }
      }catch(e){}
      try{
        if(root.classList.contains('video-js')&&window.videojs&&window.videojs.getPlayer){
          const player=window.videojs.getPlayer(root.id);
          if(player&&player.currentSources)player.currentSources().slice(0,32).forEach(source=>
            declared(source.src,source.label||source.res||source.height||'',source.type||''));
          if(player&&player.options_)scanStructured(player.options_);
          if(player&&player.qualityLevels){
            const levels=player.qualityLevels();
            if(levels&&levels.length)scanStructured(Array.from(levels));
            else if(levels&&levels.levels_)scanStructured(levels.levels_);
          }
        }
      }catch(e){}
      // Common player wrappers expose their active engine or source list on
      // the player node. Read known configuration fields without invoking
      // player controls or enumerating unrelated globals.
      try{
        const video=root.querySelector('video');
        const api=[root.player,root.__player,root._player,root.art,root.artplayer,
          root.dp,root.clappr,root.hls,root.__hls,video&&video.hls,video&&video.__hls,
          video&&video.player,video&&video.__player].filter(Boolean);
        api.slice(0,8).forEach(instance=>{
          const config={};
          ['sources','levels','qualities','options','option','config','playlist','currentSources'].forEach(key=>{
            try{const value=instance[key];if(typeof value==='function'){
              const result=value.call(instance);if(result)config[key]=result;
            }else if(value!=null)config[key]=value;}catch(e){}
          });
          try{if(typeof instance.getPlaylistItem==='function')config.playlistItem=instance.getPlaylistItem();}catch(e){}
          try{if(typeof instance.getQualities==='function')config.qualities=instance.getQualities();}catch(e){}
          scanStructured(config);
        });
      }catch(e){}
    });
    // Explicit quality controls can expose all renditions before Play. Accept
    // only media links that belong to visible controls, never arbitrary hrefs.
    // Direct links/quality controls are useful even on a page that has not
    // mounted its player yet. Each control must itself be visible and the URL
    // must identify a supported media representation.
    Array.from(document.querySelectorAll('[data-quality][data-src],[data-res][data-url],a[download][href]'))
      .slice(0,80).forEach(control=>{
        const r=rect(control);
        if(!r||adElement(control))return;
        offer(control.getAttribute('data-src')||control.getAttribute('data-url')||
          control.getAttribute('href'),
          control.getAttribute('data-quality')||control.getAttribute('data-res')||
          control.textContent||'','quality-link');
      });
    // A direct file request may precede loadedmetadata. Offer it only after
    // the page has exactly one visible, full-duration player.
    const recentDirect=Array.from(directMedia.values())
      .filter(m=>Date.now()-m.time<20000&&!badUrl(m.url));
    if(visible.length===1 && recentDirect.length===1 &&
      playerEvidence(visible[0],rect(visible[0]))>0)
      sendOption(recentDirect[0].url,
        visible[0].getAttribute('data-quality')||(visible[0].videoHeight?visible[0].videoHeight+'p':''),'visible-video',
        false,recentDirect[0].mime);
    const recent=Array.from(masters.values()).filter(m=>Date.now()-m.time<60000);
    recent.forEach(master=>{
      const related=sources.has(master.url)||
        master.children.some(child=>sources.has(child.url))||
        (visible.length===1&&recent.length===1);
      if(!related)return;
      master.children.forEach(child=>{
        const vod=manifests.get(child.url),playing=visible[0];
        const duration=vod?vod.duration:(visible.length===1&&playerEvidence(playing,rect(playing))>0?playing.duration:0);
        const estimate=child.bandwidth>0&&duration>0?Math.round(child.bandwidth*duration/8):0;
        sendOption(child.url,child.quality,'master',child.audio,'application/vnd.apple.mpegurl',master.url,estimate);
      });
    });
    // Only on an explicit toolbar request: inspect declared playlists, including
    // a different CDN origin. Fetch still enforces CORS; native discovery can
    // read the same declared playlist using the downloader's HTTP policy.
    if(prepareMasters){
      Array.from(pendingMasters).filter(url=>{
        try{return /^https?:$/.test(new URL(url).protocol)&&!masters.has(url);}catch(e){return false;}
      }).slice(0,4).forEach(async url=>{
        const ctl=new AbortController(),abort=setTimeout(()=>ctl.abort(),3000);
        try{
          const result=await fetch(url,{credentials:'same-origin',signal:ctl.signal});
          if(!result.ok)return;
          const size=Number(result.headers.get('content-length')||0);
          if(size>1048576)return;
          const text=await result.text();
          if(text.length<=1048576)inspect(url,text);
        }catch(e){}finally{clearTimeout(abort);}
      });
    }
  }catch(e){}};
  const scan=()=>{try{
    if(!frame.known||(!frame.allowed&&!frame.interactionAllowed)){clear();return;}
    const players=mediaVideos().map(v=>{const r=rect(v);return {v,r,rank:playerEvidence(v,r)};})
      .filter(p=>p.rank>0);
    players.sort((a,b)=>b.rank-a.rank||
      (b.r.width*b.r.height*(b.v.paused?1:1.5))-(a.r.width*a.r.height*(a.v.paused?1:1.5)));
    const p=players[0];if(!p){clear();return;}
    const v=p.v;let url=v.currentSrc||v.src,source='video';
    if(!/^https?:/i.test(url||'')){
      const now=Date.now(),matching=Array.from(manifests.values())
        .filter(m=>now-m.time<60000&&matchesDuration(v.duration,m.duration));
      matching.sort((a,b)=>b.time-a.time);
      if(matching.length===1){
        url=matching[0].url;source='hls';
      }else{
        // With a visible MSE/blob player, prefer a single recent MP4 response
        // captured from its own fetch/XHR traffic. Never infer arbitrary links.
        const direct=Array.from(directMedia.values())
          .filter(m=>now-m.time<20000&&!badUrl(m.url));
        if(direct.length!==1){clear();return;}
        url=direct[0].url;source='video';
      }
    }
    if(badUrl(url)){clear();return;}
    const key=url+'|'+v.videoWidth+'|'+v.videoHeight+'|'+v.duration+'|'+p.rank;
    if(key===lastKey&&Date.now()-lastSent<5000)return;
    lastKey=key;lastSent=Date.now();lastPlayer=v;message({kind:'player',url,source,userEngaged:p.rank===2,duration:v.duration,width:v.videoWidth,height:v.videoHeight,renderedWidth:Math.min(p.r.width,frame.width),renderedHeight:Math.min(p.r.height,frame.height)});
  }catch(e){clear();}};
  const rememberManifestSegments=(manifestUrl,text)=>{try{
    let awaitingSegment=false,count=0;
    for(const line of String(text||'').split(/\r?\n/).slice(0,8192)){
      const value=line.trim();
      if(/^#EXTINF:/i.test(value)){awaitingSegment=true;continue;}
      if(!awaitingSegment||!value||value.startsWith('#'))continue;
      awaitingSegment=false;
      try{
        const segment=new URL(value,manifestUrl);
        if(!/^https?:$/.test(segment.protocol)||segment.username||segment.password||segment.href.length>4096||!/\.ts$/i.test(segment.pathname))continue;
        segment.hash='';
        const key=segment.href;
        if(hlsSegments.size>=2048&&!hlsSegments.has(key))hlsSegments.delete(hlsSegments.keys().next().value);
        hlsSegments.set(key,Date.now());
        if(++count>=2048)break;
      }catch(e){}
    }
  }catch(e){}};
  const inspect=(raw,text)=>{try{
    const url=new URL(raw,location.href).href;if(badUrl(url)||typeof text!=='string'||text.length>1048576||!text.trimStart().startsWith('#EXTM3U'))return;
    rememberManifestSegments(url,text);
    // A playlist can be fetched before any <video> exists. Forward the
    // confirmed manifest itself so native discovery can expand its variants.
    emitEmbedded(url,'','application/vnd.apple.mpegurl');
    if(text.includes('#EXT-X-STREAM-INF:')){
      const lines=text.split(/\r?\n/),links=[];
      for(let i=0;i<lines.length;i++)if(lines[i].startsWith('#EXT-X-STREAM-INF:')){
        const info=lines[i],resolution=/RESOLUTION=(\d+)x(\d+)/i.exec(info);
        const audio=/(?:^|,)AUDIO=/i.test(info);
        for(let j=i+1;j<lines.length;j++)if(lines[j].trim()&&!lines[j].startsWith('#')){
          links.push({url:new URL(lines[j].trim(),url).href,
            quality:resolution?resolution[2]+'p':qualityFrom('',new URL(lines[j].trim(),url).href),audio,
            bandwidth:Number((/(?:^|,)AVERAGE-BANDWIDTH=(\d+)/i.exec(info.substring(info.indexOf(':')+1))||/(?:^|,)BANDWIDTH=(\d+)/i.exec(info.substring(info.indexOf(':')+1))||[])[1])||0});
          break;
        }
      }
      if(masters.size<20)masters.set(url,{url,children:links,time:Date.now()});
    }else if(text.includes('#EXT-X-ENDLIST')){
      const times=Array.from(text.matchAll(/#EXTINF:([\d.]+)/g)).map(m=>Number(m[1]));const duration=times.reduce((a,b)=>a+b,0);
      if(Number.isFinite(duration)&&duration>0&&manifests.size<30)manifests.set(url,{url,duration,time:Date.now()});
    }schedule();
  }catch(e){}};
  // Some players deliberately serve HLS as .jpg/image/jpeg. Only trust a
  // URL explicitly declared as HLS by this document's player, not random images.
  const hls=(url,type)=>/mpegurl/i.test(type||'')||/\.m3u8(?:[?#]|${'$'})/i.test(url||'')||
    Array.from(document.querySelectorAll('video source[type]')).slice(0,32).some(s=>
      s.src===url&&/mpegurl/i.test(s.getAttribute('type')||''));
  const observeDirect=(raw,type,status)=>{try{
    const mime=String(type||'').split(';')[0].trim().toLowerCase();
    if(!['video/mp4','video/webm','video/quicktime','video/x-matroska',
      'video/x-m4v','video/3gpp'].includes(mime))return;
    if(status!==200&&status!==206)return;
    const target=new URL(raw,location.href),url=target.href;
    if(target.username||target.password||transportFragment(target)||isManifestSegment(url)||badUrl(url)||url.length>16384)return;
    const players=mediaVideos().filter(v=>{
      const r=rect(v);return r&&!adElement(v)&&
        ((r.width>=200&&r.height>=110)||playerEvidence(v,r)===2)&&!(v.autoplay&&v.muted&&v.loop);
    });
    if(players.length!==1)return;
    if(directMedia.size>=20)directMedia.clear();
    directMedia.set(url,{url,time:Date.now(),mime});
    if(playerEvidence(players[0],rect(players[0]))>0)
      sendOption(url,players[0].getAttribute('data-quality')||(players[0].videoHeight?players[0].videoHeight+'p':''),
        'visible-video',false,mime);
    schedule();
  }catch(e){}};
  // Observe responses the page already fetched. Do not replay POSTs, probe
  // unknown servers, read attachment bodies or treat transport segments as files.
  const successfulGet=(status,method)=>String(method).toUpperCase()==='GET'&&(status===200||status===206);
  const headerValue=(headers,name)=>{try{
    if(!headers)return '';
    if(typeof headers.get==='function')return String(headers.get(name)||'').slice(0,512);
    if(Array.isArray(headers)){
      const pair=headers.slice(0,64).find(entry=>Array.isArray(entry)&&String(entry[0]).toLowerCase()===name);
      return pair?String(pair[1]||'').slice(0,512):'';
    }
    if(typeof headers==='object'){
      const key=Object.keys(headers).slice(0,64).find(value=>value.toLowerCase()===name);
      return key?String(headers[key]||'').slice(0,512):'';
    }
  }catch(e){}return '';};
  const fetchHeader=(input,init,name)=>{
    const headers=init&&Object.prototype.hasOwnProperty.call(init,'headers')?init.headers:input&&input.headers;
    return headerValue(headers,name);
  };
  const rangeMediaType=(accept,requestRange,status,contentRange,length)=>{try{
    if(status!==206)return '';
    const media=String(accept||'').split(',',1)[0].split(';',1)[0].trim().toLowerCase();
    if(!media.startsWith('video/')&&!media.startsWith('audio/'))return '';
    const requested=/^bytes=(\d+)-(\d*)$/i.exec(String(requestRange||'').trim());
    const returned=/^bytes (\d{1,15})-(\d{1,15})\/(\d{1,15})$/i.exec(String(contentRange||'').trim());
    if(!requested||!returned)return '';
    const start=Number(requested[1]),requestedEnd=requested[2]?Number(requested[2]):null;
    const first=Number(returned[1]),last=Number(returned[2]),total=Number(returned[3]);
    if(!Number.isSafeInteger(start)||requestedEnd!==null&&!Number.isSafeInteger(requestedEnd)||
      !Number.isSafeInteger(first)||!Number.isSafeInteger(last)||!Number.isSafeInteger(total)||
      first!==start||first>last||last>=total||(requestedEnd!==null&&last>requestedEnd)||
      !Number.isFinite(length)||length<0||(length>0&&last-first+1!==length))return '';
    return media;
  }catch(e){return '';}};
  const extensionless=path=>{const name=String(path||'').split('/').pop()||'';return !!name&&!/\.[^./]+$/.test(name);};
  const responseSize=(status,length,range)=>{
    if(status===200)return Number.isSafeInteger(length)&&length>0?length:0;
    const match=/^bytes (\d{1,15})-(\d{1,15})\/(\d{1,15})$/i.exec(String(range||'').trim());
    if(!match)return 0;
    const [,first,last,total]=match.map(Number);
    return first<=last&&last<total&&(!length||last-first+1===length)?total:0;
  };
  const observeDownloadable=(raw,type,header,status,length,range,accept='',requestRange='')=>{try{
    if(!frame.known||!frame.allowed)return;
    const url=new URL(raw,location.href),mime=cleanMime(type),
      disposition=String(header||'').slice(0,512);
    if(url.username||url.password||badUrl(url.href)||url.href.length>16384)return;
    const attachment=disposition.split(';',1)[0].trim().toLowerCase()==='attachment';
    if(!attachment&&isManifestSegment(url.href))return;
    if(!attachment&&transportFragment(url))return;
    const audio=supportedAudio(mime);
    const video=/^video\/(?:mp4|webm|quicktime|x-matroska|x-m4v|3gpp)${'$'}/i.test(mime);
    const ordinaryFile=mime==='application/pdf'||mime==='application/epub+zip'||mime==='application/zip';
    const genericResponse=!mime||mime==='application/octet-stream'||mime==='binary/octet-stream';
    const rangedType=!attachment&&!audio&&!video&&!ordinaryFile&&extensionless(url.pathname)&&genericResponse
      ?rangeMediaType(accept,requestRange,status,range,length):'';
    if(!attachment&&!audio&&!video&&!ordinaryFile&&!rangedType)return;
    const resolvedMime=rangedType||mime;
    const format=ordinaryFile?'file':mediaFormat(url.href)==='hls'?'hls':mediaFormat(url.href)==='dash'?'dash':
      audio||rangedType.startsWith('audio/')?'audio':video||rangedType.startsWith('video/')?'video':'file';
    const origin=attachment?'attachment':ordinaryFile?'response-file':rangedType?'range-media':'response-media';
    const key='response|'+url.href+'|'+format,now=Date.now();
    if(emittedOptions.has(key)&&now-emittedOptions.get(key)<4000)return;
    if(emittedOptions.size>=96)emittedOptions.clear();
    emittedOptions.set(key,now);
    const estimatedBytes=format!=='hls'&&format!=='dash'?responseSize(status,length,range):0;
    message({kind:'option',url:url.href,quality:qualityFrom('',url.href),format,origin,
      mimeHint:resolvedMime,reportedMime:mime,disposition:attachment?disposition:'',estimatedBytes});
  }catch(e){}};
  const readManifest=response=>readObservedText(response,1048576,mediaReads,text=>inspect(response.url,text));
  const fetchOriginal=window.fetch;
  if(fetchOriginal)window.fetch=function(...args){return fetchOriginal.apply(this,args).then(response=>{
    try{
      const type=response.headers.get('content-type')||'',
        length=Number(response.headers.get('content-length')||0),
        downloadable=successfulGet(response.status,args[1]?.method??args[0]?.method??'GET');
      const hlsResponse=downloadable&&hls(response.url,type),dashResponse=downloadable&&/dash\+xml/i.test(type);
      if(hlsResponse&&length<=1048576)readManifest(response);
      if(downloadable){
        observeDirect(response.url,type,response.status);
        observeDownloadable(response.url,type,response.headers.get('content-disposition'),response.status,
          length,response.headers.get('content-range'),fetchHeader(args[0],args[1],'accept'),fetchHeader(args[0],args[1],'range'));
      }
      if(dashResponse){
        emitEmbedded(response.url,'','application/dash+xml');
        if(!length||length<=1048576)readSmallText(response,1048576,mediaReads);
      }else if(downloadable&&type.toLowerCase().startsWith('video/')&&qualityFrom('',response.url)!=='Qualidade não informada')
        emitEmbedded(response.url,'',type);
      if(!hlsResponse&&!dashResponse&&(/(?:application|text)\/(?:[^;]+\+)?json/i.test(type)||
          (/^(?:text\/plain|text\/html)/i.test(type)&&/(?:api|ajax|embed|episode|player|source|stream|video)/i.test(response.url)))&&(!length||length<=262144))
        readSmallText(response,262144);
    }catch(e){}return response;
  });};
  const openOriginal=XMLHttpRequest.prototype.open,setHeaderOriginal=XMLHttpRequest.prototype.setRequestHeader,
    xhrMethods=new WeakMap(),xhrRequestHeaders=new WeakMap();
  function onXhrLoad(){
    try{
      const type=this.getResponseHeader('content-type')||'',
        downloadable=successfulGet(this.status,xhrMethods.get(this));
      if(downloadable&&(this.responseType===''||this.responseType==='text')&&hls(this.responseURL,type))
        inspect(this.responseURL,this.responseText);
      if(downloadable){
        observeDirect(this.responseURL,type,this.status);
        const requestHeaders=xhrRequestHeaders.get(this)||{};
        observeDownloadable(this.responseURL,type,this.getResponseHeader('content-disposition'),this.status,
          Number(this.getResponseHeader('content-length')||0),this.getResponseHeader('content-range'),
          requestHeaders.accept||'',requestHeaders.range||'');
      }
      if(downloadable&&/dash\+xml/i.test(type)){
        emitEmbedded(this.responseURL,'','application/dash+xml');
        if((this.responseType===''||this.responseType==='text')&&this.responseText.length<=1048576)
          scanTextForSources(this.responseText);
      }else if(downloadable&&type.toLowerCase().startsWith('video/')&&qualityFrom('',this.responseURL)!=='Qualidade não informada')
        emitEmbedded(this.responseURL,'',type);
      if(/(?:application|text)\/(?:[^;]+\+)?json/i.test(type)||
        (/^(?:text\/plain|text\/html)/i.test(type)&&/(?:api|ajax|embed|episode|player|source|stream|video)/i.test(this.responseURL))){
        if(this.responseType==='json'&&this.response)scanStructured(this.response);
        else if((this.responseType===''||this.responseType==='text')&&this.responseText.length<=262144)
          scanTextForSources(this.responseText);
      }
    }catch(e){}
  }
  XMLHttpRequest.prototype.open=function(...args){
    const result=openOriginal.apply(this,args);
    if(!xhrMethods.has(this))this.addEventListener('load',onXhrLoad);
    xhrMethods.set(this,args[0]);
    xhrRequestHeaders.set(this,{});
    return result;
  };
  if(setHeaderOriginal)XMLHttpRequest.prototype.setRequestHeader=function(name,value){
    const result=setHeaderOriginal.apply(this,arguments);
    const key=String(name||'').toLowerCase();
    if(key==='accept'||key==='range'){
      const current=xhrRequestHeaders.get(this)||{};
      const header=String(value||'').slice(0,512);
      current[key]=current[key]?(current[key]+', '+header).slice(0,512):header;
      xhrRequestHeaders.set(this,current);
    }
    return result;
  };
  window.addEventListener('message',e=>{const d=e.data;if(!d||typeof d!=='object')return;
    if(e.source===parent&&d.type==='REI_FRAME_INFO'){frame={known:!!d.known,allowed:!!d.allowed,interactionAllowed:!!d.interactionAllowed,width:Number(d.width)||0,height:Number(d.height)||0};schedule();}
    if(e.source===parent&&d.type==='REI_SCAN'){if(d.prepare)prepare();scan();scanOptions(!!d.prepare);children().forEach(f=>{try{f.contentWindow.postMessage({type:'REI_SCAN',prepare:!!d.prepare},'*')}catch(e){}});}
    if(d.type==='REI_FRAME_REQUEST')children().filter(f=>f.contentWindow===e.source).forEach(sendFrame);
  });
  // Only an explicit toolbar request asks the existing visible player to load
  // metadata. Never autoplay, click ads, or scrape arbitrary script URLs.
  const prepare=()=>{if(!frame.known||!frame.allowed)return;
    Array.from(document.querySelectorAll('video')).forEach(v=>{const r=rect(v);
      if(!r||r.width<200||r.height<110||adElement(v)||v.readyState>=1||v.autoplay&&v.muted&&v.loop)return;
      const source=v.currentSrc||v.src||(v.querySelector('source[src]')||{}).src;
      if(source&&!badUrl(source)){v.preload='metadata';if(v.networkState===0||v.networkState===3)v.load();}
    });
  };
  // Some episode pages do not create their player until the visitor presses
  // the episode's own "Watch" button. On an explicit intelligent-download
  // request, allow one narrowly-scoped, visible episode CTA to mount its
  // player. Never follow anchors, quality selectors, or ad-marked controls.
  let preflightAt=0,preflightDone=false,restorePlay=null;
  const preflight=()=>{try{
    if(window!==window.top||preflightDone||!frame.known||!frame.allowed)return false;
    const hasVisiblePlayer=Array.from(document.querySelectorAll('video')).some(v=>{
      const r=rect(v);return r&&r.width>=180&&r.height>=90&&!adElement(v)&&
        !!(v.currentSrc||v.src||v.querySelector('source[src]'));
    });
    if(hasVisiblePlayer)return false;
    const episode=/\b(?:T(?:emporada)?\s*\d+\s*)?EP(?:is[oó]dio)?[.\s_-]*\d+\b|\bepis[oó]dio\s*\d+\b|\bepisode\s*\d+\b|\bS\d{1,2}\s*E\d{1,3}\b/i;
    const action=/^(?:assistir|watch|play|reproduzir|ver\s+(?:o\s+)?(?:epis[oó]dio|ep\.?))\b/i;
    const buttons=Array.from(document.querySelectorAll('button,[role="button"],input[type="button"]')).slice(0,160);
    const target=buttons.find(button=>{
      if(button.disabled||button.closest('a')||adElement(button))return false;
      const r=rect(button);if(!r||r.width<24||r.height<16)return false;
      const label=String(button.getAttribute('aria-label')||button.getAttribute('title')||button.value||button.textContent||'').trim().replace(/\s+/g,' ');
      return label.length<=180&&action.test(label)&&episode.test(label);
    });
    if(!target)return false;
    preflightDone=true;preflightAt=Date.now()+2200;
    try{
      const prototype=window.HTMLMediaElement&&HTMLMediaElement.prototype,original=prototype&&prototype.play;
      if(original){
        const guarded=function(){
          if(Date.now()<preflightAt){try{this.autoplay=false;this.pause();}catch(e){}return Promise.resolve();}
          return original.apply(this,arguments);
        };
        prototype.play=guarded;restorePlay=()=>{try{if(prototype.play===guarded)prototype.play=original;}catch(e){};restorePlay=null;};
      }
    }catch(e){}
    const scanAndPause=()=>{
      try{Array.from(document.querySelectorAll('video')).forEach(v=>{v.autoplay=false;try{v.pause();}catch(e){}});}catch(e){}
      scan();scanOptions(true);
      children().forEach(child=>{sendFrame(child);try{child.contentWindow.postMessage({type:'REI_SCAN',prepare:true},'*')}catch(e){}});
    };
    // Re-scan as the site's event handlers attach a source asynchronously.
    [180,520,1050].forEach(delay=>setTimeout(scanAndPause,delay));
    setTimeout(()=>{
      scanAndPause();
      try{document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',code:'Escape',bubbles:true}));
        document.dispatchEvent(new KeyboardEvent('keyup',{key:'Escape',code:'Escape',bubbles:true}));}catch(e){}
      // Some custom players ignore Escape but expose an accessible close action.
      const close=Array.from(document.querySelectorAll('button,[role="button"]')).slice(0,160).find(button=>{
        const r=rect(button),label=String(button.getAttribute('aria-label')||button.getAttribute('title')||button.textContent||'').trim();
        return r&&!adElement(button)&&/^(?:fechar|close|sair do player|close player)$/i.test(label);
      });
      if(close)try{close.click();}catch(e){}
    },1450);
    setTimeout(()=>{if(restorePlay)restorePlay();preflightAt=0;preflightDone=false;scan();scanOptions(true);},2300);
    try{target.click();}catch(e){if(restorePlay)restorePlay();preflightAt=0;return false;}
    return true;
  }catch(e){if(restorePlay)restorePlay();preflightAt=0;return false;}};
  window.__reiScanPlayers=(prepareMetadata=false)=>{if(prepareMetadata){prepare();preflight();}scan();scanOptions(prepareMetadata);children().forEach(f=>{sendFrame(f);try{f.contentWindow.postMessage({type:'REI_SCAN',prepare:prepareMetadata},'*')}catch(e){}});};
  // Vidstack-based sites may remux an entire HLS video into a blob in JS.
  // Route an explicit selection through the existing native confirmation dialog
  // before that expensive browser-only flow starts. No automatic enqueue.
  document.addEventListener('click',e=>{try{
    if(!e.isTrusted||!window.ReiVexMedia||!frame.known||!frame.allowed)return;
    // Web Components retarget clicks crossing a Shadow DOM boundary. The real
    // clicked control is still present in composedPath(), even when e.target is
    // only the app-player-download host.
    const path=typeof e.composedPath==='function'?e.composedPath():[];
    const button=path.find(node=>node&&node.tagName==='BUTTON')||
      (e.target&&e.target.closest?e.target.closest('button'):null);
    const download=path.find(node=>node&&node.tagName==='APP-PLAYER-DOWNLOAD')||
      (button&&button.closest?button.closest('app-player-download'):null)||
      (e.target&&e.target.closest?e.target.closest('app-player-download'):null);
    if(!download||!rect(button)||adElement(download))return;
    const quality=(button.textContent||'').trim();
    const qualityHeight=quality.endsWith('p')?quality.slice(0,-1):'';
    if(qualityHeight.length<2||qualityHeight.length>4||validVideoHeight(qualityHeight)==null)return;
    const player=download.closest('media-player'),video=player&&player.querySelector('video');
    if(!video||!rect(video))return;
    const source=Array.from(video.querySelectorAll('source[src]')).find(s=>/mpegurl/i.test(s.getAttribute('type')||''));
    if(!source||badUrl(source.src))return;
    const heading=player.querySelector('h5,h1,h2'),episode=/\bT(\d+)\s*EP[.\s]*(\d+)/i.exec(player.textContent||'');
    const title=(heading?heading.textContent:document.title)+(episode?' T'+episode[1]+' Episódio '+episode[2]:'');
    message({kind:'download',url:source.src,quality,format:'hls',origin:'source',mimeHint:'application/vnd.apple.mpegurl',title});
    e.preventDefault();e.stopImmediatePropagation();
  }catch(e){}},true);
  ['pointerdown','keydown'].forEach(name=>document.addEventListener(name,e=>{try{
    if(!e.isTrusted)return;
    const path=typeof e.composedPath==='function'?e.composedPath():[e.target];
    const v=path.find(node=>node&&node.tagName==='VIDEO');
    if(v){rememberInteraction(v);schedule();}
  }catch(_){ }},true));
  document.addEventListener('play',e=>{try{
    if(e.isTrusted&&navigator.userActivation&&navigator.userActivation.isActive)
      rememberInteraction(e.target);
  }catch(_){ }},true);
  document.addEventListener('loadstart',event=>{
    // A secondary player or an ad can start loading while the chosen video
    // continues. Only invalidate the selected player's matching evidence.
    if(event.target===lastPlayer){clear();manifests.clear();masters.clear();directMedia.clear();}
    schedule();
  },true);
  ['loadedmetadata','durationchange','play','pause','timeupdate','emptied'].forEach(event=>document.addEventListener(event,schedule,true));
  document.addEventListener('DOMContentLoaded',()=>{window.__reiScanPlayers();new MutationObserver(schedule).observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['src','href','download','type','label','value','class','style','data-src','data-url','data-file','data-video','data-source','data-hls','data-mpd','data-quality','data-res']});},{once:true});
  window.addEventListener('resize',schedule);window.addEventListener('scroll',schedule);
  if(parent!==window)parent.postMessage({type:'REI_FRAME_REQUEST'},'*');
})();
    """.trimIndent()
}
}/.test(raw)?raw+'p':String(label||''))+' '+String(url||'');
    let m=/(?:^|[^0-9])(\d{2,4})\s*p(?:[^a-z]|$)/i.exec(text);
    let height=m?validVideoHeight(m[1]):null;if(height)return height+'p';
    m=/(\d{2,4})\s*[x×]\s*(\d{2,4})(?:[^0-9]|$)/i.exec(text);
    height=m?validVideoHeight(m[2]):null;if(height)return height+'p';
    m=/(?:quality|label|resolution|res|height|q)["']?\s*[=:/_-]\s*["']?(\d{2,4})(?:p)?(?:[^0-9]|$)/i.exec(text);
    height=m?validVideoHeight(m[1]):null;if(height)return height+'p';
    try{
      const parsed=new URL(String(url||''),location.href);
      for(const key of ['quality','resolution','res','height','q','label']){
        const value=parsed.searchParams.get(key)||'';
        m=/(?:^|[^0-9])(\d{2,4})\s*p?(?:[^0-9]|$)/i.exec(value);
        height=m?validVideoHeight(m[1]):null;if(height)return height+'p';
      }
      m=/(?:^|[-_/])(\d{2,4})\s*p?(?:[-_/]|\.(?:m3u8|mp4|webm)(?:[?#]|$))/i.exec(parsed.pathname);
      height=m?validVideoHeight(m[1]):null;
    }catch(e){}
    return height?height+'p':'Qualidade não informada';
  };
  const sendOption=(raw,label,origin,separateAudio=false,mimeHint='',masterUrl='',estimatedBytes=0)=>{try{
    if(!frame.known||!frame.allowed)return;
    const target=new URL(raw,location.href),url=target.href;
    if(target.username||target.password||transportFragment(target))return;
    const hint=cleanMime(mimeHint);
    const format=(origin==='source-audio'&&supportedAudio(hint)?'audio':mediaFormat(url))||
      (hint.includes('mpegurl')?'hls':hint.includes('dash+xml')?'dash':
        hint.startsWith('video/')?'video':supportedAudio(hint)?'audio':origin==='visible-video'?'video':'');
    if(!format||badUrl(url)||url.length>16384)return;
    const quality=qualityFrom(label,url);
    const resolvedHint=hint||(format==='video'?'video/mp4':'');
    const key=url+'|'+quality+'|'+masterUrl+'|'+estimatedBytes,now=Date.now();
    if(emittedOptions.get(key)&&now-emittedOptions.get(key)<4000)return;
    if(emittedOptions.size>=96)emittedOptions.clear();
    emittedOptions.set(key,now);
    message({kind:'option',url,quality,format,origin,separateAudio:!!separateAudio,mimeHint:resolvedHint,masterUrl,estimatedBytes});
  }catch(e){}};
  const qualityContext=snippet=>{
    const values=Array.from((snippet||'').matchAll(/(?:label|quality|resolution|res|height)["']?\s*[:=]\s*["']?\s*(\d{2,4})\s*p?/gi),m=>{
      const height=validVideoHeight(m[1]);return height?height+'p':'';
    }).filter(Boolean);
    const unique=Array.from(new Set(values));return unique.length===1?unique[0]:'';
  };
  const qualityInEntry=(text,start,end)=>{
    const open=text.lastIndexOf('{',start),close=text.indexOf('}',end);
    if(open>=0&&close>=end&&close-open<=4096){
      const quality=qualityContext(text.slice(open,close+1));if(quality)return quality;
    }
    return qualityContext(text.slice(Math.max(0,start-160),Math.min(text.length,end+160)));
  };
  const emitEmbedded=(raw,label='',mimeHint='',estimatedBytes=0)=>{try{
    const url=String(raw||'').replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
    const hint=String(mimeHint||'').toLowerCase(),format=mediaFormat(url)||
      (hint.includes('mpegurl')?'hls':hint.includes('dash+xml')?'dash':hint.startsWith('video/')?'video':
        qualityFrom(label,url)!=='Qualidade não informada'?'video':'');
    if(!format)return;
    const quality=qualityFrom(label,url);
    if(format==='video'&&quality==='Qualidade não informada')return;
    sendOption(url,label||quality,'source',false,hint||
      (format==='hls'?'application/vnd.apple.mpegurl':format==='dash'?'application/dash+xml':'video/mp4'),'',estimatedBytes);
  }catch(e){}};
  const explicitSize=value=>{try{
    if(!value||typeof value!=='object'||Array.isArray(value))return 0;
    for(const key of Object.keys(value).slice(0,100)){
      const normalized=key.replace(/[_-]/g,'').toLowerCase();
      if(!/^(filesize|filesizebytes|contentsize|contentlength|totalsize|totalbytes|bytes|size)$/.test(normalized))continue;
      const raw=value[key];let bytes=0;
      if(typeof raw==='number'&&Number.isFinite(raw))bytes=raw;
      else if(typeof raw==='string'){
        const match=/^\s*(\d+(?:[.,]\d+)?)\s*(B|KB|MB|GB|TB|KiB|MiB|GiB|TiB)?\s*$/i.exec(raw);
        if(match){const n=Number(match[1].replace(',','.')),unit=(match[2]||'B').toLowerCase();
          const factor={b:1,kb:1000,mb:1e6,gb:1e9,tb:1e12,kib:1024,mib:1048576,gib:1073741824,tib:1099511627776}[unit]||1;
          bytes=n*factor;}
      }
      if(Number.isFinite(bytes)&&bytes>=1048576&&bytes<=2*1024*1024*1024*1024)return Math.round(bytes);
    }
  }catch(e){}return 0;};
  const scanStructured=(root,inherited='',mimeHint='')=>{try{
    const state={visited:0,emitted:0,seen:new Set()};
    const walk=(value,quality,mime,depth,inheritedBytes=0)=>{
      if(depth>10||state.visited++>=1800||state.emitted>=48||value==null)return;
      if(typeof value==='string'){
        const normalized=value.replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
        if(mediaFormat(normalized)||(mime&&/^(?:https?:|\/\/|\/|\.\.?\/)/i.test(normalized))){
          const key=normalized+'|'+quality;if(!state.seen.has(key)){state.seen.add(key);emitEmbedded(normalized,quality,mime,inheritedBytes);state.emitted++;}
        }else if(normalized.length<=65536&&/^\s*[\[{]/.test(normalized)){
          try{walk(JSON.parse(normalized),quality,mime,depth+1,inheritedBytes);}catch(e){}
        }
        return;
      }
      if(Array.isArray(value)){value.slice(0,160).forEach(item=>walk(item,quality,mime,depth+1,inheritedBytes));return;}
      if(typeof value!=='object')return;
      const localBytes=explicitSize(value)||inheritedBytes;
      let localMime=mime;const qualityValues=[];
      Object.keys(value).slice(0,100).forEach(key=>{
        const val=value[key],normalizedKey=key.replace(/[_-]/g,'').toLowerCase();
        if(/^(?:label|quality|resolution|res|height)$/.test(normalizedKey)&&['string','number'].includes(typeof val)){
          const q=qualityFrom(key+':'+String(val),'');if(q!=='Qualidade não informada')qualityValues.push(q);
        }
        if(/^(?:type|mime|mimetype|contenttype)$/.test(normalizedKey)&&typeof val==='string'&&/(?:video\/|mpegurl|dash\+xml)/i.test(val))localMime=val;
      });
      const unique=Array.from(new Set(qualityValues)),current=(unique.length===1?unique[0]:'')||quality;
      Object.keys(value).slice(0,100).forEach(key=>{
        const child=value[key],normalizedKey=key.replace(/[_-]/g,'').toLowerCase(),keyQuality=qualityFrom(key,'');
        if(typeof child==='string'&&(/^(?:src|file|url|source|stream|manifest|playlist|hls|dash|video|media|link|srcurl|videourl|sources|files|renditions|variants|tracks)$/.test(normalizedKey)||keyQuality!=='Qualidade não informada')){
          const normalized=child.replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
          const sourceKey=/^(?:src|file|url|source|stream|manifest|playlist|hls|dash|video|media|link|srcurl|videourl|sources|files|renditions|variants|tracks)$/.test(normalizedKey);
          if(mediaFormat(normalized)||localMime||(sourceKey&&qualityFrom(keyQuality!=='Qualidade não informada'?keyQuality:current,'')!=='Qualidade não informada'))
            walk(normalized,keyQuality!=='Qualidade não informada'?keyQuality:current,localMime,depth+1,localBytes);
        }else if(typeof child==='object'&&child!==null)walk(child,current,localMime,depth+1,localBytes);
      });
    };
    walk(root,inherited,mimeHint,0);
  }catch(e){}};
  const scanTextForSources=raw=>{try{
    if(typeof raw!=='string'||!raw||raw.length>1048576)return;
    try{scanStructured(JSON.parse(raw));}catch(e){}
    const text=raw.replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
    const pattern=/(?:https?:\/\/|\/\/|\/)[^"'\\\s<>]{1,1536}?\.(?:m3u8|mpd|mp4|mkv|webm|mov|m4v|ts|m2ts)(?:\?[^"'\\\s<>]{0,2048})?/gi;
    let match,count=0;
    while((match=pattern.exec(text))&&count++<48){
      const quality=qualityInEntry(text,match.index,pattern.lastIndex);
      emitEmbedded(match[0],quality);
    }
    // Extensionless signed player URLs only pass when the page exposes both a
    // source field and an explicit quality label nearby.
    const declared=/(?:"|')?(?:src|file|url|source|stream|playlist|hls|dash|videoUrl|srcUrl)(?:"|')?\s*[:=]\s*(?:"|')((?:https?:)?\/\/[^"'\\\s<>]{8,2048})(?:"|')/gi;
    let entry,declaredCount=0;
    while((entry=declared.exec(text))&&declaredCount++<48){
      const quality=qualityInEntry(text,entry.index,declared.lastIndex);
      if(quality)emitEmbedded(entry[1],quality);
    }
  }catch(e){}};
  // A response branch is optional observation. Never queue cloned bodies or let
  // unrelated JSON responses use the slots reserved for media manifests.
  const mediaReads={active:0,limit:3}, metadataReads={active:0,limit:2};
  const readObservedText=async(response,limit,pool,consume)=>{let reader,timer,complete=false,expired=false;
    if(pool.active>=pool.limit)return;
    pool.active++;
    try{
      const clone=response.clone();if(!clone.body||!clone.body.getReader)return;
      reader=clone.body.getReader();
      const cancel=()=>{try{Promise.resolve(reader.cancel()).catch(()=>{});}catch(e){}};
      timer=setTimeout(()=>{if(!complete){expired=true;cancel();}},5000);
      const decoder=new TextDecoder();let text='',bytes=0;
      while(!expired){
        const part=await reader.read();if(expired)return;if(part.done)break;
        bytes+=part.value.byteLength;
        if(bytes>limit){cancel();return;}
        text+=decoder.decode(part.value,{stream:true});
      }
      if(expired)return;
      complete=true;
      consume(text+decoder.decode());
    }catch(e){}finally{
      complete=true;
      if(timer!==undefined)clearTimeout(timer);
      try{if(reader)reader.releaseLock();}catch(e){}
      pool.active--;
    }
  };
  const readSmallText=(response,limit,pool=metadataReads)=>readObservedText(response,limit,pool,scanTextForSources);
  const downloadableExtension=path=>/\.(?:zip|rar|7z|tar|gz|bz2|xz|zst|tgz|pdf|epub|doc|docx|xls|xlsx|ppt|pptx|odt|ods|odp|rtf|txt|csv|md|apk|apks|apkm|xapk|aab|exe|msi|dmg|deb|rpm|jar|iso|srt|ass|ssa|vtt|ttml|png|jpe?g|webp|gif|avif|hei[cf]|bmp|svg|tiff?|ico|mp4|mkv|webm|mov|avi|wmv|flv|3gp|m4v|mpeg|mpg|mp3|m4a|aac|ogg|oga|opus|wav|flac|aiff?|wma|m3u8|mpd)${'$'}/i.exec(path)?.[0]?.slice(1).toLowerCase();
  const offerDownloadLink=(anchor,explicit,visibleOnly=false)=>{try{
    const url=new URL(anchor.getAttribute('href'),location.href);
    if(url.username||url.password||badUrl(url.href)||url.href.length>16384)return false;
    const ext=downloadableExtension(url.pathname);
    const leaf=url.pathname.split('/').pop()||'';
    const declared=leaf&&!leaf.includes('.')?cleanMime(anchor.getAttribute('type')):'';
    // A type attribute is only a suggestion for an extensionless URL.
    // Existing extension and download handling remain independent of the hint.
    const documentMime=declared==='application/pdf'||declared==='application/epub+zip'?declared:'';
    if(!explicit&&!ext&&!documentMime)return false;
    if(adElement(anchor)||!((explicit||visibleOnly)?rect(anchor):renderedBox(anchor)))return false;
    const audioMime=ext&&Object.prototype.hasOwnProperty.call(audioTypes,ext)?audioTypes[ext]:'';
    const mimeHint = documentMime || audioMime;
    const format=mediaFormat(url.href)||(audioMime?'audio':'file');
    const key='anchor|'+url.href,now=Date.now();
    if(emittedOptions.has(key)&&now-emittedOptions.get(key)<4000)return false;
    if(emittedOptions.size>=96)emittedOptions.clear();
    emittedOptions.set(key,now);
    message({kind:'option',url:url.href,quality:qualityFrom('',url.href),format,origin:'download-link',mimeHint});
    return true;
  }catch(e){return false}};
  // Only the top page receives automatic, bounded discovery of explicitly
  // labelled direct links; the picker still performs the broader scan.
  let intentAnchorScanPending=false;
  const runIntentAnchorScan=()=>{
    intentAnchorScanPending=false;lastIntentAnchorScan=Date.now();
    const anchors=document.links||document.querySelectorAll('a[href]');
    let found=0;
    for(let i=0;i<anchors.length&&i<96&&found<12;i++){
      const anchor=anchors[i];
      if(anchor.tagName!=='A'||anchor.getAttribute('download')!==null)continue;
      const rel=String(anchor.getAttribute('rel')||'').toLowerCase().split(/\s+/);
      const labelled=[anchor.getAttribute('aria-label'),anchor.getAttribute('title'),anchor.textContent]
        .some(text=>/^(?:baixar|baixe|download|descarregar)(?!\w)/i.test(String(text||'').trim().slice(0,80)));
      if((labelled||rel.includes('download'))&&offerDownloadLink(anchor,false,true))found++;
    }
  };
  const scheduleIntentAnchorScan=()=>{
    if(intentAnchorScanPending)return;
    const remaining=1500-(Date.now()-lastIntentAnchorScan);
    if(remaining<=0)runIntentAnchorScan();
    else {intentAnchorScanPending=true;setTimeout(runIntentAnchorScan,remaining);}
  };
  const scanOptions=(prepareMasters=false)=>{try{
    if(!frame.known||!frame.allowed)return;
    const visible=mediaVideos().filter(v=>{
      const r=rect(v);return r&&!adElement(v)&&((r.width>=200&&r.height>=110)||playerEvidence(v,r)===2);
    }).slice(0,8);
    if(window.__reiSubtitlesEnabled && window===window.top) {
      const tracks=visible.flatMap(v=>Array.from(v.querySelectorAll('track[src]'))).slice(0,24);
      for(const t of tracks) try {
        if(!/^(subtitles|captions)$/i.test(t.kind))continue;
        const url=new URL(t.src,location.href);
        if(!/\.(vtt|srt|ass|ssa|ttml)$/i.test(url.pathname)||badUrl(url.href))continue;
        const key='subtitle:'+url.href, now=Date.now();
        if(emittedOptions.has(key)&&now-emittedOptions.get(key)<4000)continue;
        if(emittedOptions.size>=96&&!emittedOptions.has(key))emittedOptions.delete(emittedOptions.keys().next().value);
        emittedOptions.set(key,now);
        message({kind:'option',url:url.href,format:'subtitle',origin:'subtitle-track',
          quality:String(t.label||t.srclang||'Legenda').slice(0,48)});
      }catch(e){}
    }
    const sources=new Set(),pendingMasters=new Set();
    const offer=(raw,label,origin,mimeHint='')=>{try{
      if(!raw)return;
      const url=new URL(raw,location.href).href;
      const hint=String(mimeHint||'').toLowerCase();
      const format=mediaFormat(url)||
        (hint.includes('mpegurl')?'hls':hint.includes('dash+xml')?'dash':hint.startsWith('video/')?'video':
          qualityFrom(label,url)!=='Qualidade não informada'&&['source','quality-link'].includes(origin)?'video':'');
      if(!format&&origin!=='visible-video')return;
      if(badUrl(url))return;
      sources.add(url);
      if(format==='hls')pendingMasters.add(url);
      sendOption(url,label,origin,false,hint);
    }catch(e){}};
    // Many pages keep every rendition in an inline player configuration and
    // only attach the selected rendition to <video> after Play. Read bounded,
    // already-loaded page data without executing scripts or interacting with
    // the player. Require a media URL and, for direct files, a nearby quality
    // label so unrelated links in scripts are not offered as downloads.
    if(prepareMasters||Date.now()-lastEmbeddedScan>=1500){
      lastEmbeddedScan=Date.now();
      let scriptBudget=0;
      Array.from(document.scripts).slice(0,64).forEach(script=>{
        let text=script.textContent||'';
        const jsonScript=/(?:application|text)\/(?:[a-z0-9.+-]*\+)?json/i.test(script.type||'');
        if(!text||text.length>131072||scriptBudget+text.length>524288||
          (!jsonScript&&!/(?:\.m3u8|\.mpd|\.mp4|\.mkv|\.webm|\.m4v)/i.test(text)))return;
        scriptBudget+=text.length;
        if(jsonScript){try{scanStructured(JSON.parse(text));}catch(e){}}
        text=text.replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
        const pattern=/(?:https?:\/\/|\/\/|\/)[^"'\\\s<>]{1,1536}?\.(?:m3u8|mpd|mp4|mkv|webm|mov|m4v|ts|m2ts)(?:\?[^"'\\\s<>]{0,2048})?/gi;
        let match,count=0;
        while((match=pattern.exec(text))&&count++<48){
          emitEmbedded(match[0],qualityInEntry(text,match.index,pattern.lastIndex));
        }
      });
      // Resource Timing also sees manifests/files loaded by page scripts and
      // players that do not use fetch/XHR. A master playlist is useful even
      // before the video element is mounted; its renditions are expanded after
      // the user explicitly requests intelligent download.
      try{
        performance.getEntriesByType('resource').slice(-160).forEach(entry=>{
          const url=entry&&entry.name||'',format=mediaFormat(url);
          if(format==='hls'||format==='dash')emitEmbedded(url,'');
          else if(format==='video'&&/\.(?:mp4|mkv|webm|mov|m4v)(?:[?#]|$)/i.test(url)&&
            qualityFrom('',url)!=='Qualidade não informada')emitEmbedded(url,'');
        });
      }catch(e){}
      // Some embeds store rendition URLs in page markup instead of script
      // blocks or data attributes. Inspect only the bounded loaded document.
      try{
        const markup=document.documentElement&&document.documentElement.outerHTML||'';
        if(markup.length<=1048576)scanTextForSources(markup);
      }catch(e){}
    }
    visible.forEach(v=>{
      offer(v.currentSrc||v.src,v.getAttribute('data-quality')||v.getAttribute('data-res')||(v.readyState>=1&&v.videoHeight?v.videoHeight+'p':''),'visible-video');
      v.querySelectorAll('source[src]').forEach(source=>{
        offer(source.src,source.getAttribute('label')||source.getAttribute('res')||
          source.getAttribute('data-quality')||source.getAttribute('size')||'','source',
          source.getAttribute('type')||'');
      });
    });
    // Native audio elements can declare a real source without a fetch/XHR or
    // a file extension. Offer visible players' sources without loading them.
    Array.from(document.querySelectorAll('audio')).slice(0,16).forEach(audio=>{
      if(adElement(audio)||!rect(audio))return;
      const offerAudio=(raw,type)=>{try{
        if(!raw)return;
        const url=new URL(raw,location.href);
        const ext=/\.([a-z0-9]+)$/i.exec(url.pathname)?.[1]?.toLowerCase();
        const mime=cleanMime(type)||(ext&&Object.prototype.hasOwnProperty.call(audioTypes,ext)?audioTypes[ext]:'');
        if(supportedAudio(mime))sendOption(url.href,'','source-audio',false,mime);
      }catch(e){}};
      offerAudio(audio.currentSrc||audio.src,audio.getAttribute('type'));
      Array.from(audio.querySelectorAll('source[src]')).slice(0,8).forEach(source=>
        offerAudio(source.src,source.getAttribute('type')));
    });
    if(!prepareMasters&&parent===window)scheduleIntentAnchorScan();
    // The picker still discovers unlabelled direct links below the fold.
    if(prepareMasters){
      const anchors=document.querySelectorAll('a[href]');
      let found=0;
      for(let i=0;i<anchors.length&&i<512&&found<64;i++){
        if(offerDownloadLink(anchors[i],false))found++;
      }
    }
    Array.from(document.querySelectorAll('a[download][href]')).slice(0,64)
      .forEach(anchor=>offerDownloadLink(anchor,true));
    // Inspect declared source attributes even when a site has not created its
    // <video> element yet. Limit the scan and reject ad-marked subtrees.
    Array.from(document.querySelectorAll('video,source,[data-src],[data-url],[data-file],[data-video],[data-hls],[data-mpd],[data-source],[data-quality][href],a[download][href]'))
      .slice(0,240).forEach(node=>{
        if(adElement(node))return;
        const mediaNode=node.matches('video,source')||!!node.closest('.jwplayer,.video-js,.plyr,.fluid_video_wrapper,.clappr,.artplayer-app,.dplayer,.shaka-video-container,[data-player]');
        const declared=node.matches('[data-quality],[data-res],[data-file],[data-video],[data-hls],[data-mpd],[data-source],source,video,a[download]');
        if(!mediaNode&&!declared)return;
        const raw=node.getAttribute('src')||node.getAttribute('data-src')||node.getAttribute('data-url')||
          node.getAttribute('data-file')||node.getAttribute('data-video')||node.getAttribute('data-hls')||
          node.getAttribute('data-mpd')||node.getAttribute('data-source')||node.getAttribute('href');
        if(!raw)return;
        const label=node.getAttribute('label')||node.getAttribute('data-quality')||node.getAttribute('data-res')||
          node.getAttribute('res')||node.getAttribute('size')||node.textContent||'';
        offer(raw,label,'quality-link',node.getAttribute('type')||node.getAttribute('data-type')||'');
      });
    // Read the existing player's declared renditions, including closed quality
    // menus. Never click controls or manufacture a URL by replacing 720 with 360.
    const playerRoots=new Set();
    visible.forEach(v=>{
      const root=v.closest('.jwplayer,.video-js,.plyr,.fluid_video_wrapper,.clappr,.artplayer-app,.dplayer,.shaka-video-container,[data-player]')||v.parentElement;
      if(root&&!adElement(root))playerRoots.add(root);
    });
    Array.from(document.querySelectorAll('.jwplayer,.video-js,.plyr,.fluid_video_wrapper,.clappr,.artplayer-app,.dplayer,.shaka-video-container,[data-player]'))
      .slice(0,32).forEach(root=>{const r=rect(root);if(r&&r.width>=180&&r.height>=90&&!adElement(root))playerRoots.add(root);});
    Array.from(playerRoots).slice(0,32).forEach(root=>{
      const declared=(raw,label,type='')=>offer(raw,label,'source',type||'video/mp4');
      root.querySelectorAll('video[src],source[src],[data-src],[data-url],[data-file],[data-video],[data-hls],[data-mpd],[data-source],select option[value]')
        .forEach(node=>{
          const raw=node.getAttribute('src')||node.getAttribute('data-src')||node.getAttribute('data-url')||
            node.getAttribute('data-file')||node.getAttribute('data-video')||node.getAttribute('data-hls')||
            node.getAttribute('data-mpd')||node.getAttribute('data-source')||node.getAttribute('value');
          if(!raw||!/^https?:|^\/|^\.\.\//i.test(raw))return;
          // Unlike <source>, controls must carry an explicit quality label.
          const label=node.getAttribute('label')||node.getAttribute('data-quality')||node.getAttribute('data-res')||node.getAttribute('res')||node.getAttribute('size')||node.textContent||'';
          if(node.tagName!=='SOURCE'&&qualityFrom(label,'')==='Qualidade não informada')return;
          declared(raw,label,node.getAttribute('type')||'');
        });
      try{
        if(root.classList.contains('jwplayer')&&typeof window.jwplayer==='function'){
          const player=window.jwplayer(root.id),entry=player.getPlaylistItem();
          if(entry&&Array.isArray(entry.sources))entry.sources.slice(0,32).forEach(source=>
            declared(source.file,source.label||source.height||'',source.type&&source.type.includes('/')?source.type:''));
        }
      }catch(e){}
      try{
        if(root.classList.contains('video-js')&&window.videojs&&window.videojs.getPlayer){
          const player=window.videojs.getPlayer(root.id);
          if(player&&player.currentSources)player.currentSources().slice(0,32).forEach(source=>
            declared(source.src,source.label||source.res||source.height||'',source.type||''));
          if(player&&player.options_)scanStructured(player.options_);
          if(player&&player.qualityLevels){
            const levels=player.qualityLevels();
            if(levels&&levels.length)scanStructured(Array.from(levels));
            else if(levels&&levels.levels_)scanStructured(levels.levels_);
          }
        }
      }catch(e){}
      // Common player wrappers expose their active engine or source list on
      // the player node. Read known configuration fields without invoking
      // player controls or enumerating unrelated globals.
      try{
        const video=root.querySelector('video');
        const api=[root.player,root.__player,root._player,root.art,root.artplayer,
          root.dp,root.clappr,root.hls,root.__hls,video&&video.hls,video&&video.__hls,
          video&&video.player,video&&video.__player].filter(Boolean);
        api.slice(0,8).forEach(instance=>{
          const config={};
          ['sources','levels','qualities','options','option','config','playlist','currentSources'].forEach(key=>{
            try{const value=instance[key];if(typeof value==='function'){
              const result=value.call(instance);if(result)config[key]=result;
            }else if(value!=null)config[key]=value;}catch(e){}
          });
          try{if(typeof instance.getPlaylistItem==='function')config.playlistItem=instance.getPlaylistItem();}catch(e){}
          try{if(typeof instance.getQualities==='function')config.qualities=instance.getQualities();}catch(e){}
          scanStructured(config);
        });
      }catch(e){}
    });
    // Explicit quality controls can expose all renditions before Play. Accept
    // only media links that belong to visible controls, never arbitrary hrefs.
    // Direct links/quality controls are useful even on a page that has not
    // mounted its player yet. Each control must itself be visible and the URL
    // must identify a supported media representation.
    Array.from(document.querySelectorAll('[data-quality][data-src],[data-res][data-url],a[download][href]'))
      .slice(0,80).forEach(control=>{
        const r=rect(control);
        if(!r||adElement(control))return;
        offer(control.getAttribute('data-src')||control.getAttribute('data-url')||
          control.getAttribute('href'),
          control.getAttribute('data-quality')||control.getAttribute('data-res')||
          control.textContent||'','quality-link');
      });
    // A direct file request may precede loadedmetadata. Offer it only after
    // the page has exactly one visible, full-duration player.
    const recentDirect=Array.from(directMedia.values())
      .filter(m=>Date.now()-m.time<20000&&!badUrl(m.url));
    if(visible.length===1 && recentDirect.length===1 &&
      playerEvidence(visible[0],rect(visible[0]))>0)
      sendOption(recentDirect[0].url,
        visible[0].getAttribute('data-quality')||(visible[0].videoHeight?visible[0].videoHeight+'p':''),'visible-video',
        false,recentDirect[0].mime);
    const recent=Array.from(masters.values()).filter(m=>Date.now()-m.time<60000);
    recent.forEach(master=>{
      const related=sources.has(master.url)||
        master.children.some(child=>sources.has(child.url))||
        (visible.length===1&&recent.length===1);
      if(!related)return;
      master.children.forEach(child=>{
        const vod=manifests.get(child.url),playing=visible[0];
        const duration=vod?vod.duration:(visible.length===1&&playerEvidence(playing,rect(playing))>0?playing.duration:0);
        const estimate=child.bandwidth>0&&duration>0?Math.round(child.bandwidth*duration/8):0;
        sendOption(child.url,child.quality,'master',child.audio,'application/vnd.apple.mpegurl',master.url,estimate);
      });
    });
    // Only on an explicit toolbar request: inspect declared playlists, including
    // a different CDN origin. Fetch still enforces CORS; native discovery can
    // read the same declared playlist using the downloader's HTTP policy.
    if(prepareMasters){
      Array.from(pendingMasters).filter(url=>{
        try{return /^https?:$/.test(new URL(url).protocol)&&!masters.has(url);}catch(e){return false;}
      }).slice(0,4).forEach(async url=>{
        const ctl=new AbortController(),abort=setTimeout(()=>ctl.abort(),3000);
        try{
          const result=await fetch(url,{credentials:'same-origin',signal:ctl.signal});
          if(!result.ok)return;
          const size=Number(result.headers.get('content-length')||0);
          if(size>1048576)return;
          const text=await result.text();
          if(text.length<=1048576)inspect(url,text);
        }catch(e){}finally{clearTimeout(abort);}
      });
    }
  }catch(e){}};
  const scan=()=>{try{
    if(!frame.known||(!frame.allowed&&!frame.interactionAllowed)){clear();return;}
    const players=mediaVideos().map(v=>{const r=rect(v);return {v,r,rank:playerEvidence(v,r)};})
      .filter(p=>p.rank>0);
    players.sort((a,b)=>b.rank-a.rank||
      (b.r.width*b.r.height*(b.v.paused?1:1.5))-(a.r.width*a.r.height*(a.v.paused?1:1.5)));
    const p=players[0];if(!p){clear();return;}
    const v=p.v;let url=v.currentSrc||v.src,source='video';
    if(!/^https?:/i.test(url||'')){
      const now=Date.now(),matching=Array.from(manifests.values())
        .filter(m=>now-m.time<60000&&matchesDuration(v.duration,m.duration));
      matching.sort((a,b)=>b.time-a.time);
      if(matching.length===1){
        url=matching[0].url;source='hls';
      }else{
        // With a visible MSE/blob player, prefer a single recent MP4 response
        // captured from its own fetch/XHR traffic. Never infer arbitrary links.
        const direct=Array.from(directMedia.values())
          .filter(m=>now-m.time<20000&&!badUrl(m.url));
        if(direct.length!==1){clear();return;}
        url=direct[0].url;source='video';
      }
    }
    if(badUrl(url)){clear();return;}
    const key=url+'|'+v.videoWidth+'|'+v.videoHeight+'|'+v.duration+'|'+p.rank;
    if(key===lastKey&&Date.now()-lastSent<5000)return;
    lastKey=key;lastSent=Date.now();lastPlayer=v;message({kind:'player',url,source,userEngaged:p.rank===2,duration:v.duration,width:v.videoWidth,height:v.videoHeight,renderedWidth:Math.min(p.r.width,frame.width),renderedHeight:Math.min(p.r.height,frame.height)});
  }catch(e){clear();}};
  const rememberManifestSegments=(manifestUrl,text)=>{try{
    let awaitingSegment=false,count=0;
    for(const line of String(text||'').split(/\r?\n/).slice(0,8192)){
      const value=line.trim();
      if(/^#EXTINF:/i.test(value)){awaitingSegment=true;continue;}
      if(!awaitingSegment||!value||value.startsWith('#'))continue;
      awaitingSegment=false;
      try{
        const segment=new URL(value,manifestUrl);
        if(!/^https?:$/.test(segment.protocol)||segment.username||segment.password||segment.href.length>4096||!/\.ts$/i.test(segment.pathname))continue;
        segment.hash='';
        const key=segment.href;
        if(hlsSegments.size>=2048&&!hlsSegments.has(key))hlsSegments.delete(hlsSegments.keys().next().value);
        hlsSegments.set(key,Date.now());
        if(++count>=2048)break;
      }catch(e){}
    }
  }catch(e){}};
  const inspect=(raw,text)=>{try{
    const url=new URL(raw,location.href).href;if(badUrl(url)||typeof text!=='string'||text.length>1048576||!text.trimStart().startsWith('#EXTM3U'))return;
    rememberManifestSegments(url,text);
    // A playlist can be fetched before any <video> exists. Forward the
    // confirmed manifest itself so native discovery can expand its variants.
    emitEmbedded(url,'','application/vnd.apple.mpegurl');
    if(text.includes('#EXT-X-STREAM-INF:')){
      const lines=text.split(/\r?\n/),links=[];
      for(let i=0;i<lines.length;i++)if(lines[i].startsWith('#EXT-X-STREAM-INF:')){
        const info=lines[i],resolution=/RESOLUTION=(\d+)x(\d+)/i.exec(info);
        const audio=/(?:^|,)AUDIO=/i.test(info);
        for(let j=i+1;j<lines.length;j++)if(lines[j].trim()&&!lines[j].startsWith('#')){
          links.push({url:new URL(lines[j].trim(),url).href,
            quality:resolution?resolution[2]+'p':qualityFrom('',new URL(lines[j].trim(),url).href),audio,
            bandwidth:Number((/(?:^|,)AVERAGE-BANDWIDTH=(\d+)/i.exec(info.substring(info.indexOf(':')+1))||/(?:^|,)BANDWIDTH=(\d+)/i.exec(info.substring(info.indexOf(':')+1))||[])[1])||0});
          break;
        }
      }
      if(masters.size<20)masters.set(url,{url,children:links,time:Date.now()});
    }else if(text.includes('#EXT-X-ENDLIST')){
      const times=Array.from(text.matchAll(/#EXTINF:([\d.]+)/g)).map(m=>Number(m[1]));const duration=times.reduce((a,b)=>a+b,0);
      if(Number.isFinite(duration)&&duration>0&&manifests.size<30)manifests.set(url,{url,duration,time:Date.now()});
    }schedule();
  }catch(e){}};
  // Some players deliberately serve HLS as .jpg/image/jpeg. Only trust a
  // URL explicitly declared as HLS by this document's player, not random images.
  const hls=(url,type)=>/mpegurl/i.test(type||'')||/\.m3u8(?:[?#]|${'$'})/i.test(url||'')||
    Array.from(document.querySelectorAll('video source[type]')).slice(0,32).some(s=>
      s.src===url&&/mpegurl/i.test(s.getAttribute('type')||''));
  const observeDirect=(raw,type,status)=>{try{
    const mime=String(type||'').split(';')[0].trim().toLowerCase();
    if(!['video/mp4','video/webm','video/quicktime','video/x-matroska',
      'video/x-m4v','video/3gpp'].includes(mime))return;
    if(status!==200&&status!==206)return;
    const target=new URL(raw,location.href),url=target.href;
    if(target.username||target.password||transportFragment(target)||isManifestSegment(url)||badUrl(url)||url.length>16384)return;
    const players=mediaVideos().filter(v=>{
      const r=rect(v);return r&&!adElement(v)&&
        ((r.width>=200&&r.height>=110)||playerEvidence(v,r)===2)&&!(v.autoplay&&v.muted&&v.loop);
    });
    if(players.length!==1)return;
    if(directMedia.size>=20)directMedia.clear();
    directMedia.set(url,{url,time:Date.now(),mime});
    if(playerEvidence(players[0],rect(players[0]))>0)
      sendOption(url,players[0].getAttribute('data-quality')||(players[0].videoHeight?players[0].videoHeight+'p':''),
        'visible-video',false,mime);
    schedule();
  }catch(e){}};
  // Observe responses the page already fetched. Do not replay POSTs, probe
  // unknown servers, read attachment bodies or treat transport segments as files.
  const successfulGet=(status,method)=>String(method).toUpperCase()==='GET'&&(status===200||status===206);
  const headerValue=(headers,name)=>{try{
    if(!headers)return '';
    if(typeof headers.get==='function')return String(headers.get(name)||'').slice(0,512);
    if(Array.isArray(headers)){
      const pair=headers.slice(0,64).find(entry=>Array.isArray(entry)&&String(entry[0]).toLowerCase()===name);
      return pair?String(pair[1]||'').slice(0,512):'';
    }
    if(typeof headers==='object'){
      const key=Object.keys(headers).slice(0,64).find(value=>value.toLowerCase()===name);
      return key?String(headers[key]||'').slice(0,512):'';
    }
  }catch(e){}return '';};
  const fetchHeader=(input,init,name)=>{
    const headers=init&&Object.prototype.hasOwnProperty.call(init,'headers')?init.headers:input&&input.headers;
    return headerValue(headers,name);
  };
  const rangeMediaType=(accept,requestRange,status,contentRange,length)=>{try{
    if(status!==206)return '';
    const media=String(accept||'').split(',',1)[0].split(';',1)[0].trim().toLowerCase();
    if(!media.startsWith('video/')&&!media.startsWith('audio/'))return '';
    const requested=/^bytes=(\d+)-(\d*)$/i.exec(String(requestRange||'').trim());
    const returned=/^bytes (\d{1,15})-(\d{1,15})\/(\d{1,15})$/i.exec(String(contentRange||'').trim());
    if(!requested||!returned)return '';
    const start=Number(requested[1]),requestedEnd=requested[2]?Number(requested[2]):null;
    const first=Number(returned[1]),last=Number(returned[2]),total=Number(returned[3]);
    if(!Number.isSafeInteger(start)||requestedEnd!==null&&!Number.isSafeInteger(requestedEnd)||
      !Number.isSafeInteger(first)||!Number.isSafeInteger(last)||!Number.isSafeInteger(total)||
      first!==start||first>last||last>=total||(requestedEnd!==null&&last>requestedEnd)||
      !Number.isFinite(length)||length<0||(length>0&&last-first+1!==length))return '';
    return media;
  }catch(e){return '';}};
  const extensionless=path=>{const name=String(path||'').split('/').pop()||'';return !!name&&!/\.[^./]+$/.test(name);};
  const responseSize=(status,length,range)=>{
    if(status===200)return Number.isSafeInteger(length)&&length>0?length:0;
    const match=/^bytes (\d{1,15})-(\d{1,15})\/(\d{1,15})$/i.exec(String(range||'').trim());
    if(!match)return 0;
    const [,first,last,total]=match.map(Number);
    return first<=last&&last<total&&(!length||last-first+1===length)?total:0;
  };
  const observeDownloadable=(raw,type,header,status,length,range,accept='',requestRange='')=>{try{
    if(!frame.known||!frame.allowed)return;
    const url=new URL(raw,location.href),mime=cleanMime(type),
      disposition=String(header||'').slice(0,512);
    if(url.username||url.password||badUrl(url.href)||url.href.length>16384)return;
    const attachment=disposition.split(';',1)[0].trim().toLowerCase()==='attachment';
    if(!attachment&&isManifestSegment(url.href))return;
    if(!attachment&&transportFragment(url))return;
    const audio=supportedAudio(mime);
    const video=/^video\/(?:mp4|webm|quicktime|x-matroska|x-m4v|3gpp)${'$'}/i.test(mime);
    const ordinaryFile=mime==='application/pdf'||mime==='application/epub+zip'||mime==='application/zip';
    const genericResponse=!mime||mime==='application/octet-stream'||mime==='binary/octet-stream';
    const rangedType=!attachment&&!audio&&!video&&!ordinaryFile&&extensionless(url.pathname)&&genericResponse
      ?rangeMediaType(accept,requestRange,status,range,length):'';
    if(!attachment&&!audio&&!video&&!ordinaryFile&&!rangedType)return;
    const resolvedMime=rangedType||mime;
    const format=ordinaryFile?'file':mediaFormat(url.href)==='hls'?'hls':mediaFormat(url.href)==='dash'?'dash':
      audio||rangedType.startsWith('audio/')?'audio':video||rangedType.startsWith('video/')?'video':'file';
    const origin=attachment?'attachment':ordinaryFile?'response-file':rangedType?'range-media':'response-media';
    const key='response|'+url.href+'|'+format,now=Date.now();
    if(emittedOptions.has(key)&&now-emittedOptions.get(key)<4000)return;
    if(emittedOptions.size>=96)emittedOptions.clear();
    emittedOptions.set(key,now);
    const estimatedBytes=format!=='hls'&&format!=='dash'?responseSize(status,length,range):0;
    message({kind:'option',url:url.href,quality:qualityFrom('',url.href),format,origin,
      mimeHint:resolvedMime,reportedMime:mime,disposition:attachment?disposition:'',estimatedBytes});
  }catch(e){}};
  const readManifest=response=>readObservedText(response,1048576,mediaReads,text=>inspect(response.url,text));
  const fetchOriginal=window.fetch;
  if(fetchOriginal)window.fetch=function(...args){return fetchOriginal.apply(this,args).then(response=>{
    try{
      const type=response.headers.get('content-type')||'',
        length=Number(response.headers.get('content-length')||0),
        downloadable=successfulGet(response.status,args[1]?.method??args[0]?.method??'GET');
      const hlsResponse=downloadable&&hls(response.url,type),dashResponse=downloadable&&/dash\+xml/i.test(type);
      if(hlsResponse&&length<=1048576)readManifest(response);
      if(downloadable){
        observeDirect(response.url,type,response.status);
        observeDownloadable(response.url,type,response.headers.get('content-disposition'),response.status,
          length,response.headers.get('content-range'),fetchHeader(args[0],args[1],'accept'),fetchHeader(args[0],args[1],'range'));
      }
      if(dashResponse){
        emitEmbedded(response.url,'','application/dash+xml');
        if(!length||length<=1048576)readSmallText(response,1048576,mediaReads);
      }else if(downloadable&&type.toLowerCase().startsWith('video/')&&qualityFrom('',response.url)!=='Qualidade não informada')
        emitEmbedded(response.url,'',type);
      if(!hlsResponse&&!dashResponse&&(/(?:application|text)\/(?:[^;]+\+)?json/i.test(type)||
          (/^(?:text\/plain|text\/html)/i.test(type)&&/(?:api|ajax|embed|episode|player|source|stream|video)/i.test(response.url)))&&(!length||length<=262144))
        readSmallText(response,262144);
    }catch(e){}return response;
  });};
  const openOriginal=XMLHttpRequest.prototype.open,setHeaderOriginal=XMLHttpRequest.prototype.setRequestHeader,
    xhrMethods=new WeakMap(),xhrRequestHeaders=new WeakMap();
  function onXhrLoad(){
    try{
      const type=this.getResponseHeader('content-type')||'',
        downloadable=successfulGet(this.status,xhrMethods.get(this));
      if(downloadable&&(this.responseType===''||this.responseType==='text')&&hls(this.responseURL,type))
        inspect(this.responseURL,this.responseText);
      if(downloadable){
        observeDirect(this.responseURL,type,this.status);
        const requestHeaders=xhrRequestHeaders.get(this)||{};
        observeDownloadable(this.responseURL,type,this.getResponseHeader('content-disposition'),this.status,
          Number(this.getResponseHeader('content-length')||0),this.getResponseHeader('content-range'),
          requestHeaders.accept||'',requestHeaders.range||'');
      }
      if(downloadable&&/dash\+xml/i.test(type)){
        emitEmbedded(this.responseURL,'','application/dash+xml');
        if((this.responseType===''||this.responseType==='text')&&this.responseText.length<=1048576)
          scanTextForSources(this.responseText);
      }else if(downloadable&&type.toLowerCase().startsWith('video/')&&qualityFrom('',this.responseURL)!=='Qualidade não informada')
        emitEmbedded(this.responseURL,'',type);
      if(/(?:application|text)\/(?:[^;]+\+)?json/i.test(type)||
        (/^(?:text\/plain|text\/html)/i.test(type)&&/(?:api|ajax|embed|episode|player|source|stream|video)/i.test(this.responseURL))){
        if(this.responseType==='json'&&this.response)scanStructured(this.response);
        else if((this.responseType===''||this.responseType==='text')&&this.responseText.length<=262144)
          scanTextForSources(this.responseText);
      }
    }catch(e){}
  }
  XMLHttpRequest.prototype.open=function(...args){
    const result=openOriginal.apply(this,args);
    if(!xhrMethods.has(this))this.addEventListener('load',onXhrLoad);
    xhrMethods.set(this,args[0]);
    xhrRequestHeaders.set(this,{});
    return result;
  };
  if(setHeaderOriginal)XMLHttpRequest.prototype.setRequestHeader=function(name,value){
    const result=setHeaderOriginal.apply(this,arguments);
    const key=String(name||'').toLowerCase();
    if(key==='accept'||key==='range'){
      const current=xhrRequestHeaders.get(this)||{};
      const header=String(value||'').slice(0,512);
      current[key]=current[key]?(current[key]+', '+header).slice(0,512):header;
      xhrRequestHeaders.set(this,current);
    }
    return result;
  };
  window.addEventListener('message',e=>{const d=e.data;if(!d||typeof d!=='object')return;
    if(e.source===parent&&d.type==='REI_FRAME_INFO'){frame={known:!!d.known,allowed:!!d.allowed,interactionAllowed:!!d.interactionAllowed,width:Number(d.width)||0,height:Number(d.height)||0};schedule();}
    if(e.source===parent&&d.type==='REI_SCAN'){if(d.prepare)prepare();scan();scanOptions(!!d.prepare);children().forEach(f=>{try{f.contentWindow.postMessage({type:'REI_SCAN',prepare:!!d.prepare},'*')}catch(e){}});}
    if(d.type==='REI_FRAME_REQUEST')children().filter(f=>f.contentWindow===e.source).forEach(sendFrame);
  });
  // Only an explicit toolbar request asks the existing visible player to load
  // metadata. Never autoplay, click ads, or scrape arbitrary script URLs.
  const prepare=()=>{if(!frame.known||!frame.allowed)return;
    Array.from(document.querySelectorAll('video')).forEach(v=>{const r=rect(v);
      if(!r||r.width<200||r.height<110||adElement(v)||v.readyState>=1||v.autoplay&&v.muted&&v.loop)return;
      const source=v.currentSrc||v.src||(v.querySelector('source[src]')||{}).src;
      if(source&&!badUrl(source)){v.preload='metadata';if(v.networkState===0||v.networkState===3)v.load();}
    });
  };
  // Some episode pages do not create their player until the visitor presses
  // the episode's own "Watch" button. On an explicit intelligent-download
  // request, allow one narrowly-scoped, visible episode CTA to mount its
  // player. Never follow anchors, quality selectors, or ad-marked controls.
  let preflightAt=0,preflightDone=false,restorePlay=null;
  const preflight=()=>{try{
    if(window!==window.top||preflightDone||!frame.known||!frame.allowed)return false;
    const hasVisiblePlayer=Array.from(document.querySelectorAll('video')).some(v=>{
      const r=rect(v);return r&&r.width>=180&&r.height>=90&&!adElement(v)&&
        !!(v.currentSrc||v.src||v.querySelector('source[src]'));
    });
    if(hasVisiblePlayer)return false;
    const episode=/\b(?:T(?:emporada)?\s*\d+\s*)?EP(?:is[oó]dio)?[.\s_-]*\d+\b|\bepis[oó]dio\s*\d+\b|\bepisode\s*\d+\b|\bS\d{1,2}\s*E\d{1,3}\b/i;
    const action=/^(?:assistir|watch|play|reproduzir|ver\s+(?:o\s+)?(?:epis[oó]dio|ep\.?))\b/i;
    const buttons=Array.from(document.querySelectorAll('button,[role="button"],input[type="button"]')).slice(0,160);
    const target=buttons.find(button=>{
      if(button.disabled||button.closest('a')||adElement(button))return false;
      const r=rect(button);if(!r||r.width<24||r.height<16)return false;
      const label=String(button.getAttribute('aria-label')||button.getAttribute('title')||button.value||button.textContent||'').trim().replace(/\s+/g,' ');
      return label.length<=180&&action.test(label)&&episode.test(label);
    });
    if(!target)return false;
    preflightDone=true;preflightAt=Date.now()+2200;
    try{
      const prototype=window.HTMLMediaElement&&HTMLMediaElement.prototype,original=prototype&&prototype.play;
      if(original){
        const guarded=function(){
          if(Date.now()<preflightAt){try{this.autoplay=false;this.pause();}catch(e){}return Promise.resolve();}
          return original.apply(this,arguments);
        };
        prototype.play=guarded;restorePlay=()=>{try{if(prototype.play===guarded)prototype.play=original;}catch(e){};restorePlay=null;};
      }
    }catch(e){}
    const scanAndPause=()=>{
      try{Array.from(document.querySelectorAll('video')).forEach(v=>{v.autoplay=false;try{v.pause();}catch(e){}});}catch(e){}
      scan();scanOptions(true);
      children().forEach(child=>{sendFrame(child);try{child.contentWindow.postMessage({type:'REI_SCAN',prepare:true},'*')}catch(e){}});
    };
    // Re-scan as the site's event handlers attach a source asynchronously.
    [180,520,1050].forEach(delay=>setTimeout(scanAndPause,delay));
    setTimeout(()=>{
      scanAndPause();
      try{document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',code:'Escape',bubbles:true}));
        document.dispatchEvent(new KeyboardEvent('keyup',{key:'Escape',code:'Escape',bubbles:true}));}catch(e){}
      // Some custom players ignore Escape but expose an accessible close action.
      const close=Array.from(document.querySelectorAll('button,[role="button"]')).slice(0,160).find(button=>{
        const r=rect(button),label=String(button.getAttribute('aria-label')||button.getAttribute('title')||button.textContent||'').trim();
        return r&&!adElement(button)&&/^(?:fechar|close|sair do player|close player)$/i.test(label);
      });
      if(close)try{close.click();}catch(e){}
    },1450);
    setTimeout(()=>{if(restorePlay)restorePlay();preflightAt=0;preflightDone=false;scan();scanOptions(true);},2300);
    try{target.click();}catch(e){if(restorePlay)restorePlay();preflightAt=0;return false;}
    return true;
  }catch(e){if(restorePlay)restorePlay();preflightAt=0;return false;}};
  window.__reiScanPlayers=(prepareMetadata=false)=>{if(prepareMetadata){prepare();preflight();}scan();scanOptions(prepareMetadata);children().forEach(f=>{sendFrame(f);try{f.contentWindow.postMessage({type:'REI_SCAN',prepare:prepareMetadata},'*')}catch(e){}});};
  // Vidstack-based sites may remux an entire HLS video into a blob in JS.
  // Route an explicit selection through the existing native confirmation dialog
  // before that expensive browser-only flow starts. No automatic enqueue.
  document.addEventListener('click',e=>{try{
    if(!e.isTrusted||!window.ReiVexMedia||!frame.known||!frame.allowed)return;
    // Web Components retarget clicks crossing a Shadow DOM boundary. The real
    // clicked control is still present in composedPath(), even when e.target is
    // only the app-player-download host.
    const path=typeof e.composedPath==='function'?e.composedPath():[];
    const button=path.find(node=>node&&node.tagName==='BUTTON')||
      (e.target&&e.target.closest?e.target.closest('button'):null);
    const download=path.find(node=>node&&node.tagName==='APP-PLAYER-DOWNLOAD')||
      (button&&button.closest?button.closest('app-player-download'):null)||
      (e.target&&e.target.closest?e.target.closest('app-player-download'):null);
    if(!download||!rect(button)||adElement(download))return;
    const quality=(button.textContent||'').trim();
    if(!/^\d{2,4}p$/.test(quality)||validVideoHeight(quality.slice(0,-1))==null)return;
    const player=download.closest('media-player'),video=player&&player.querySelector('video');
    if(!video||!rect(video))return;
    const source=Array.from(video.querySelectorAll('source[src]')).find(s=>/mpegurl/i.test(s.getAttribute('type')||''));
    if(!source||badUrl(source.src))return;
    const heading=player.querySelector('h5,h1,h2'),episode=/\bT(\d+)\s*EP[.\s]*(\d+)/i.exec(player.textContent||'');
    const title=(heading?heading.textContent:document.title)+(episode?' T'+episode[1]+' Episódio '+episode[2]:'');
    message({kind:'download',url:source.src,quality,format:'hls',origin:'source',mimeHint:'application/vnd.apple.mpegurl',title});
    e.preventDefault();e.stopImmediatePropagation();
  }catch(e){}},true);
  ['pointerdown','keydown'].forEach(name=>document.addEventListener(name,e=>{try{
    if(!e.isTrusted)return;
    const path=typeof e.composedPath==='function'?e.composedPath():[e.target];
    const v=path.find(node=>node&&node.tagName==='VIDEO');
    if(v){rememberInteraction(v);schedule();}
  }catch(_){ }},true));
  document.addEventListener('play',e=>{try{
    if(e.isTrusted&&navigator.userActivation&&navigator.userActivation.isActive)
      rememberInteraction(e.target);
  }catch(_){ }},true);
  document.addEventListener('loadstart',event=>{
    // A secondary player or an ad can start loading while the chosen video
    // continues. Only invalidate the selected player's matching evidence.
    if(event.target===lastPlayer){clear();manifests.clear();masters.clear();directMedia.clear();}
    schedule();
  },true);
  ['loadedmetadata','durationchange','play','pause','timeupdate','emptied'].forEach(event=>document.addEventListener(event,schedule,true));
  document.addEventListener('DOMContentLoaded',()=>{window.__reiScanPlayers();new MutationObserver(schedule).observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['src','href','download','type','label','value','class','style','data-src','data-url','data-file','data-video','data-source','data-hls','data-mpd','data-quality','data-res']});},{once:true});
  window.addEventListener('resize',schedule);window.addEventListener('scroll',schedule);
  if(parent!==window)parent.postMessage({type:'REI_FRAME_REQUEST'},'*');
})();
    """.trimIndent()
}
}/.test(quality)||validVideoHeight(quality.slice(0,-1))==null)return;
    const player=download.closest('media-player'),video=player&&player.querySelector('video');
    if(!video||!rect(video))return;
    const source=Array.from(video.querySelectorAll('source[src]')).find(s=>/mpegurl/i.test(s.getAttribute('type')||''));
    if(!source||badUrl(source.src))return;
    const heading=player.querySelector('h5,h1,h2'),episode=/\bT(\d+)\s*EP[.\s]*(\d+)/i.exec(player.textContent||'');
    const title=(heading?heading.textContent:document.title)+(episode?' T'+episode[1]+' Episódio '+episode[2]:'');
    message({kind:'download',url:source.src,quality,format:'hls',origin:'source',mimeHint:'application/vnd.apple.mpegurl',title});
    e.preventDefault();e.stopImmediatePropagation();
  }catch(e){}},true);
  ['pointerdown','keydown'].forEach(name=>document.addEventListener(name,e=>{try{
    if(!e.isTrusted)return;
    const path=typeof e.composedPath==='function'?e.composedPath():[e.target];
    const v=path.find(node=>node&&node.tagName==='VIDEO');
    if(v){rememberInteraction(v);schedule();}
  }catch(_){ }},true));
  document.addEventListener('play',e=>{try{
    if(e.isTrusted&&navigator.userActivation&&navigator.userActivation.isActive)
      rememberInteraction(e.target);
  }catch(_){ }},true);
  document.addEventListener('loadstart',event=>{
    // A secondary player or an ad can start loading while the chosen video
    // continues. Only invalidate the selected player's matching evidence.
    if(event.target===lastPlayer){clear();manifests.clear();masters.clear();directMedia.clear();}
    schedule();
  },true);
  ['loadedmetadata','durationchange','play','pause','timeupdate','emptied'].forEach(event=>document.addEventListener(event,schedule,true));
  document.addEventListener('DOMContentLoaded',()=>{window.__reiScanPlayers();new MutationObserver(schedule).observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['src','href','download','type','label','value','class','style','data-src','data-url','data-file','data-video','data-source','data-hls','data-mpd','data-quality','data-res']});},{once:true});
  window.addEventListener('resize',schedule);window.addEventListener('scroll',schedule);
  if(parent!==window)parent.postMessage({type:'REI_FRAME_REQUEST'},'*');
})();
    """.trimIndent()
}
}/.test(raw)?raw+'p':String(label||''))+' '+String(url||'');
    let m=/(?:^|[^0-9])(\d{2,4})\s*p(?:[^a-z]|$)/i.exec(text);
    let height=m?validVideoHeight(m[1]):null;if(height)return height+'p';
    m=/(\d{2,4})\s*[x×]\s*(\d{2,4})(?:[^0-9]|$)/i.exec(text);
    height=m?validVideoHeight(m[2]):null;if(height)return height+'p';
    m=/(?:quality|label|resolution|res|height|q)["']?\s*[=:/_-]\s*["']?(\d{2,4})(?:p)?(?:[^0-9]|$)/i.exec(text);
    height=m?validVideoHeight(m[1]):null;if(height)return height+'p';
    try{
      const parsed=new URL(String(url||''),location.href);
      for(const key of ['quality','resolution','res','height','q','label']){
        const value=parsed.searchParams.get(key)||'';
        m=/(?:^|[^0-9])(\d{2,4})\s*p?(?:[^0-9]|$)/i.exec(value);
        height=m?validVideoHeight(m[1]):null;if(height)return height+'p';
      }
      m=/(?:^|[-_/])(\d{2,4})\s*p?(?:[-_/]|\.(?:m3u8|mp4|webm)(?:[?#]|$))/i.exec(parsed.pathname);
      height=m?validVideoHeight(m[1]):null;
    }catch(e){}
    return height?height+'p':'Qualidade não informada';
  };
  const sendOption=(raw,label,origin,separateAudio=false,mimeHint='',masterUrl='',estimatedBytes=0)=>{try{
    if(!frame.known||!frame.allowed)return;
    const target=new URL(raw,location.href),url=target.href;
    if(target.username||target.password||transportFragment(target))return;
    const hint=cleanMime(mimeHint);
    const format=(origin==='source-audio'&&supportedAudio(hint)?'audio':mediaFormat(url))||
      (hint.includes('mpegurl')?'hls':hint.includes('dash+xml')?'dash':
        hint.startsWith('video/')?'video':supportedAudio(hint)?'audio':origin==='visible-video'?'video':'');
    if(!format||badUrl(url)||url.length>16384)return;
    const quality=qualityFrom(label,url);
    const resolvedHint=hint||(format==='video'?'video/mp4':'');
    const key=url+'|'+quality+'|'+masterUrl+'|'+estimatedBytes,now=Date.now();
    if(emittedOptions.get(key)&&now-emittedOptions.get(key)<4000)return;
    if(emittedOptions.size>=96)emittedOptions.clear();
    emittedOptions.set(key,now);
    message({kind:'option',url,quality,format,origin,separateAudio:!!separateAudio,mimeHint:resolvedHint,masterUrl,estimatedBytes});
  }catch(e){}};
  const qualityContext=snippet=>{
    const values=Array.from((snippet||'').matchAll(/(?:label|quality|resolution|res|height)["']?\s*[:=]\s*["']?\s*(\d{2,4})\s*p?/gi),m=>{
      const height=validVideoHeight(m[1]);return height?height+'p':'';
    }).filter(Boolean);
    const unique=Array.from(new Set(values));return unique.length===1?unique[0]:'';
  };
  const qualityInEntry=(text,start,end)=>{
    const open=text.lastIndexOf('{',start),close=text.indexOf('}',end);
    if(open>=0&&close>=end&&close-open<=4096){
      const quality=qualityContext(text.slice(open,close+1));if(quality)return quality;
    }
    return qualityContext(text.slice(Math.max(0,start-160),Math.min(text.length,end+160)));
  };
  const emitEmbedded=(raw,label='',mimeHint='',estimatedBytes=0)=>{try{
    const url=String(raw||'').replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
    const hint=String(mimeHint||'').toLowerCase(),format=mediaFormat(url)||
      (hint.includes('mpegurl')?'hls':hint.includes('dash+xml')?'dash':hint.startsWith('video/')?'video':
        qualityFrom(label,url)!=='Qualidade não informada'?'video':'');
    if(!format)return;
    const quality=qualityFrom(label,url);
    if(format==='video'&&quality==='Qualidade não informada')return;
    sendOption(url,label||quality,'source',false,hint||
      (format==='hls'?'application/vnd.apple.mpegurl':format==='dash'?'application/dash+xml':'video/mp4'),'',estimatedBytes);
  }catch(e){}};
  const explicitSize=value=>{try{
    if(!value||typeof value!=='object'||Array.isArray(value))return 0;
    for(const key of Object.keys(value).slice(0,100)){
      const normalized=key.replace(/[_-]/g,'').toLowerCase();
      if(!/^(filesize|filesizebytes|contentsize|contentlength|totalsize|totalbytes|bytes|size)$/.test(normalized))continue;
      const raw=value[key];let bytes=0;
      if(typeof raw==='number'&&Number.isFinite(raw))bytes=raw;
      else if(typeof raw==='string'){
        const match=/^\s*(\d+(?:[.,]\d+)?)\s*(B|KB|MB|GB|TB|KiB|MiB|GiB|TiB)?\s*$/i.exec(raw);
        if(match){const n=Number(match[1].replace(',','.')),unit=(match[2]||'B').toLowerCase();
          const factor={b:1,kb:1000,mb:1e6,gb:1e9,tb:1e12,kib:1024,mib:1048576,gib:1073741824,tib:1099511627776}[unit]||1;
          bytes=n*factor;}
      }
      if(Number.isFinite(bytes)&&bytes>=1048576&&bytes<=2*1024*1024*1024*1024)return Math.round(bytes);
    }
  }catch(e){}return 0;};
  const scanStructured=(root,inherited='',mimeHint='')=>{try{
    const state={visited:0,emitted:0,seen:new Set()};
    const walk=(value,quality,mime,depth,inheritedBytes=0)=>{
      if(depth>10||state.visited++>=1800||state.emitted>=48||value==null)return;
      if(typeof value==='string'){
        const normalized=value.replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
        if(mediaFormat(normalized)||(mime&&/^(?:https?:|\/\/|\/|\.\.?\/)/i.test(normalized))){
          const key=normalized+'|'+quality;if(!state.seen.has(key)){state.seen.add(key);emitEmbedded(normalized,quality,mime,inheritedBytes);state.emitted++;}
        }else if(normalized.length<=65536&&/^\s*[\[{]/.test(normalized)){
          try{walk(JSON.parse(normalized),quality,mime,depth+1,inheritedBytes);}catch(e){}
        }
        return;
      }
      if(Array.isArray(value)){value.slice(0,160).forEach(item=>walk(item,quality,mime,depth+1,inheritedBytes));return;}
      if(typeof value!=='object')return;
      const localBytes=explicitSize(value)||inheritedBytes;
      let localMime=mime;const qualityValues=[];
      Object.keys(value).slice(0,100).forEach(key=>{
        const val=value[key],normalizedKey=key.replace(/[_-]/g,'').toLowerCase();
        if(/^(?:label|quality|resolution|res|height)$/.test(normalizedKey)&&['string','number'].includes(typeof val)){
          const q=qualityFrom(key+':'+String(val),'');if(q!=='Qualidade não informada')qualityValues.push(q);
        }
        if(/^(?:type|mime|mimetype|contenttype)$/.test(normalizedKey)&&typeof val==='string'&&/(?:video\/|mpegurl|dash\+xml)/i.test(val))localMime=val;
      });
      const unique=Array.from(new Set(qualityValues)),current=(unique.length===1?unique[0]:'')||quality;
      Object.keys(value).slice(0,100).forEach(key=>{
        const child=value[key],normalizedKey=key.replace(/[_-]/g,'').toLowerCase(),keyQuality=qualityFrom(key,'');
        if(typeof child==='string'&&(/^(?:src|file|url|source|stream|manifest|playlist|hls|dash|video|media|link|srcurl|videourl|sources|files|renditions|variants|tracks)$/.test(normalizedKey)||keyQuality!=='Qualidade não informada')){
          const normalized=child.replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
          const sourceKey=/^(?:src|file|url|source|stream|manifest|playlist|hls|dash|video|media|link|srcurl|videourl|sources|files|renditions|variants|tracks)$/.test(normalizedKey);
          if(mediaFormat(normalized)||localMime||(sourceKey&&qualityFrom(keyQuality!=='Qualidade não informada'?keyQuality:current,'')!=='Qualidade não informada'))
            walk(normalized,keyQuality!=='Qualidade não informada'?keyQuality:current,localMime,depth+1,localBytes);
        }else if(typeof child==='object'&&child!==null)walk(child,current,localMime,depth+1,localBytes);
      });
    };
    walk(root,inherited,mimeHint,0);
  }catch(e){}};
  const scanTextForSources=raw=>{try{
    if(typeof raw!=='string'||!raw||raw.length>1048576)return;
    try{scanStructured(JSON.parse(raw));}catch(e){}
    const text=raw.replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
    const pattern=/(?:https?:\/\/|\/\/|\/)[^"'\\\s<>]{1,1536}?\.(?:m3u8|mpd|mp4|mkv|webm|mov|m4v|ts|m2ts)(?:\?[^"'\\\s<>]{0,2048})?/gi;
    let match,count=0;
    while((match=pattern.exec(text))&&count++<48){
      const quality=qualityInEntry(text,match.index,pattern.lastIndex);
      emitEmbedded(match[0],quality);
    }
    // Extensionless signed player URLs only pass when the page exposes both a
    // source field and an explicit quality label nearby.
    const declared=/(?:"|')?(?:src|file|url|source|stream|playlist|hls|dash|videoUrl|srcUrl)(?:"|')?\s*[:=]\s*(?:"|')((?:https?:)?\/\/[^"'\\\s<>]{8,2048})(?:"|')/gi;
    let entry,declaredCount=0;
    while((entry=declared.exec(text))&&declaredCount++<48){
      const quality=qualityInEntry(text,entry.index,declared.lastIndex);
      if(quality)emitEmbedded(entry[1],quality);
    }
  }catch(e){}};
  // A response branch is optional observation. Never queue cloned bodies or let
  // unrelated JSON responses use the slots reserved for media manifests.
  const mediaReads={active:0,limit:3}, metadataReads={active:0,limit:2};
  const readObservedText=async(response,limit,pool,consume)=>{let reader,timer,complete=false,expired=false;
    if(pool.active>=pool.limit)return;
    pool.active++;
    try{
      const clone=response.clone();if(!clone.body||!clone.body.getReader)return;
      reader=clone.body.getReader();
      const cancel=()=>{try{Promise.resolve(reader.cancel()).catch(()=>{});}catch(e){}};
      timer=setTimeout(()=>{if(!complete){expired=true;cancel();}},5000);
      const decoder=new TextDecoder();let text='',bytes=0;
      while(!expired){
        const part=await reader.read();if(expired)return;if(part.done)break;
        bytes+=part.value.byteLength;
        if(bytes>limit){cancel();return;}
        text+=decoder.decode(part.value,{stream:true});
      }
      if(expired)return;
      complete=true;
      consume(text+decoder.decode());
    }catch(e){}finally{
      complete=true;
      if(timer!==undefined)clearTimeout(timer);
      try{if(reader)reader.releaseLock();}catch(e){}
      pool.active--;
    }
  };
  const readSmallText=(response,limit,pool=metadataReads)=>readObservedText(response,limit,pool,scanTextForSources);
  const downloadableExtension=path=>/\.(?:zip|rar|7z|tar|gz|bz2|xz|zst|tgz|pdf|epub|doc|docx|xls|xlsx|ppt|pptx|odt|ods|odp|rtf|txt|csv|md|apk|apks|apkm|xapk|aab|exe|msi|dmg|deb|rpm|jar|iso|srt|ass|ssa|vtt|ttml|png|jpe?g|webp|gif|avif|hei[cf]|bmp|svg|tiff?|ico|mp4|mkv|webm|mov|avi|wmv|flv|3gp|m4v|mpeg|mpg|mp3|m4a|aac|ogg|oga|opus|wav|flac|aiff?|wma|m3u8|mpd)${'$'}/i.exec(path)?.[0]?.slice(1).toLowerCase();
  const offerDownloadLink=(anchor,explicit,visibleOnly=false)=>{try{
    const url=new URL(anchor.getAttribute('href'),location.href);
    if(url.username||url.password||badUrl(url.href)||url.href.length>16384)return false;
    const ext=downloadableExtension(url.pathname);
    const leaf=url.pathname.split('/').pop()||'';
    const declared=leaf&&!leaf.includes('.')?cleanMime(anchor.getAttribute('type')):'';
    // A type attribute is only a suggestion for an extensionless URL.
    // Existing extension and download handling remain independent of the hint.
    const documentMime=declared==='application/pdf'||declared==='application/epub+zip'?declared:'';
    if(!explicit&&!ext&&!documentMime)return false;
    if(adElement(anchor)||!((explicit||visibleOnly)?rect(anchor):renderedBox(anchor)))return false;
    const audioMime=ext&&Object.prototype.hasOwnProperty.call(audioTypes,ext)?audioTypes[ext]:'';
    const mimeHint = documentMime || audioMime;
    const format=mediaFormat(url.href)||(audioMime?'audio':'file');
    const key='anchor|'+url.href,now=Date.now();
    if(emittedOptions.has(key)&&now-emittedOptions.get(key)<4000)return false;
    if(emittedOptions.size>=96)emittedOptions.clear();
    emittedOptions.set(key,now);
    message({kind:'option',url:url.href,quality:qualityFrom('',url.href),format,origin:'download-link',mimeHint});
    return true;
  }catch(e){return false}};
  // Only the top page receives automatic, bounded discovery of explicitly
  // labelled direct links; the picker still performs the broader scan.
  let intentAnchorScanPending=false;
  const runIntentAnchorScan=()=>{
    intentAnchorScanPending=false;lastIntentAnchorScan=Date.now();
    const anchors=document.links||document.querySelectorAll('a[href]');
    let found=0;
    for(let i=0;i<anchors.length&&i<96&&found<12;i++){
      const anchor=anchors[i];
      if(anchor.tagName!=='A'||anchor.getAttribute('download')!==null)continue;
      const rel=String(anchor.getAttribute('rel')||'').toLowerCase().split(/\s+/);
      const labelled=[anchor.getAttribute('aria-label'),anchor.getAttribute('title'),anchor.textContent]
        .some(text=>/^(?:baixar|baixe|download|descarregar)(?!\w)/i.test(String(text||'').trim().slice(0,80)));
      if((labelled||rel.includes('download'))&&offerDownloadLink(anchor,false,true))found++;
    }
  };
  const scheduleIntentAnchorScan=()=>{
    if(intentAnchorScanPending)return;
    const remaining=1500-(Date.now()-lastIntentAnchorScan);
    if(remaining<=0)runIntentAnchorScan();
    else {intentAnchorScanPending=true;setTimeout(runIntentAnchorScan,remaining);}
  };
  const scanOptions=(prepareMasters=false)=>{try{
    if(!frame.known||!frame.allowed)return;
    const visible=mediaVideos().filter(v=>{
      const r=rect(v);return r&&!adElement(v)&&((r.width>=200&&r.height>=110)||playerEvidence(v,r)===2);
    }).slice(0,8);
    if(window.__reiSubtitlesEnabled && window===window.top) {
      const tracks=visible.flatMap(v=>Array.from(v.querySelectorAll('track[src]'))).slice(0,24);
      for(const t of tracks) try {
        if(!/^(subtitles|captions)$/i.test(t.kind))continue;
        const url=new URL(t.src,location.href);
        if(!/\.(vtt|srt|ass|ssa|ttml)$/i.test(url.pathname)||badUrl(url.href))continue;
        const key='subtitle:'+url.href, now=Date.now();
        if(emittedOptions.has(key)&&now-emittedOptions.get(key)<4000)continue;
        if(emittedOptions.size>=96&&!emittedOptions.has(key))emittedOptions.delete(emittedOptions.keys().next().value);
        emittedOptions.set(key,now);
        message({kind:'option',url:url.href,format:'subtitle',origin:'subtitle-track',
          quality:String(t.label||t.srclang||'Legenda').slice(0,48)});
      }catch(e){}
    }
    const sources=new Set(),pendingMasters=new Set();
    const offer=(raw,label,origin,mimeHint='')=>{try{
      if(!raw)return;
      const url=new URL(raw,location.href).href;
      const hint=String(mimeHint||'').toLowerCase();
      const format=mediaFormat(url)||
        (hint.includes('mpegurl')?'hls':hint.includes('dash+xml')?'dash':hint.startsWith('video/')?'video':
          qualityFrom(label,url)!=='Qualidade não informada'&&['source','quality-link'].includes(origin)?'video':'');
      if(!format&&origin!=='visible-video')return;
      if(badUrl(url))return;
      sources.add(url);
      if(format==='hls')pendingMasters.add(url);
      sendOption(url,label,origin,false,hint);
    }catch(e){}};
    // Many pages keep every rendition in an inline player configuration and
    // only attach the selected rendition to <video> after Play. Read bounded,
    // already-loaded page data without executing scripts or interacting with
    // the player. Require a media URL and, for direct files, a nearby quality
    // label so unrelated links in scripts are not offered as downloads.
    if(prepareMasters||Date.now()-lastEmbeddedScan>=1500){
      lastEmbeddedScan=Date.now();
      let scriptBudget=0;
      Array.from(document.scripts).slice(0,64).forEach(script=>{
        let text=script.textContent||'';
        const jsonScript=/(?:application|text)\/(?:[a-z0-9.+-]*\+)?json/i.test(script.type||'');
        if(!text||text.length>131072||scriptBudget+text.length>524288||
          (!jsonScript&&!/(?:\.m3u8|\.mpd|\.mp4|\.mkv|\.webm|\.m4v)/i.test(text)))return;
        scriptBudget+=text.length;
        if(jsonScript){try{scanStructured(JSON.parse(text));}catch(e){}}
        text=text.replace(/\\u002f/gi,'/').replace(/\\\//g,'/').replace(/\\u0026/gi,'&').replace(/&amp;/gi,'&');
        const pattern=/(?:https?:\/\/|\/\/|\/)[^"'\\\s<>]{1,1536}?\.(?:m3u8|mpd|mp4|mkv|webm|mov|m4v|ts|m2ts)(?:\?[^"'\\\s<>]{0,2048})?/gi;
        let match,count=0;
        while((match=pattern.exec(text))&&count++<48){
          emitEmbedded(match[0],qualityInEntry(text,match.index,pattern.lastIndex));
        }
      });
      // Resource Timing also sees manifests/files loaded by page scripts and
      // players that do not use fetch/XHR. A master playlist is useful even
      // before the video element is mounted; its renditions are expanded after
      // the user explicitly requests intelligent download.
      try{
        performance.getEntriesByType('resource').slice(-160).forEach(entry=>{
          const url=entry&&entry.name||'',format=mediaFormat(url);
          if(format==='hls'||format==='dash')emitEmbedded(url,'');
          else if(format==='video'&&/\.(?:mp4|mkv|webm|mov|m4v)(?:[?#]|$)/i.test(url)&&
            qualityFrom('',url)!=='Qualidade não informada')emitEmbedded(url,'');
        });
      }catch(e){}
      // Some embeds store rendition URLs in page markup instead of script
      // blocks or data attributes. Inspect only the bounded loaded document.
      try{
        const markup=document.documentElement&&document.documentElement.outerHTML||'';
        if(markup.length<=1048576)scanTextForSources(markup);
      }catch(e){}
    }
    visible.forEach(v=>{
      offer(v.currentSrc||v.src,v.getAttribute('data-quality')||v.getAttribute('data-res')||(v.readyState>=1&&v.videoHeight?v.videoHeight+'p':''),'visible-video');
      v.querySelectorAll('source[src]').forEach(source=>{
        offer(source.src,source.getAttribute('label')||source.getAttribute('res')||
          source.getAttribute('data-quality')||source.getAttribute('size')||'','source',
          source.getAttribute('type')||'');
      });
    });
    // Native audio elements can declare a real source without a fetch/XHR or
    // a file extension. Offer visible players' sources without loading them.
    Array.from(document.querySelectorAll('audio')).slice(0,16).forEach(audio=>{
      if(adElement(audio)||!rect(audio))return;
      const offerAudio=(raw,type)=>{try{
        if(!raw)return;
        const url=new URL(raw,location.href);
        const ext=/\.([a-z0-9]+)$/i.exec(url.pathname)?.[1]?.toLowerCase();
        const mime=cleanMime(type)||(ext&&Object.prototype.hasOwnProperty.call(audioTypes,ext)?audioTypes[ext]:'');
        if(supportedAudio(mime))sendOption(url.href,'','source-audio',false,mime);
      }catch(e){}};
      offerAudio(audio.currentSrc||audio.src,audio.getAttribute('type'));
      Array.from(audio.querySelectorAll('source[src]')).slice(0,8).forEach(source=>
        offerAudio(source.src,source.getAttribute('type')));
    });
    if(!prepareMasters&&parent===window)scheduleIntentAnchorScan();
    // The picker still discovers unlabelled direct links below the fold.
    if(prepareMasters){
      const anchors=document.querySelectorAll('a[href]');
      let found=0;
      for(let i=0;i<anchors.length&&i<512&&found<64;i++){
        if(offerDownloadLink(anchors[i],false))found++;
      }
    }
    Array.from(document.querySelectorAll('a[download][href]')).slice(0,64)
      .forEach(anchor=>offerDownloadLink(anchor,true));
    // Inspect declared source attributes even when a site has not created its
    // <video> element yet. Limit the scan and reject ad-marked subtrees.
    Array.from(document.querySelectorAll('video,source,[data-src],[data-url],[data-file],[data-video],[data-hls],[data-mpd],[data-source],[data-quality][href],a[download][href]'))
      .slice(0,240).forEach(node=>{
        if(adElement(node))return;
        const mediaNode=node.matches('video,source')||!!node.closest('.jwplayer,.video-js,.plyr,.fluid_video_wrapper,.clappr,.artplayer-app,.dplayer,.shaka-video-container,[data-player]');
        const declared=node.matches('[data-quality],[data-res],[data-file],[data-video],[data-hls],[data-mpd],[data-source],source,video,a[download]');
        if(!mediaNode&&!declared)return;
        const raw=node.getAttribute('src')||node.getAttribute('data-src')||node.getAttribute('data-url')||
          node.getAttribute('data-file')||node.getAttribute('data-video')||node.getAttribute('data-hls')||
          node.getAttribute('data-mpd')||node.getAttribute('data-source')||node.getAttribute('href');
        if(!raw)return;
        const label=node.getAttribute('label')||node.getAttribute('data-quality')||node.getAttribute('data-res')||
          node.getAttribute('res')||node.getAttribute('size')||node.textContent||'';
        offer(raw,label,'quality-link',node.getAttribute('type')||node.getAttribute('data-type')||'');
      });
    // Read the existing player's declared renditions, including closed quality
    // menus. Never click controls or manufacture a URL by replacing 720 with 360.
    const playerRoots=new Set();
    visible.forEach(v=>{
      const root=v.closest('.jwplayer,.video-js,.plyr,.fluid_video_wrapper,.clappr,.artplayer-app,.dplayer,.shaka-video-container,[data-player]')||v.parentElement;
      if(root&&!adElement(root))playerRoots.add(root);
    });
    Array.from(document.querySelectorAll('.jwplayer,.video-js,.plyr,.fluid_video_wrapper,.clappr,.artplayer-app,.dplayer,.shaka-video-container,[data-player]'))
      .slice(0,32).forEach(root=>{const r=rect(root);if(r&&r.width>=180&&r.height>=90&&!adElement(root))playerRoots.add(root);});
    Array.from(playerRoots).slice(0,32).forEach(root=>{
      const declared=(raw,label,type='')=>offer(raw,label,'source',type||'video/mp4');
      root.querySelectorAll('video[src],source[src],[data-src],[data-url],[data-file],[data-video],[data-hls],[data-mpd],[data-source],select option[value]')
        .forEach(node=>{
          const raw=node.getAttribute('src')||node.getAttribute('data-src')||node.getAttribute('data-url')||
            node.getAttribute('data-file')||node.getAttribute('data-video')||node.getAttribute('data-hls')||
            node.getAttribute('data-mpd')||node.getAttribute('data-source')||node.getAttribute('value');
          if(!raw||!/^https?:|^\/|^\.\.\//i.test(raw))return;
          // Unlike <source>, controls must carry an explicit quality label.
          const label=node.getAttribute('label')||node.getAttribute('data-quality')||node.getAttribute('data-res')||node.getAttribute('res')||node.getAttribute('size')||node.textContent||'';
          if(node.tagName!=='SOURCE'&&qualityFrom(label,'')==='Qualidade não informada')return;
          declared(raw,label,node.getAttribute('type')||'');
        });
      try{
        if(root.classList.contains('jwplayer')&&typeof window.jwplayer==='function'){
          const player=window.jwplayer(root.id),entry=player.getPlaylistItem();
          if(entry&&Array.isArray(entry.sources))entry.sources.slice(0,32).forEach(source=>
            declared(source.file,source.label||source.height||'',source.type&&source.type.includes('/')?source.type:''));
        }
      }catch(e){}
      try{
        if(root.classList.contains('video-js')&&window.videojs&&window.videojs.getPlayer){
          const player=window.videojs.getPlayer(root.id);
          if(player&&player.currentSources)player.currentSources().slice(0,32).forEach(source=>
            declared(source.src,source.label||source.res||source.height||'',source.type||''));
          if(player&&player.options_)scanStructured(player.options_);
          if(player&&player.qualityLevels){
            const levels=player.qualityLevels();
            if(levels&&levels.length)scanStructured(Array.from(levels));
            else if(levels&&levels.levels_)scanStructured(levels.levels_);
          }
        }
      }catch(e){}
      // Common player wrappers expose their active engine or source list on
      // the player node. Read known configuration fields without invoking
      // player controls or enumerating unrelated globals.
      try{
        const video=root.querySelector('video');
        const api=[root.player,root.__player,root._player,root.art,root.artplayer,
          root.dp,root.clappr,root.hls,root.__hls,video&&video.hls,video&&video.__hls,
          video&&video.player,video&&video.__player].filter(Boolean);
        api.slice(0,8).forEach(instance=>{
          const config={};
          ['sources','levels','qualities','options','option','config','playlist','currentSources'].forEach(key=>{
            try{const value=instance[key];if(typeof value==='function'){
              const result=value.call(instance);if(result)config[key]=result;
            }else if(value!=null)config[key]=value;}catch(e){}
          });
          try{if(typeof instance.getPlaylistItem==='function')config.playlistItem=instance.getPlaylistItem();}catch(e){}
          try{if(typeof instance.getQualities==='function')config.qualities=instance.getQualities();}catch(e){}
          scanStructured(config);
        });
      }catch(e){}
    });
    // Explicit quality controls can expose all renditions before Play. Accept
    // only media links that belong to visible controls, never arbitrary hrefs.
    // Direct links/quality controls are useful even on a page that has not
    // mounted its player yet. Each control must itself be visible and the URL
    // must identify a supported media representation.
    Array.from(document.querySelectorAll('[data-quality][data-src],[data-res][data-url],a[download][href]'))
      .slice(0,80).forEach(control=>{
        const r=rect(control);
        if(!r||adElement(control))return;
        offer(control.getAttribute('data-src')||control.getAttribute('data-url')||
          control.getAttribute('href'),
          control.getAttribute('data-quality')||control.getAttribute('data-res')||
          control.textContent||'','quality-link');
      });
    // A direct file request may precede loadedmetadata. Offer it only after
    // the page has exactly one visible, full-duration player.
    const recentDirect=Array.from(directMedia.values())
      .filter(m=>Date.now()-m.time<20000&&!badUrl(m.url));
    if(visible.length===1 && recentDirect.length===1 &&
      playerEvidence(visible[0],rect(visible[0]))>0)
      sendOption(recentDirect[0].url,
        visible[0].getAttribute('data-quality')||(visible[0].videoHeight?visible[0].videoHeight+'p':''),'visible-video',
        false,recentDirect[0].mime);
    const recent=Array.from(masters.values()).filter(m=>Date.now()-m.time<60000);
    recent.forEach(master=>{
      const related=sources.has(master.url)||
        master.children.some(child=>sources.has(child.url))||
        (visible.length===1&&recent.length===1);
      if(!related)return;
      master.children.forEach(child=>{
        const vod=manifests.get(child.url),playing=visible[0];
        const duration=vod?vod.duration:(visible.length===1&&playerEvidence(playing,rect(playing))>0?playing.duration:0);
        const estimate=child.bandwidth>0&&duration>0?Math.round(child.bandwidth*duration/8):0;
        sendOption(child.url,child.quality,'master',child.audio,'application/vnd.apple.mpegurl',master.url,estimate);
      });
    });
    // Only on an explicit toolbar request: inspect declared playlists, including
    // a different CDN origin. Fetch still enforces CORS; native discovery can
    // read the same declared playlist using the downloader's HTTP policy.
    if(prepareMasters){
      Array.from(pendingMasters).filter(url=>{
        try{return /^https?:$/.test(new URL(url).protocol)&&!masters.has(url);}catch(e){return false;}
      }).slice(0,4).forEach(async url=>{
        const ctl=new AbortController(),abort=setTimeout(()=>ctl.abort(),3000);
        try{
          const result=await fetch(url,{credentials:'same-origin',signal:ctl.signal});
          if(!result.ok)return;
          const size=Number(result.headers.get('content-length')||0);
          if(size>1048576)return;
          const text=await result.text();
          if(text.length<=1048576)inspect(url,text);
        }catch(e){}finally{clearTimeout(abort);}
      });
    }
  }catch(e){}};
  const scan=()=>{try{
    if(!frame.known||(!frame.allowed&&!frame.interactionAllowed)){clear();return;}
    const players=mediaVideos().map(v=>{const r=rect(v);return {v,r,rank:playerEvidence(v,r)};})
      .filter(p=>p.rank>0);
    players.sort((a,b)=>b.rank-a.rank||
      (b.r.width*b.r.height*(b.v.paused?1:1.5))-(a.r.width*a.r.height*(a.v.paused?1:1.5)));
    const p=players[0];if(!p){clear();return;}
    const v=p.v;let url=v.currentSrc||v.src,source='video';
    if(!/^https?:/i.test(url||'')){
      const now=Date.now(),matching=Array.from(manifests.values())
        .filter(m=>now-m.time<60000&&matchesDuration(v.duration,m.duration));
      matching.sort((a,b)=>b.time-a.time);
      if(matching.length===1){
        url=matching[0].url;source='hls';
      }else{
        // With a visible MSE/blob player, prefer a single recent MP4 response
        // captured from its own fetch/XHR traffic. Never infer arbitrary links.
        const direct=Array.from(directMedia.values())
          .filter(m=>now-m.time<20000&&!badUrl(m.url));
        if(direct.length!==1){clear();return;}
        url=direct[0].url;source='video';
      }
    }
    if(badUrl(url)){clear();return;}
    const key=url+'|'+v.videoWidth+'|'+v.videoHeight+'|'+v.duration+'|'+p.rank;
    if(key===lastKey&&Date.now()-lastSent<5000)return;
    lastKey=key;lastSent=Date.now();lastPlayer=v;message({kind:'player',url,source,userEngaged:p.rank===2,duration:v.duration,width:v.videoWidth,height:v.videoHeight,renderedWidth:Math.min(p.r.width,frame.width),renderedHeight:Math.min(p.r.height,frame.height)});
  }catch(e){clear();}};
  const rememberManifestSegments=(manifestUrl,text)=>{try{
    let awaitingSegment=false,count=0;
    for(const line of String(text||'').split(/\r?\n/).slice(0,8192)){
      const value=line.trim();
      if(/^#EXTINF:/i.test(value)){awaitingSegment=true;continue;}
      if(!awaitingSegment||!value||value.startsWith('#'))continue;
      awaitingSegment=false;
      try{
        const segment=new URL(value,manifestUrl);
        if(!/^https?:$/.test(segment.protocol)||segment.username||segment.password||segment.href.length>4096||!/\.ts$/i.test(segment.pathname))continue;
        segment.hash='';
        const key=segment.href;
        if(hlsSegments.size>=2048&&!hlsSegments.has(key))hlsSegments.delete(hlsSegments.keys().next().value);
        hlsSegments.set(key,Date.now());
        if(++count>=2048)break;
      }catch(e){}
    }
  }catch(e){}};
  const inspect=(raw,text)=>{try{
    const url=new URL(raw,location.href).href;if(badUrl(url)||typeof text!=='string'||text.length>1048576||!text.trimStart().startsWith('#EXTM3U'))return;
    rememberManifestSegments(url,text);
    // A playlist can be fetched before any <video> exists. Forward the
    // confirmed manifest itself so native discovery can expand its variants.
    emitEmbedded(url,'','application/vnd.apple.mpegurl');
    if(text.includes('#EXT-X-STREAM-INF:')){
      const lines=text.split(/\r?\n/),links=[];
      for(let i=0;i<lines.length;i++)if(lines[i].startsWith('#EXT-X-STREAM-INF:')){
        const info=lines[i],resolution=/RESOLUTION=(\d+)x(\d+)/i.exec(info);
        const audio=/(?:^|,)AUDIO=/i.test(info);
        for(let j=i+1;j<lines.length;j++)if(lines[j].trim()&&!lines[j].startsWith('#')){
          links.push({url:new URL(lines[j].trim(),url).href,
            quality:resolution?resolution[2]+'p':qualityFrom('',new URL(lines[j].trim(),url).href),audio,
            bandwidth:Number((/(?:^|,)AVERAGE-BANDWIDTH=(\d+)/i.exec(info.substring(info.indexOf(':')+1))||/(?:^|,)BANDWIDTH=(\d+)/i.exec(info.substring(info.indexOf(':')+1))||[])[1])||0});
          break;
        }
      }
      if(masters.size<20)masters.set(url,{url,children:links,time:Date.now()});
    }else if(text.includes('#EXT-X-ENDLIST')){
      const times=Array.from(text.matchAll(/#EXTINF:([\d.]+)/g)).map(m=>Number(m[1]));const duration=times.reduce((a,b)=>a+b,0);
      if(Number.isFinite(duration)&&duration>0&&manifests.size<30)manifests.set(url,{url,duration,time:Date.now()});
    }schedule();
  }catch(e){}};
  // Some players deliberately serve HLS as .jpg/image/jpeg. Only trust a
  // URL explicitly declared as HLS by this document's player, not random images.
  const hls=(url,type)=>/mpegurl/i.test(type||'')||/\.m3u8(?:[?#]|${'$'})/i.test(url||'')||
    Array.from(document.querySelectorAll('video source[type]')).slice(0,32).some(s=>
      s.src===url&&/mpegurl/i.test(s.getAttribute('type')||''));
  const observeDirect=(raw,type,status)=>{try{
    const mime=String(type||'').split(';')[0].trim().toLowerCase();
    if(!['video/mp4','video/webm','video/quicktime','video/x-matroska',
      'video/x-m4v','video/3gpp'].includes(mime))return;
    if(status!==200&&status!==206)return;
    const target=new URL(raw,location.href),url=target.href;
    if(target.username||target.password||transportFragment(target)||isManifestSegment(url)||badUrl(url)||url.length>16384)return;
    const players=mediaVideos().filter(v=>{
      const r=rect(v);return r&&!adElement(v)&&
        ((r.width>=200&&r.height>=110)||playerEvidence(v,r)===2)&&!(v.autoplay&&v.muted&&v.loop);
    });
    if(players.length!==1)return;
    if(directMedia.size>=20)directMedia.clear();
    directMedia.set(url,{url,time:Date.now(),mime});
    if(playerEvidence(players[0],rect(players[0]))>0)
      sendOption(url,players[0].getAttribute('data-quality')||(players[0].videoHeight?players[0].videoHeight+'p':''),
        'visible-video',false,mime);
    schedule();
  }catch(e){}};
  // Observe responses the page already fetched. Do not replay POSTs, probe
  // unknown servers, read attachment bodies or treat transport segments as files.
  const successfulGet=(status,method)=>String(method).toUpperCase()==='GET'&&(status===200||status===206);
  const headerValue=(headers,name)=>{try{
    if(!headers)return '';
    if(typeof headers.get==='function')return String(headers.get(name)||'').slice(0,512);
    if(Array.isArray(headers)){
      const pair=headers.slice(0,64).find(entry=>Array.isArray(entry)&&String(entry[0]).toLowerCase()===name);
      return pair?String(pair[1]||'').slice(0,512):'';
    }
    if(typeof headers==='object'){
      const key=Object.keys(headers).slice(0,64).find(value=>value.toLowerCase()===name);
      return key?String(headers[key]||'').slice(0,512):'';
    }
  }catch(e){}return '';};
  const fetchHeader=(input,init,name)=>{
    const headers=init&&Object.prototype.hasOwnProperty.call(init,'headers')?init.headers:input&&input.headers;
    return headerValue(headers,name);
  };
  const rangeMediaType=(accept,requestRange,status,contentRange,length)=>{try{
    if(status!==206)return '';
    const media=String(accept||'').split(',',1)[0].split(';',1)[0].trim().toLowerCase();
    if(!media.startsWith('video/')&&!media.startsWith('audio/'))return '';
    const requested=/^bytes=(\d+)-(\d*)$/i.exec(String(requestRange||'').trim());
    const returned=/^bytes (\d{1,15})-(\d{1,15})\/(\d{1,15})$/i.exec(String(contentRange||'').trim());
    if(!requested||!returned)return '';
    const start=Number(requested[1]),requestedEnd=requested[2]?Number(requested[2]):null;
    const first=Number(returned[1]),last=Number(returned[2]),total=Number(returned[3]);
    if(!Number.isSafeInteger(start)||requestedEnd!==null&&!Number.isSafeInteger(requestedEnd)||
      !Number.isSafeInteger(first)||!Number.isSafeInteger(last)||!Number.isSafeInteger(total)||
      first!==start||first>last||last>=total||(requestedEnd!==null&&last>requestedEnd)||
      !Number.isFinite(length)||length<0||(length>0&&last-first+1!==length))return '';
    return media;
  }catch(e){return '';}};
  const extensionless=path=>{const name=String(path||'').split('/').pop()||'';return !!name&&!/\.[^./]+$/.test(name);};
  const responseSize=(status,length,range)=>{
    if(status===200)return Number.isSafeInteger(length)&&length>0?length:0;
    const match=/^bytes (\d{1,15})-(\d{1,15})\/(\d{1,15})$/i.exec(String(range||'').trim());
    if(!match)return 0;
    const [,first,last,total]=match.map(Number);
    return first<=last&&last<total&&(!length||last-first+1===length)?total:0;
  };
  const observeDownloadable=(raw,type,header,status,length,range,accept='',requestRange='')=>{try{
    if(!frame.known||!frame.allowed)return;
    const url=new URL(raw,location.href),mime=cleanMime(type),
      disposition=String(header||'').slice(0,512);
    if(url.username||url.password||badUrl(url.href)||url.href.length>16384)return;
    const attachment=disposition.split(';',1)[0].trim().toLowerCase()==='attachment';
    if(!attachment&&isManifestSegment(url.href))return;
    if(!attachment&&transportFragment(url))return;
    const audio=supportedAudio(mime);
    const video=/^video\/(?:mp4|webm|quicktime|x-matroska|x-m4v|3gpp)${'$'}/i.test(mime);
    const ordinaryFile=mime==='application/pdf'||mime==='application/epub+zip'||mime==='application/zip';
    const genericResponse=!mime||mime==='application/octet-stream'||mime==='binary/octet-stream';
    const rangedType=!attachment&&!audio&&!video&&!ordinaryFile&&extensionless(url.pathname)&&genericResponse
      ?rangeMediaType(accept,requestRange,status,range,length):'';
    if(!attachment&&!audio&&!video&&!ordinaryFile&&!rangedType)return;
    const resolvedMime=rangedType||mime;
    const format=ordinaryFile?'file':mediaFormat(url.href)==='hls'?'hls':mediaFormat(url.href)==='dash'?'dash':
      audio||rangedType.startsWith('audio/')?'audio':video||rangedType.startsWith('video/')?'video':'file';
    const origin=attachment?'attachment':ordinaryFile?'response-file':rangedType?'range-media':'response-media';
    const key='response|'+url.href+'|'+format,now=Date.now();
    if(emittedOptions.has(key)&&now-emittedOptions.get(key)<4000)return;
    if(emittedOptions.size>=96)emittedOptions.clear();
    emittedOptions.set(key,now);
    const estimatedBytes=format!=='hls'&&format!=='dash'?responseSize(status,length,range):0;
    message({kind:'option',url:url.href,quality:qualityFrom('',url.href),format,origin,
      mimeHint:resolvedMime,reportedMime:mime,disposition:attachment?disposition:'',estimatedBytes});
  }catch(e){}};
  const readManifest=response=>readObservedText(response,1048576,mediaReads,text=>inspect(response.url,text));
  const fetchOriginal=window.fetch;
  if(fetchOriginal)window.fetch=function(...args){return fetchOriginal.apply(this,args).then(response=>{
    try{
      const type=response.headers.get('content-type')||'',
        length=Number(response.headers.get('content-length')||0),
        downloadable=successfulGet(response.status,args[1]?.method??args[0]?.method??'GET');
      const hlsResponse=downloadable&&hls(response.url,type),dashResponse=downloadable&&/dash\+xml/i.test(type);
      if(hlsResponse&&length<=1048576)readManifest(response);
      if(downloadable){
        observeDirect(response.url,type,response.status);
        observeDownloadable(response.url,type,response.headers.get('content-disposition'),response.status,
          length,response.headers.get('content-range'),fetchHeader(args[0],args[1],'accept'),fetchHeader(args[0],args[1],'range'));
      }
      if(dashResponse){
        emitEmbedded(response.url,'','application/dash+xml');
        if(!length||length<=1048576)readSmallText(response,1048576,mediaReads);
      }else if(downloadable&&type.toLowerCase().startsWith('video/')&&qualityFrom('',response.url)!=='Qualidade não informada')
        emitEmbedded(response.url,'',type);
      if(!hlsResponse&&!dashResponse&&(/(?:application|text)\/(?:[^;]+\+)?json/i.test(type)||
          (/^(?:text\/plain|text\/html)/i.test(type)&&/(?:api|ajax|embed|episode|player|source|stream|video)/i.test(response.url)))&&(!length||length<=262144))
        readSmallText(response,262144);
    }catch(e){}return response;
  });};
  const openOriginal=XMLHttpRequest.prototype.open,setHeaderOriginal=XMLHttpRequest.prototype.setRequestHeader,
    xhrMethods=new WeakMap(),xhrRequestHeaders=new WeakMap();
  function onXhrLoad(){
    try{
      const type=this.getResponseHeader('content-type')||'',
        downloadable=successfulGet(this.status,xhrMethods.get(this));
      if(downloadable&&(this.responseType===''||this.responseType==='text')&&hls(this.responseURL,type))
        inspect(this.responseURL,this.responseText);
      if(downloadable){
        observeDirect(this.responseURL,type,this.status);
        const requestHeaders=xhrRequestHeaders.get(this)||{};
        observeDownloadable(this.responseURL,type,this.getResponseHeader('content-disposition'),this.status,
          Number(this.getResponseHeader('content-length')||0),this.getResponseHeader('content-range'),
          requestHeaders.accept||'',requestHeaders.range||'');
      }
      if(downloadable&&/dash\+xml/i.test(type)){
        emitEmbedded(this.responseURL,'','application/dash+xml');
        if((this.responseType===''||this.responseType==='text')&&this.responseText.length<=1048576)
          scanTextForSources(this.responseText);
      }else if(downloadable&&type.toLowerCase().startsWith('video/')&&qualityFrom('',this.responseURL)!=='Qualidade não informada')
        emitEmbedded(this.responseURL,'',type);
      if(/(?:application|text)\/(?:[^;]+\+)?json/i.test(type)||
        (/^(?:text\/plain|text\/html)/i.test(type)&&/(?:api|ajax|embed|episode|player|source|stream|video)/i.test(this.responseURL))){
        if(this.responseType==='json'&&this.response)scanStructured(this.response);
        else if((this.responseType===''||this.responseType==='text')&&this.responseText.length<=262144)
          scanTextForSources(this.responseText);
      }
    }catch(e){}
  }
  XMLHttpRequest.prototype.open=function(...args){
    const result=openOriginal.apply(this,args);
    if(!xhrMethods.has(this))this.addEventListener('load',onXhrLoad);
    xhrMethods.set(this,args[0]);
    xhrRequestHeaders.set(this,{});
    return result;
  };
  if(setHeaderOriginal)XMLHttpRequest.prototype.setRequestHeader=function(name,value){
    const result=setHeaderOriginal.apply(this,arguments);
    const key=String(name||'').toLowerCase();
    if(key==='accept'||key==='range'){
      const current=xhrRequestHeaders.get(this)||{};
      const header=String(value||'').slice(0,512);
      current[key]=current[key]?(current[key]+', '+header).slice(0,512):header;
      xhrRequestHeaders.set(this,current);
    }
    return result;
  };
  window.addEventListener('message',e=>{const d=e.data;if(!d||typeof d!=='object')return;
    if(e.source===parent&&d.type==='REI_FRAME_INFO'){frame={known:!!d.known,allowed:!!d.allowed,interactionAllowed:!!d.interactionAllowed,width:Number(d.width)||0,height:Number(d.height)||0};schedule();}
    if(e.source===parent&&d.type==='REI_SCAN'){if(d.prepare)prepare();scan();scanOptions(!!d.prepare);children().forEach(f=>{try{f.contentWindow.postMessage({type:'REI_SCAN',prepare:!!d.prepare},'*')}catch(e){}});}
    if(d.type==='REI_FRAME_REQUEST')children().filter(f=>f.contentWindow===e.source).forEach(sendFrame);
  });
  // Only an explicit toolbar request asks the existing visible player to load
  // metadata. Never autoplay, click ads, or scrape arbitrary script URLs.
  const prepare=()=>{if(!frame.known||!frame.allowed)return;
    Array.from(document.querySelectorAll('video')).forEach(v=>{const r=rect(v);
      if(!r||r.width<200||r.height<110||adElement(v)||v.readyState>=1||v.autoplay&&v.muted&&v.loop)return;
      const source=v.currentSrc||v.src||(v.querySelector('source[src]')||{}).src;
      if(source&&!badUrl(source)){v.preload='metadata';if(v.networkState===0||v.networkState===3)v.load();}
    });
  };
  // Some episode pages do not create their player until the visitor presses
  // the episode's own "Watch" button. On an explicit intelligent-download
  // request, allow one narrowly-scoped, visible episode CTA to mount its
  // player. Never follow anchors, quality selectors, or ad-marked controls.
  let preflightAt=0,preflightDone=false,restorePlay=null;
  const preflight=()=>{try{
    if(window!==window.top||preflightDone||!frame.known||!frame.allowed)return false;
    const hasVisiblePlayer=Array.from(document.querySelectorAll('video')).some(v=>{
      const r=rect(v);return r&&r.width>=180&&r.height>=90&&!adElement(v)&&
        !!(v.currentSrc||v.src||v.querySelector('source[src]'));
    });
    if(hasVisiblePlayer)return false;
    const episode=/\b(?:T(?:emporada)?\s*\d+\s*)?EP(?:is[oó]dio)?[.\s_-]*\d+\b|\bepis[oó]dio\s*\d+\b|\bepisode\s*\d+\b|\bS\d{1,2}\s*E\d{1,3}\b/i;
    const action=/^(?:assistir|watch|play|reproduzir|ver\s+(?:o\s+)?(?:epis[oó]dio|ep\.?))\b/i;
    const buttons=Array.from(document.querySelectorAll('button,[role="button"],input[type="button"]')).slice(0,160);
    const target=buttons.find(button=>{
      if(button.disabled||button.closest('a')||adElement(button))return false;
      const r=rect(button);if(!r||r.width<24||r.height<16)return false;
      const label=String(button.getAttribute('aria-label')||button.getAttribute('title')||button.value||button.textContent||'').trim().replace(/\s+/g,' ');
      return label.length<=180&&action.test(label)&&episode.test(label);
    });
    if(!target)return false;
    preflightDone=true;preflightAt=Date.now()+2200;
    try{
      const prototype=window.HTMLMediaElement&&HTMLMediaElement.prototype,original=prototype&&prototype.play;
      if(original){
        const guarded=function(){
          if(Date.now()<preflightAt){try{this.autoplay=false;this.pause();}catch(e){}return Promise.resolve();}
          return original.apply(this,arguments);
        };
        prototype.play=guarded;restorePlay=()=>{try{if(prototype.play===guarded)prototype.play=original;}catch(e){};restorePlay=null;};
      }
    }catch(e){}
    const scanAndPause=()=>{
      try{Array.from(document.querySelectorAll('video')).forEach(v=>{v.autoplay=false;try{v.pause();}catch(e){}});}catch(e){}
      scan();scanOptions(true);
      children().forEach(child=>{sendFrame(child);try{child.contentWindow.postMessage({type:'REI_SCAN',prepare:true},'*')}catch(e){}});
    };
    // Re-scan as the site's event handlers attach a source asynchronously.
    [180,520,1050].forEach(delay=>setTimeout(scanAndPause,delay));
    setTimeout(()=>{
      scanAndPause();
      try{document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',code:'Escape',bubbles:true}));
        document.dispatchEvent(new KeyboardEvent('keyup',{key:'Escape',code:'Escape',bubbles:true}));}catch(e){}
      // Some custom players ignore Escape but expose an accessible close action.
      const close=Array.from(document.querySelectorAll('button,[role="button"]')).slice(0,160).find(button=>{
        const r=rect(button),label=String(button.getAttribute('aria-label')||button.getAttribute('title')||button.textContent||'').trim();
        return r&&!adElement(button)&&/^(?:fechar|close|sair do player|close player)$/i.test(label);
      });
      if(close)try{close.click();}catch(e){}
    },1450);
    setTimeout(()=>{if(restorePlay)restorePlay();preflightAt=0;preflightDone=false;scan();scanOptions(true);},2300);
    try{target.click();}catch(e){if(restorePlay)restorePlay();preflightAt=0;return false;}
    return true;
  }catch(e){if(restorePlay)restorePlay();preflightAt=0;return false;}};
  window.__reiScanPlayers=(prepareMetadata=false)=>{if(prepareMetadata){prepare();preflight();}scan();scanOptions(prepareMetadata);children().forEach(f=>{sendFrame(f);try{f.contentWindow.postMessage({type:'REI_SCAN',prepare:prepareMetadata},'*')}catch(e){}});};
  // Vidstack-based sites may remux an entire HLS video into a blob in JS.
  // Route an explicit selection through the existing native confirmation dialog
  // before that expensive browser-only flow starts. No automatic enqueue.
  document.addEventListener('click',e=>{try{
    if(!e.isTrusted||!window.ReiVexMedia||!frame.known||!frame.allowed)return;
    // Web Components retarget clicks crossing a Shadow DOM boundary. The real
    // clicked control is still present in composedPath(), even when e.target is
    // only the app-player-download host.
    const path=typeof e.composedPath==='function'?e.composedPath():[];
    const button=path.find(node=>node&&node.tagName==='BUTTON')||
      (e.target&&e.target.closest?e.target.closest('button'):null);
    const download=path.find(node=>node&&node.tagName==='APP-PLAYER-DOWNLOAD')||
      (button&&button.closest?button.closest('app-player-download'):null)||
      (e.target&&e.target.closest?e.target.closest('app-player-download'):null);
    if(!download||!rect(button)||adElement(download))return;
    const quality=(button.textContent||'').trim();
    if(!/^\d{2,4}p$/.test(quality)||validVideoHeight(quality.slice(0,-1))==null)return;
    const player=download.closest('media-player'),video=player&&player.querySelector('video');
    if(!video||!rect(video))return;
    const source=Array.from(video.querySelectorAll('source[src]')).find(s=>/mpegurl/i.test(s.getAttribute('type')||''));
    if(!source||badUrl(source.src))return;
    const heading=player.querySelector('h5,h1,h2'),episode=/\bT(\d+)\s*EP[.\s]*(\d+)/i.exec(player.textContent||'');
    const title=(heading?heading.textContent:document.title)+(episode?' T'+episode[1]+' Episódio '+episode[2]:'');
    message({kind:'download',url:source.src,quality,format:'hls',origin:'source',mimeHint:'application/vnd.apple.mpegurl',title});
    e.preventDefault();e.stopImmediatePropagation();
  }catch(e){}},true);
  ['pointerdown','keydown'].forEach(name=>document.addEventListener(name,e=>{try{
    if(!e.isTrusted)return;
    const path=typeof e.composedPath==='function'?e.composedPath():[e.target];
    const v=path.find(node=>node&&node.tagName==='VIDEO');
    if(v){rememberInteraction(v);schedule();}
  }catch(_){ }},true));
  document.addEventListener('play',e=>{try{
    if(e.isTrusted&&navigator.userActivation&&navigator.userActivation.isActive)
      rememberInteraction(e.target);
  }catch(_){ }},true);
  document.addEventListener('loadstart',event=>{
    // A secondary player or an ad can start loading while the chosen video
    // continues. Only invalidate the selected player's matching evidence.
    if(event.target===lastPlayer){clear();manifests.clear();masters.clear();directMedia.clear();}
    schedule();
  },true);
  ['loadedmetadata','durationchange','play','pause','timeupdate','emptied'].forEach(event=>document.addEventListener(event,schedule,true));
  document.addEventListener('DOMContentLoaded',()=>{window.__reiScanPlayers();new MutationObserver(schedule).observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['src','href','download','type','label','value','class','style','data-src','data-url','data-file','data-video','data-source','data-hls','data-mpd','data-quality','data-res']});},{once:true});
  window.addEventListener('resize',schedule);window.addEventListener('scroll',schedule);
  if(parent!==window)parent.postMessage({type:'REI_FRAME_REQUEST'},'*');
})();
    """.trimIndent()
}
