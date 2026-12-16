const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const vm=require('node:vm');
const path=require('node:path');
const source=fs.readFileSync(path.join(__dirname,'../../main/kotlin/com/reivex/browser/downloads/BrowserMediaCapture.kt'),'utf8');
const script=source.split('val SCRIPT="""')[1].split('""".trimIndent()')[0].replaceAll("${'$'}",'$');
const playlist='https://cdn.example/i/token/h.jpg';
const body='#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1800000,RESOLUTION=1280x720\n720.jpg\n#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=640x360\n360.jpg\n';
function page(responseUrl=playlist,responseHeaders={},linkUrl=null,fixture={}){
  const messages=[],timers=[],listeners={};
  const rect=()=>({left:0,right:400,top:0,bottom:500,width:400,height:500});
  const node={nodeType:1,id:'',className:'',parentElement:null,getBoundingClientRect:rect,getAttribute:()=>null};
  const declared={...node,matches:s=>s.includes('source'),src:playlist,getAttribute:k=>k==='type'?'application/vnd.apple.mpegurl':null};
  const player={...node,querySelectorAll:()=>[],querySelector:()=>video};
  const video={...node,currentSrc:'blob:https://site.example/player',src:'',readyState:0,duration:NaN,autoplay:false,muted:false,loop:false,
    closest:()=>player,querySelectorAll:()=>[declared],querySelector:()=>declared};
  const control={...node,textContent:'720p',closest:s=>s==='button'?control:s.includes('app-player-download')?{...node,closest:()=>player}:null};
  const anchor={...node,getAttribute:k=>k==='href'?linkUrl:k==='download'?'arquivo.zip':null};
  const audioSource={...node,src:fixture.audio,getAttribute:k=>k==='type'?'audio/mpeg':null};
  const audio={...node,src:'',currentSrc:'',querySelectorAll:()=>[audioSource]};
  const ordinary=(fixture.links||[]).map(link=>({...node,
    id:link.ad?'banner':'',
    tagName:'A',
    textContent:link.label||'',
    getBoundingClientRect:()=>link.hidden?{width:0,height:0}:link.below?{left:0,right:300,top:1000,bottom:1040,width:300,height:40}:rect(),
    getAttribute:k=>k==='href'?link.url:k==='aria-label'?link.aria||null:k==='rel'?link.rel||null:k==='type'?link.type||null:null,
  }));
  let calls=0;
  const doc={scripts:[],querySelectorAll:s=>s==='a[href]'?ordinary:s==='a[download][href]'?(linkUrl?[anchor]:[]):s==='audio'?(fixture.audio?[audio]:[]):s==='video'?(fixture.noVideo?[]:[video]):s.includes('source')?(fixture.noVideo?[]:[declared]):[],addEventListener:(e,f)=>{(listeners[e]??=[]).push(f)}};
  const responseFor=(url=responseUrl)=>{
    const configured=fixture.responses?.[url]||{},headers=configured.headers||responseHeaders,text=configured.body??fixture.body??body;
    return {url:configured.url||url,status:configured.status??fixture.status??200,
      headers:{get:k=>headers[k.toLowerCase()]??(k==='content-type'?'image/jpeg':k==='content-length'?String(text.length):null)},
      clone:()=>{
        fixture.onClone?.(url);
        return {body:{getReader:()=>{
          let read=false,cancelled=false,resolveCancel;
          const cancellation=new Promise(resolve=>{resolveCancel=resolve});
          return {read:async()=>{
            if(read||cancelled)return {done:true};
            read=true;
            if(fixture.waitForRead)await Promise.race([fixture.waitForRead(url),cancellation]);
            return cancelled?{done:true}:{done:false,value:new TextEncoder().encode(text)};
          },cancel(){cancelled=true;resolveCancel();fixture.onCancel?.(url);},releaseLock(){}};
        }}};
      }};
  };
  const response=responseFor(responseUrl);
  const win={addEventListener(){},ReiVexMedia:{postMessage:s=>messages.push(JSON.parse(s))},fetch:async(input)=>{calls++;return responseFor(typeof input==='string'?input:input?.url||responseUrl)}};
  win.top=win;win.parent=win;
  class XHR extends EventTarget {
    open(){}
    setRequestHeader(name,value){(this.headers??={})[name]=value}
    getResponseHeader(name){return response.headers.get(name)}
    complete(){this.responseURL=responseUrl;this.status=response.status;this.responseType='blob';this.dispatchEvent(new Event('load'))}
  }
  const context={window:win,document:doc,parent:win,innerWidth:400,innerHeight:800,location:{href:'https://site.example/anime'},URL,Date,Math,Number,Set,Map,TextDecoder,XMLHttpRequest:XHR,
    fetch:(...a)=>win.fetch(...a),getComputedStyle:()=>({display:'block',visibility:'visible',opacity:'1'}),setTimeout:f=>timers.push(f),clearTimeout(){},AbortController,MutationObserver:class{observe(){}}};
  vm.runInNewContext(script,context);
  return {messages,listeners,control,win,XHR,ordinary,calls:()=>calls,flush:()=>{for(const f of timers.splice(0))f()}};
}
test('classifies cover JPGs and APK links separately and keeps cover dimensions out of video quality',()=>{
  const image='https://cdn.example/covers/poster-299x299.jpg';
  const apk='https://cdn.example/apps/reivex.apk';
  const video='https://cdn.example/video/episode-720p.mp4';
  const p=page('https://site.example/episode',{},null,{noVideo:true,links:[
    {url:image,label:'Capa 299x299'},
    {url:apk,label:'Aplicativo'},
    {url:video,label:'720p'},
  ]});
  p.win.__reiScanPlayers(true);
  const found=new Map(p.messages.filter(m=>m.kind==='option').map(m=>[m.url,m]));
  assert.equal(found.get(image)?.format,'image');
  assert.equal(found.get(image)?.quality,'');
  assert.equal(found.get(apk)?.format,'app');
  assert.equal(found.get(video)?.format,'video');
});

test('preserves complete video MIME types outside HLS segments',async()=>{
  const url='https://cdn.example/opaque?id=1';
  const p=page(url,{'content-type':'video/mpeg'},null,{noVideo:true,body:'complete video'});
  await p.win.fetch(url);p.flush();
  assert.equal(p.messages.find(m=>m.url===url)?.format,'video');
});

test('recognizes an explicitly typed HLS playlist behind a jpg URL',async()=>{
  const p=page();await p.win.fetch(playlist);await new Promise(setImmediate);p.flush();
  assert.deepEqual(p.messages.filter(m=>m.origin==='master').map(m=>m.quality).sort(),['360p','720p']);
});

test('discovers valid HLS heights beyond the common preset list',async()=>{
  const url='https://cdn.example/master.m3u8';
  const manifest='#EXTM3U\n'+
    '#EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=5120x2880\n2880.m3u8\n'+
    '#EXT-X-STREAM-INF:BANDWIDTH=12000000,RESOLUTION=7680x4320\n4320.m3u8\n';
  const p=page(url,{'content-type':'application/vnd.apple.mpegurl'},null,{body:manifest});
  await p.win.fetch(url);await new Promise(setImmediate);p.flush();
  assert.deepEqual(p.messages.filter(m=>m.origin==='master').map(m=>m.quality).sort(),['2880p','4320p']);
});
test('does not infer HLS resolution from dated numeric URL directories',async()=>{
  const url='https://cdn.example/2026/12/16/master.m3u8';
  const manifest='#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1800000\nvariant.m3u8\n';
  const p=page(url,{'content-type':'application/vnd.apple.mpegurl'},null,{body:manifest});
  await p.win.fetch(url);await new Promise(setImmediate);p.flush();
  const variant=p.messages.find(m=>m.origin==='master');
  assert.equal(variant?.quality,'Qualidade não informada');
});

test('Smart Download bounds concurrent response copies while preserving manifest slots',async()=>{
  const json='https://site.example/api/player';
  const manifest='https://cdn.example/variant.m3u8';
  const clones=[];
  let release;
  const hold=new Promise(resolve=>{release=resolve});
  const p=page(json,{},null,{
    noVideo:true, onClone:url=>clones.push(url), waitForRead:()=>hold,
    responses:{
      [json]:{headers:{'content-type':'application/json'},body:'{}'},
      [manifest]:{headers:{'content-type':'application/vnd.apple.mpegurl'},body},
    },
  });
  await Promise.all(Array.from({length:10},()=>p.win.fetch(json)));
  assert.equal(clones.filter(url=>url===json).length,2);
  await Promise.all(Array.from({length:10},()=>p.win.fetch(manifest)));
  assert.equal(clones.filter(url=>url===manifest).length,3);
  release();
  await new Promise(setImmediate);
  await p.win.fetch(json);
  assert.equal(clones.filter(url=>url===json).length,3);
});

test('a stalled optional response copy is cancelled and releases its slot',async()=>{
  const json='https://site.example/api/player';
  let clones=0,cancelled=0;
  const p=page(json,{'content-type':'application/json'},null,{
    noVideo:true, body:'{}', onClone:()=>clones++, onCancel:()=>cancelled++,
    waitForRead:()=>new Promise(()=>{}),
  });
  await Promise.all([p.win.fetch(json),p.win.fetch(json),p.win.fetch(json)]);
  assert.equal(clones,2);
  p.flush();
  await new Promise(setImmediate);
  assert.equal(cancelled,2);
  await p.win.fetch(json);
  assert.equal(clones,3);
});

test('trusted Vidstack download selection opens a native offer with the selected quality',()=>{
  const p=page();let prevented=false;
  for(const listener of p.listeners.click??[])listener({isTrusted:true,target:p.control,preventDefault(){prevented=true},stopImmediatePropagation(){}});
  assert.equal(prevented,true);
  assert.equal(p.messages.find(m=>m.kind==='download')?.quality,'720p');
});
test('synthetic page clicks cannot trigger a download offer',()=>{
  const p=page();for(const listener of p.listeners.click??[])listener({isTrusted:false,target:p.control,preventDefault(){assert.fail()},stopImmediatePropagation(){}});
  assert.equal(p.messages.some(m=>m.kind==='download'),false);
});

test('trusted player download controls accept validated non-preset heights',()=>{
  for(const quality of ['2880p','4320p']){
    const p=page();p.control.textContent=quality;
    for(const listener of p.listeners.click??[])listener({isTrusted:true,target:p.control,preventDefault(){},stopImmediatePropagation(){}});
    assert.equal(p.messages.find(m=>m.kind==='download')?.quality,quality);
  }
  for(const quality of ['80p','5000p','not-a-quality']){
    const p=page();p.control.textContent=quality;
    for(const listener of p.listeners.click??[])listener({isTrusted:true,target:p.control,preventDefault(){},stopImmediatePropagation(){}});
    assert.equal(p.messages.some(m=>m.kind==='download'),false,quality);
  }
});

test('does not inspect an unrelated image response as a playlist',async()=>{
  const p=page('https://cdn.example/poster.jpg');await p.win.fetch('https://cdn.example/poster.jpg');await new Promise(setImmediate);p.flush();
  assert.equal(p.messages.some(m=>m.origin==='master'),false);
});

test('observes an extensionless attachment without a second network request',async()=>{
  const url='https://cdn.example/get?id=zip&sig=a%2Bb';
  const p=page(url,{'content-type':'application/zip','content-disposition':'attachment; filename="pack.zip"'});
  await p.win.fetch(url);p.flush();
  const found=p.messages.find(m=>m.url===url);
  assert.equal(found?.format,'archive');assert.equal(found?.origin,'attachment');
  assert.equal(found?.disposition,'attachment; filename="pack.zip"');
});
test('keeps confirmed playable audio with no resolution or extension',async()=>{
  const url='https://cdn.example/listen?track=4';
  const p=page(url,{'content-type':'audio/mpeg'});
  await p.win.fetch(url);p.flush();
  const found=p.messages.find(m=>m.url===url);
  assert.equal(found?.format,'audio');assert.equal(found?.origin,'response-media');
});
test('does not suggest a request that would require replaying a POST',async()=>{
  const url='https://cdn.example/export';
  const p=page(url,{'content-type':'application/zip','content-disposition':'attachment; filename="pack.zip"'});
  await p.win.fetch(url,{method:'POST'});p.flush();
  assert.equal(p.messages.some(m=>m.url===url),false);
});
test('does not treat video segments or arbitrary octet-streams as standalone downloads',async()=>{
  const cases=[
    ['video/iso.segment','part.bin'],
    ['video/mp2t','part.bin'],
    ['video/mp2t','segment.ts'],
    ['application/octet-stream','part.bin'],
  ];
  for(const [mime,name] of cases){
    const url='https://cdn.example/'+name;
    const p=page(url,{'content-type':mime});
    await p.win.fetch(url);p.flush();
    assert.equal(p.messages.some(m=>m.url===url),false,mime+' '+name);
  }
});

test('lists declared download anchors before clicking without turning regular pages into files',()=>{
  const url='https://site.example/files/get?token=abc';
  const p=page(playlist,{},url);
  for(const listener of p.listeners.DOMContentLoaded??[])listener();
  p.flush();
  assert.equal(p.messages.find(m=>m.url===url)?.origin,'download-link');
});

test('offers extensionless visible PDF and EPUB anchors from canonical declared link types',()=>{
  const p=page(playlist,{},null,{links:[
    {url:'https://docs.example/get?id=pdf',label:'Download PDF',type:'application/pdf'},
    {url:'https://docs.example/get?id=epub',label:'Download EPUB',type:'application/epub+zip; charset=binary'},
  ]});
  p.listeners.DOMContentLoaded[0]();p.flush();
  const pdf=p.messages.find(m=>m.url==='https://docs.example/get?id=pdf');
  const epub=p.messages.find(m=>m.url==='https://docs.example/get?id=epub');
  assert.equal(pdf?.origin,'download-link');assert.equal(pdf?.mimeHint,'application/pdf');
  assert.equal(epub?.origin,'download-link');assert.equal(epub?.mimeHint,'application/epub+zip');
  assert.equal(pdf?.format,'document');assert.equal(epub?.format,'document');
});

test('does not promote hidden MIME links and keeps contradictory type from overriding extension evidence',()=>{
  const p=page(playlist,{},null,{links:[
    {url:'https://docs.example/hidden',label:'Download',type:'application/pdf',hidden:true},
    {url:'https://docs.example/book.pdf',label:'Download',type:'application/epub+zip'},
    {url:'https://docs.example/no-extension',label:'Download',type:'text/html'},
  ]});
  p.listeners.DOMContentLoaded[0]();p.flush();
  assert.equal(p.messages.some(m=>m.url==='https://docs.example/hidden'),false);
  const pdf=p.messages.find(m=>m.url==='https://docs.example/book.pdf');
  assert.equal(pdf?.origin,'download-link');assert.equal(pdf?.mimeHint,'');
  assert.equal(p.messages.some(m=>m.url==='https://docs.example/no-extension'),false);
});

test('recognizes observed EPUB responses only through the existing successful GET response observer',async()=>{
  const url='https://cdn.example/export?id=epub';
  const p=page(url,{'content-type':'application/epub+zip'});
  await p.win.fetch(url);p.flush();
  const found=p.messages.find(m=>m.url===url);
  assert.equal(found?.format,'document');assert.equal(found?.origin,'response-file');
  assert.equal(found?.mimeHint,'application/epub+zip');
  const post=page(url,{'content-type':'application/epub+zip'});
  await post.win.fetch(url,{method:'POST'});post.flush();
  assert.equal(post.messages.some(m=>m.url===url),false);
});

test('detects a signed audio source declared in a visible player before playback',()=>{
  const url='https://cdn.example/listen?sig=a%2Bb';
  const p=page(playlist,{},null,{audio:url});
  p.listeners.DOMContentLoaded[0]();
  const found=p.messages.find(m=>m.url===url);
  assert.equal(found?.format,'audio');
  assert.equal(found?.mimeHint,'audio/mpeg');
});

test('does not offer DASH/CMAF fragments even when the server labels them video/mp4',async()=>{
  for(const extension of ['m4s','cmfv','cmfa']){
    const url='https://cdn.example/1080p/chunk.'+extension+'?sig=x';
    const p=page(url,{'content-type':'video/mp4'});
    await p.win.fetch(url);
    p.flush();
    assert.equal(p.messages.some(m=>m.url===url),false,extension);
  }
});

test('does not turn a POST response URL into a quality-labelled video candidate',async()=>{
  const url='https://cdn.example/render/720p/file.mp4';
  const p=page(url,{'content-type':'video/mp4'});
  await p.win.fetch(url,{method:'POST'});
  p.flush();
  assert.equal(p.messages.some(m=>m.url===url),false);
});

test('an aborted GET on a reused XHR does not classify the next POST as a download',()=>{
  const url='https://cdn.example/export?sig=x';
  const p=page(url,{'content-type':'application/zip','content-disposition':'attachment; filename="pack.zip"'});
  const xhr=new p.XHR();
  xhr.open('GET',url);
  xhr.open('POST',url);
  xhr.complete();
  assert.equal(p.messages.some(m=>m.url===url),false);
  xhr.open('GET',url);
  xhr.complete();
  assert.equal(p.messages.find(m=>m.url===url)?.format,'archive');
});

test('shows the total from a valid Content-Range, not the size of the partial response',async()=>{
  const url='https://cdn.example/file.mp4';
  const p=page(url,{'content-type':'video/mp4','content-range':'bytes 0-255/1048576','content-length':'256'},null,{status:206});
  await p.win.fetch(url);
  assert.equal(p.messages.find(m=>m.url===url&&m.origin==='response-media')?.estimatedBytes,1048576);
});

test('does not guess a partial download size from an inconsistent or unknown Content-Range',async()=>{
  const url='https://cdn.example/file.mp4';
  for(const range of ['bytes 0-255/*','bytes 0-255/255','bytes 400-255/1048576']){
    const p=page(url,{'content-type':'video/mp4','content-range':range,'content-length':'256'},null,{status:206});
    await p.win.fetch(url);
    assert.equal(p.messages.find(m=>m.url===url&&m.origin==='response-media')?.estimatedBytes,0,range);
  }
});

test('a typed audio track in an MP4 container remains audio in the picker',()=>{
  const url='https://cdn.example/audio.mp4?sig=x';
  const p=page(playlist,{},null,{audio:url});
  p.listeners.DOMContentLoaded[0]();
  assert.equal(p.messages.find(m=>m.url===url)?.format,'audio');
});

test('explicit scan finds ordinary direct links including those below the fold without fetching them',()=>{
  const zip='https://site.example/files/album.ZIP?sig=a%2Bb&part=1';
  const pdf='https://cdn.example/notes.pdf?token=z';
  const audio='https://site.example/track.m4a?sig=z';
  const video='https://site.example/movie-720p.mp4';
  const p=page(playlist,{},null,{noVideo:true,links:[{url:zip},{url:pdf,below:true},{url:audio},{url:video},{url:zip}]});
  p.listeners.DOMContentLoaded[0]();
  assert.equal(p.messages.some(m=>[zip,pdf,audio,video].includes(m.url)),false);
  p.win.__reiScanPlayers(true);
  assert.deepEqual(p.messages.filter(m=>[zip,pdf,audio,video].includes(m.url)).map(m=>[m.url,m.format]),[
    [zip,'archive'],[pdf,'document'],[audio,'audio'],[video,'video'],
  ]);
  assert.equal(p.calls(),0,'listing direct links must not fetch them');
  assert.equal(p.messages.some(m=>m.kind==='download'),false);
});

test('explicit direct file scan keeps package, image, office and archive links out of video routing',()=>{
  const ordinary=['package.xapk','package.apkm','package.apks','report.docx','sheet.xlsx','poster.WEBP','backup.7z','backup.rar'];
  const media=[['voice.aiff','audio'],['clip.avi','video']];
  const ordinaryTypes=['app','app','app','document','document','image','archive','archive'];
  const names=[...ordinary.map((name,index)=>[name,ordinaryTypes[index]]),...media];
  const urls=names.map(([name])=>'https://cdn.example/files/'+name+'?sig=fixture');
  const p=page(playlist,{},null,{noVideo:true,links:urls.map(url=>({url}))});
  p.win.__reiScanPlayers(true);
  const formats=new Map(p.messages.map(x=>[x.url,x.format]));
  for(let i=0;i<urls.length;i++)assert.equal(formats.get(urls[i]),names[i][1],urls[i]);
  assert.equal(p.calls(),0);
  assert.equal(p.messages.some(m=>m.kind==='download'),false);
});

test('explicit scan excludes navigation, hidden links, ads and media fragments',()=>{
  const urls=[
    {url:'https://site.example/watch?file=thing.zip'},
    {url:'https://site.example/show.pdf.html'},
    {url:'https://cdn.example/hidden.zip',hidden:true},
    {url:'https://cdn.example/sponsored.zip',ad:true},
    {url:'https://site.example/segment.ts'},
    {url:'https://site.example/chunk.m4s'},
    {url:'https://u:p@site.example/file.zip'},
    {url:'file:///storage/report.pdf'},
  ];
  const p=page(playlist,{},null,{links:urls});
  p.win.__reiScanPlayers(true);
  assert.equal(p.messages.some(m=>urls.some(u=>u.url===m.url)),false);
});

test('does not offer an advertising landing page even when it is marked download or labelled video',async()=>{
  const url='https://ads-fixture.example/landers/campaign/index.php?video=1';
  const p=page(url,{'content-type':'video/mp4'},url,{noVideo:true});
  p.listeners.DOMContentLoaded[0]();
  await p.win.fetch(url);
  assert.equal(p.messages.some(m=>m.url===url),false);
});

test('a real extensionless media response remains eligible',async()=>{
  const url='https://media.example/stream.php?token=a%2Bb';
  const p=page(url,{'content-type':'video/mp4'},null,{noVideo:true});
  await p.win.fetch(url);
  assert.equal(p.messages.find(m=>m.url===url)?.origin,'response-media');
});

test('classifies extensionless generic media only after an explicit media Accept and matching byte range',async()=>{
  const url='https://cdn.example/get?id=42&sig=a%2Bb';
  const p=page(url,{'content-type':'application/octet-stream','content-range':'bytes 0-255/1048576','content-length':'256'},null,{noVideo:true,status:206});
  await p.win.fetch(url,{headers:{Accept:'video/mp4',Range:'bytes=0-255'}});
  const found=p.messages.find(m=>m.url===url&&m.origin==='range-media');
  assert.equal(found?.format,'video');
  assert.equal(found?.mimeHint,'video/mp4');
  assert.equal(found?.estimatedBytes,1048576);
  assert.equal(found?.url,url,'signature and query parameters remain intact');
});

test('does not promote extensionless generic responses without a valid explicit media range',async()=>{
  const url='https://cdn.example/get?id=42';
  const invalid=[
    {status:206,range:'bytes 0-255/1048576',length:'256',headers:{Accept:'video/mp4'}},
    {status:206,range:'bytes 0-255/1048576',length:'256',headers:{Accept:'*/*',Range:'bytes=0-255'}},
    {status:206,range:'bytes 0-255/1048576',length:'256',headers:{Accept:'video/mp4',Range:'bytes=256-511'}},
    {status:206,range:'bytes 0-255/*',length:'256',headers:{Accept:'video/mp4',Range:'bytes=0-255'}},
    {status:206,range:'bytes 0-255/1048576',length:'128',headers:{Accept:'video/mp4',Range:'bytes=0-255'}},
    {status:200,range:'',length:'1048576',headers:{Accept:'video/mp4',Range:'bytes=0-255'}},
  ];
  for(const entry of invalid){
    const p=page(url,{'content-type':'application/octet-stream','content-range':entry.range,'content-length':entry.length},null,{noVideo:true,status:entry.status});
    await p.win.fetch(url,{headers:entry.headers});
    assert.equal(p.messages.some(m=>m.url===url),false,JSON.stringify(entry));
  }
});

test('XHR must carry the same explicit Accept and valid Range evidence',()=>{
  const url='https://cdn.example/audio?id=7&sig=x';
  const p=page(url,{'content-type':'application/octet-stream','content-range':'bytes 0-99/9000','content-length':'100'},null,{noVideo:true,status:206});
  const xhr=new p.XHR();
  xhr.open('GET',url);
  xhr.setRequestHeader('Accept','audio/mpeg');
  xhr.setRequestHeader('Range','bytes=0-99');
  xhr.complete();
  const found=p.messages.find(m=>m.url===url&&m.origin==='range-media');
  assert.equal(found?.format,'audio');
  assert.equal(found?.mimeHint,'audio/mpeg');
  assert.equal(found?.estimatedBytes,9000);
});

test('suppresses a TS response only when its exact signed URL appears in a loaded HLS manifest',async()=>{
  const manifest='https://cdn.example/hls/media.m3u8?token=playlist';
  const segment='https://cdn.example/hls/part-1.ts?sig=segment%2Bone';
  const unrelated='https://cdn.example/hls/part-2.ts?sig=other';
  const playlistText='#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\npart-1.ts?sig=segment%2Bone\n#EXT-X-ENDLIST\n';
  const responses={
    [manifest]:{headers:{'content-type':'application/vnd.apple.mpegurl'},body:playlistText},
    [segment]:{headers:{'content-type':'video/mp4'}},
    [unrelated]:{headers:{'content-type':'video/mp4'}},
  };
  const p=page(manifest,{},null,{noVideo:true,responses});
  await p.win.fetch(manifest);
  await new Promise(setImmediate);
  await new Promise(setImmediate);
  await p.win.fetch(segment);
  await p.win.fetch(unrelated);
  assert.equal(p.messages.some(m=>m.url===segment),false);
  assert.equal(p.messages.find(m=>m.url===unrelated)?.origin,'response-media');
});


test('automatically lists visible direct files that are explicitly labelled as download, without opening them',()=>{
  const signed='https://cdn.example/archive.zip?sig=a%2Bb&x=10';
  const labelled='https://site.example/book.pdf';
  const rel='https://site.example/manual.epub';
  const mismatches=[
    {url:'https://site.example/archive.zip',label:'Read online'},
    {url:'https://site.example/watch?file=movie.mp4',label:'Baixar vídeo'},
    {url:'https://cdn.example/hidden.zip',label:'Download',hidden:true},
    {url:'https://cdn.example/after.pdf',aria:'Download PDF',below:true},
    {url:'https://site.example/sponsored.zip',label:'Baixar',ad:true},
    {url:'https://site.example/chunk.m4s',label:'Download'},
  ];
  const p=page(playlist,{},null,{noVideo:true,links:[{url:signed,label:'Baixar ZIP'},
    {url:labelled,aria:'Download PDF'},{url:rel,rel:'download'},...mismatches]});
  p.listeners.DOMContentLoaded[0]();
  p.win.__reiScanPlayers(false);
  const offers=p.messages.filter(m=>m.kind==='option'&&m.origin==='download-link');
  assert.deepEqual(offers.map(m=>m.url),[signed,labelled,rel]);
  assert.equal(p.calls(),0);
  assert.equal(p.messages.some(m=>m.kind==='download'),false);
});


test('checks a late visible download even when the page goes idle inside the scan interval',()=>{
  const late='https://site.example/late.zip';
  const model=page(playlist,{},null,{noVideo:true,links:[{url:late,label:'Baixar arquivo'}]});
  const p=page(playlist,{},null,{noVideo:true});
  p.listeners.DOMContentLoaded[0]();
  p.ordinary.push(model.ordinary[0]);
  p.win.__reiScanPlayers(false);
  p.flush();
  assert.equal(p.messages.filter(m=>m.kind==='option'&&m.url===late).length,1);
  assert.equal(p.calls(),0);
});

test('recognizes inline PDF and ZIP already fetched through signed extensionless links', async()=>{
  for (const mime of ['application/pdf','application/zip']) {
    const url='https://cdn.example/export?id=42&sig=a%2Bb';
    const p=page(url,{'content-type':mime,'content-disposition':'inline','content-length':'128000'},null,{noVideo:true});
    await p.win.fetch(url);p.flush();
    const found=p.messages.find(m=>m.url===url);
    assert.equal(found?.format,mime==='application/pdf'?'document':'archive');
    assert.equal(found?.origin,'response-file');
    assert.equal(found?.mimeHint,mime);
    assert.equal(found?.estimatedBytes,128000);
    assert.equal(p.calls(),1);
  }
});

test('never treats POST, generic binary or failed document requests as inline files', async()=>{
  const url='https://cdn.example/export?id=42';
  for (const [mime,method,status] of [['application/pdf','POST',200],['application/json','POST',200],
    ['text/html','POST',200],['application/zip','GET',403],['application/octet-stream','GET',200],
    ['application/json','GET',200],['text/html','GET',200]]) {
    const p=page(url,{'content-type':mime},null,{noVideo:true,status});
    await p.win.fetch(url,{method});p.flush();
    assert.equal(p.messages.some(m=>m.url===url),false,mime+' '+method+' HTTP '+status);
  }
});

const galleryScript = fs.readFileSync(
  path.join(__dirname, '../../main/kotlin/com/reivex/browser/downloads/BrowserImageCapture.kt'), 'utf8'
).split('private val SCRIPT = """')[1].split('""".trimIndent()')[0];
function galleryFixture(entries) {
  let requests = 0;
  class ImageElement {
    constructor({src, current=src, variants='', loaded=true, below=false, tainted=false, pictureSources=[]}) {
      this.src=src; this.currentSrc=current; this.nodeType=1; this.parentElement=null;
      this.naturalWidth=loaded?1440:0; this.naturalHeight=loaded?960:0;
      this.below=below; this.variants=variants; this.tainted=tainted; this.alt='Exemplo';
      this.picture=pictureSources.length?{querySelectorAll:()=>pictureSources.map(s=>({
        getAttribute:k=>k==='srcset'?s.srcset:k==='media'?s.media||'':k==='type'?s.type||'':null
      }))}:null;
    }
    getAttribute(name) { return name==='srcset'?this.variants:null; }
    getBoundingClientRect() { return {top:this.below?901:20,bottom:this.below?951:170,left:5,right:160,width:155,height:150}; }
    closest() { return this.picture; }
  }
  const document={images: entries.map(x=>new ImageElement(x)),createElement(kind){
    assert.equal(kind,'canvas');
    let source;
    return {getContext:()=>({drawImage(img){source=img;}}),toDataURL(){
      if(source.tainted) throw Error('tainted');
      return 'data:image/jpeg;base64,abcdefghijkl';
    }};
  }};
  const raw=vm.runInNewContext(galleryScript,{
    URL, document, HTMLImageElement:ImageElement, location:{href:'https://site.example/page#section',protocol:'https:'},
    innerWidth:400,innerHeight:800,getComputedStyle:()=>({display:'block',visibility:'visible',opacity:'1'}),
    matchMedia:query=>({matches:query==='wide'}),
    fetch(){requests++;throw Error('unexpected fetch');}
  });
  assert.equal(requests,0);
  return JSON.parse(raw);
}
test('gallery shows only loaded images in the viewport without fetching any new source',()=>{
  const result=galleryFixture([{src:'/visible.jpg'},{src:'/below.jpg',below:true},{src:'/pending.jpg',loaded:false}]);
  assert.equal(result.page,'https://site.example/page#section');
  assert.deepEqual(result.images.map(row=>[row.url,row.width,row.preview]),[
    ['https://site.example/visible.jpg',1440,'abcdefghijkl'],
  ]);
});
test('gallery keeps declared responsive alternatives and does not fake tainted thumbnails',()=>{
  const result=galleryFixture([
    {src:'/photo.jpg',current:'/photo.jpg',variants:'/photo.jpg 400w, /extra.webp 1600w',tainted:true},
    {src:'/second.jpg',variants:'/second.jpg 800w, /second-large.webp 1600w'},
  ]);
  const rows=new Map(result.images.map(x=>[x.url,x]));
  assert.equal(rows.get('https://site.example/photo.jpg').preview,'');
  assert.equal(rows.get('https://site.example/extra.webp').responsive,true);
  assert.equal(rows.get('https://site.example/extra.webp').width,0);
  assert.equal(rows.get('https://site.example/second.jpg').responsive,false);
  assert.equal(rows.get('https://site.example/second.jpg').width,1440);
});

test('gallery ranks only the matching picture srcset, preserving unrelated choices for manual review',()=>{
  const result=galleryFixture([{
    src:'/fallback.jpg',current:'/wide-2x.jpg',
    variants:'/fallback.jpg 400w, /fallback-large.jpg 1600w',
    pictureSources:[
      {media:'narrow',srcset:'/narrow.jpg 240w, /narrow-large.jpg 800w'},
      {media:'wide',type:'image/webp',srcset:'/wide-1x.jpg 1x, /wide-2x.jpg 2x'},
    ]
  }]);
  assert.deepEqual(result.images.filter(row=>row.variantGroup).map(row=>[row.url,row.descriptorType,row.descriptorValue]),[
    ['https://site.example/wide-2x.jpg','x',2],
    ['https://site.example/wide-1x.jpg','x',1],
  ]);
  assert.ok(result.images.some(row=>row.url.endsWith('/narrow-large.jpg') && !row.variantGroup));
});

test('gallery never assigns a rank to ambiguous or invalid srcsets',()=>{
  const result=galleryFixture([
    {src:'/repeat.jpg',current:'/repeat.jpg',variants:'/repeat.jpg 1x, /repeat.jpg 2x'},
    {src:'/invalid.jpg',current:'/invalid.jpg',variants:'/invalid.jpg 800w, /bad.jpg -2w'},
    {src:'/mixed.jpg',current:'/mixed.jpg',variants:'/mixed.jpg 800w, /other.jpg 2x'},
  ]);
  assert.equal(result.images.filter(row=>row.url==='https://site.example/repeat.jpg').length,1);
  assert.equal(result.images.filter(row=>row.url==='https://site.example/invalid.jpg').length,1);
  assert.ok(result.images.some(row=>row.url.endsWith('/bad.jpg') && !row.variantGroup));
  assert.equal(result.images.filter(row=>row.url==='https://site.example/mixed.jpg').length,1);
  assert.ok(result.images.some(row=>row.url.endsWith('/other.jpg') && !row.variantGroup));
  assert.equal(result.images.filter(row=>row.variantGroup).length,0);
});
