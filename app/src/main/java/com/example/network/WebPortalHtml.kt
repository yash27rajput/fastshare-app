package com.example.network

/**
 * Generates the self-contained Web Sharing browser portal HTML.
 *
 * Security properties:
 * - Authenticates via POST /api/auth with JSON body (never PIN in URL query params).
 * - Holds bearer session token strictly in JavaScript memory (never localStorage/sessionStorage).
 * - Requests short-lived single-use download tickets via POST /api/download-ticket before downloading.
 * - Uses safe textContent DOM manipulation to prevent XSS from untrusted filenames.
 * - Clearly informs users that Web Sharing runs over local Wi-Fi HTTP without falsely claiming TLS.
 */
internal object WebPortalHtml {

    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    private fun escapeJsString(text: String): String = text
        .replace("\\", "\\\\")
        .replace("'", "\\'")
        .replace("\"", "\\\"")
        .replace("\n", " ")
        .replace("\r", " ")
        .replace("<", "\\u003c")
        .replace(">", "\\u003e")

    fun build(deviceName: String): String {
        val safeName = escapeHtml(deviceName)
        val safeJsName = escapeJsString(deviceName)
        return """
<!DOCTYPE html>
<html lang="gu">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1" />
  <title>Fast Share — $safeName</title>
  <style>
    :root{--bg:#121317;--card:#1e2026;--card2:#272a32;--border:rgba(255,255,255,.1);--pri:#a8c7fa;--onpri:#062e6f;--pill:#004a77;--onpill:#c2e7ff;--txt:#e6e8ec;--mut:#a7adb7;--ok:#7dd3a8;--err:#f28b82}
    *{box-sizing:border-box}
    body{margin:0;min-height:100vh;background:var(--bg);color:var(--txt);font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;padding:16px;display:flex;justify-content:center;align-items:flex-start}
    .wrap{width:100%;max-width:540px;display:flex;flex-direction:column;gap:14px}
    .card{background:var(--card);border:1px solid var(--border);border-radius:24px;padding:20px}
    .top{display:flex;justify-content:space-between;align-items:center;gap:10px}
    h1{margin:0;font-size:21px;color:var(--pri)}
    .sub{margin:4px 0 0;font-size:13px;color:var(--mut)}
    .note{margin:8px 0 0;font-size:11px;color:var(--mut)}
    .chip{background:var(--card2);color:var(--pri);border:1px solid var(--border);border-radius:999px;padding:7px 13px;font-size:12px;font-weight:700;cursor:pointer}
    .pinRow{display:flex;gap:8px;margin-top:14px}
    input[type=password],input[type=text]{flex:1;padding:12px 14px;border-radius:14px;border:1px solid var(--border);background:var(--card2);color:#fff;font-size:16px;letter-spacing:3px;font-family:ui-monospace,monospace}
    .btn{padding:12px 18px;border:none;border-radius:999px;background:var(--pri);color:var(--onpri);font-weight:700;font-size:14px;cursor:pointer;white-space:nowrap}
    .btn:disabled{opacity:.45;cursor:not-allowed}
    .btn2{padding:10px 14px;border:1px solid var(--border);border-radius:999px;background:var(--pill);color:var(--onpill);font-weight:600;font-size:13px;cursor:pointer}
    .btnCancel{padding:8px 14px;border:1px solid rgba(242,139,130,.35);border-radius:999px;background:rgba(242,139,130,.14);color:var(--err);font-weight:700;font-size:12px;cursor:pointer;margin-top:8px}
    .tabs{display:grid;grid-template-columns:1fr 1fr;gap:6px;background:var(--card2);padding:5px;border-radius:999px;border:1px solid var(--border)}
    .tab{padding:11px 10px;border:none;border-radius:999px;background:transparent;color:var(--mut);font-weight:700;font-size:14px;cursor:pointer}
    .tab.active{background:var(--pill);color:var(--onpill)}
    .drop{border:2px dashed rgba(168,199,250,.38);border-radius:18px;padding:24px 16px;text-align:center;background:var(--card2);cursor:pointer;transition:.15s}
    .drop.over{border-color:var(--pri);background:rgba(168,199,250,.12)}
    .drop strong{display:block;font-size:15px;margin-bottom:4px}
    .drop span{font-size:12px;color:var(--mut)}
    .pickRow{display:flex;gap:8px;margin-top:10px;flex-wrap:wrap}
    .list{display:flex;flex-direction:column;gap:8px;margin-top:12px}
    .item{display:flex;align-items:center;justify-content:space-between;gap:10px;background:var(--card2);border:1px solid var(--border);border-radius:16px;padding:11px 13px}
    .meta{min-width:0;flex:1}
    .fname{font-size:14px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
    .fsize{font-size:12px;color:var(--mut);font-family:ui-monospace,monospace;margin-top:2px}
    .progWrap{margin-top:12px;display:none;text-align:center}
    .bar{height:8px;background:rgba(255,255,255,.12);border-radius:999px;overflow:hidden}
    .fill{height:100%;width:0;background:var(--pri);transition:width .1s}
    .stat{margin-top:8px;font-size:13px;color:var(--onpill);text-align:center}
    .ok{color:var(--ok)}
    .err{color:var(--err)}
    .rowBetween{display:flex;justify-content:space-between;align-items:center;gap:8px;flex-wrap:wrap}
    .empty{text-align:center;color:var(--mut);font-size:13px;padding:20px 8px}
    .hide{display:none}
  </style>
</head>
<body>
  <div class="wrap">
    <div class="card">
      <div class="top">
        <div>
          <h1>Fast Share Web</h1>
          <p class="sub"><span id="tConn">Connected to</span> <strong>$safeName</strong></p>
        </div>
        <button class="chip" id="langBtn" onclick="toggleLang()">EN</button>
      </div>
      <div class="pinRow">
        <input id="pin" type="password" inputmode="numeric" maxlength="4" autocomplete="one-time-code" placeholder="4-digit PIN" />
        <button class="btn" id="unlockBtn" onclick="authenticateAndLoad()">Connect</button>
      </div>
      <div id="pinStatus" class="stat"></div>
      <p class="note" id="tNetNote">Local Wi-Fi HTTP transfer — use only on trusted local networks.</p>
    </div>

    <div class="tabs">
      <button class="tab active" id="tabSend" onclick="switchTab('send')">Send to Phone</button>
      <button class="tab" id="tabRecv" onclick="switchTab('recv')">Receive from Phone</button>
    </div>

    <div class="card" id="panelSend">
      <div class="drop" id="dropZone" onclick="document.getElementById('fileInput').click()">
        <strong id="tDropTitle">Tap to choose files or Drop here</strong>
        <span id="tDropSub">Multiple photos, videos, documents or folders supported</span>
        <input id="fileInput" type="file" multiple class="hide" />
        <input id="folderInput" type="file" webkitdirectory directory multiple class="hide" />
      </div>
      <div class="pickRow">
        <button type="button" class="btn2" id="pickFilesBtn" onclick="document.getElementById('fileInput').click()" style="flex:1">Files</button>
        <button type="button" class="btn2" id="pickFolderBtn" onclick="document.getElementById('folderInput').click()" style="flex:1">Folder</button>
      </div>
      <div id="pickedList" class="list"></div>
      <button class="btn" id="uploadBtn" style="width:100%;margin-top:14px" onclick="uploadAll()" disabled>Send Files</button>
      <div class="progWrap" id="progWrap">
        <div class="bar"><div class="fill" id="progFill"></div></div>
        <div class="stat" id="uploadStatus"></div>
        <button type="button" class="btnCancel hide" id="cancelUploadBtn" onclick="cancelUpload()">Cancel Upload</button>
      </div>
    </div>

    <div class="card hide" id="panelRecv">
      <div class="rowBetween">
        <strong id="tSharedTitle" style="font-size:15px">Files from $safeName</strong>
        <div style="display:flex;gap:6px">
          <button class="btn2" id="refreshBtn" onclick="loadSharedFiles()">Refresh</button>
          <button class="btn" id="dlAllBtn" onclick="downloadAll()" style="padding:9px 14px;font-size:13px" disabled>Download All</button>
        </div>
      </div>
      <div id="sharedList" class="list"><div class="empty" id="tEnterPinFirst">Enter PIN and tap Connect to view files shared from phone.</div></div>
    </div>
  </div>

<script>
const T = {
  gu: {
    langBtn:'EN', conn:'જોડાયેલ ડિવાઇસ:', unlock:'જોડાઓ', pinPh:'4-અંકનો PIN',
    netNote:'લોકલ Wi-Fi HTTP ટ્રાન્સફર — ફક્ત વિશ્વાસપાત્ર લોકલ નેટવર્ક પર જ વાપરો.',
    tabSend:'📤 ફોનમાં મોકલો', tabRecv:'📥 ફોનમાંથી મેળવો',
    dropTitle:'ફાઇલો પસંદ કરવા ટેપ કરો (અથવા અહીં ડ્રોપ કરો)',
    dropSub:'ફોટો, વિડિયો, PDF કે આખું ફોલ્ડર એકસાથે મોકલો',
    pickFiles:'ફાઇલો પસંદ કરો', pickFolder:'ફોલ્ડર પસંદ કરો',
    sendBtn:'ફાઇલો મોકલો', cancelUpload:'અપલોડ રદ કરો', cancelled:'અપલોડ રદ કરવામાં આવ્યો.',
    tooLarge:'ફાઇલ મહત્તમ સાઇઝ મર્યાદા કરતા મોટી છે:',
    sharedTitle:'$safeJsName પરથી શેર કરેલી ફાઇલો',
    refresh:'રિફ્રેશ', dlAll:'બધી ડાઉનલોડ', dl:'ડાઉનલોડ',
    enterPin:'પહેલાં 4-અંકનો PIN દાખલ કરી જોડાઓ.',
    sessionExpired:'સેશન સમાપ્ત થયું. ફરીથી PIN દાખલ કરી જોડાઓ.',
    noShared:'ફોન પર Send ટેબમાં ફાઇલો પસંદ કરો — તે અહીં ડાઉનલોડ માટે દેખાશે.',
    connected:'જોડાણ સફળ ✓', uploading:'મોકલી રહ્યું છે', done:'પૂર્ણ ✓', fail:'નિષ્ફળ'
  },
  en: {
    langBtn:'ગુજ', conn:'Connected to', unlock:'Connect', pinPh:'4-digit PIN',
    netNote:'Local Wi-Fi HTTP transfer — use only on trusted local networks.',
    tabSend:'📤 Send to Phone', tabRecv:'📥 Receive from Phone',
    dropTitle:'Tap to choose files or Drop here',
    dropSub:'Photos, videos, documents or folders supported',
    pickFiles:'Choose Files', pickFolder:'Choose Folder',
    sendBtn:'Send Files', cancelUpload:'Cancel Upload', cancelled:'Upload cancelled.',
    tooLarge:'File exceeds device upload size limit:',
    sharedTitle:'Files shared by $safeJsName',
    refresh:'Refresh', dlAll:'Download All', dl:'Download',
    enterPin:'Enter the 4-digit PIN and tap Connect first.',
    sessionExpired:'Session expired. Enter PIN and tap Connect again.',
    noShared:'Select files in the Send tab on the phone — they will appear here for download.',
    connected:'Connected ✓', uploading:'Uploading', done:'Done ✓', fail:'Failed'
  }
};
let lang = 'gu';
let picked = [];
let sharedFiles = [];
let authToken = null;
let maxUploadBytes = 0;
let activeUploadXhr = null;
let uploadAborted = false;

function fmtSize(b){
  if(!b||b<=0) return '0 B';
  const u=['B','KB','MB','GB','TB']; let i=0; let v=b;
  while(v>=1024&&i<u.length-1){v/=1024;i++;}
  return v.toFixed(i>1?1:0)+' '+u[i];
}
function applyLang(){
  const s=T[lang];
  document.getElementById('langBtn').textContent=s.langBtn;
  document.getElementById('tConn').textContent=s.conn;
  document.getElementById('unlockBtn').textContent=s.unlock;
  document.getElementById('pin').placeholder=s.pinPh;
  document.getElementById('tNetNote').textContent=s.netNote;
  document.getElementById('tabSend').textContent=s.tabSend;
  document.getElementById('tabRecv').textContent=s.tabRecv;
  document.getElementById('tDropTitle').textContent=s.dropTitle;
  document.getElementById('tDropSub').textContent=s.dropSub;
  document.getElementById('pickFilesBtn').textContent=s.pickFiles;
  document.getElementById('pickFolderBtn').textContent=s.pickFolder;
  document.getElementById('uploadBtn').textContent=s.sendBtn;
  document.getElementById('cancelUploadBtn').textContent=s.cancelUpload;
  document.getElementById('tSharedTitle').textContent=s.sharedTitle;
  document.getElementById('refreshBtn').textContent=s.refresh;
  document.getElementById('dlAllBtn').textContent=s.dlAll;
  renderShared();
}
function toggleLang(){ lang = lang==='gu'?'en':'gu'; applyLang(); }
function switchTab(t){
  document.getElementById('panelSend').classList.toggle('hide', t!=='send');
  document.getElementById('panelRecv').classList.toggle('hide', t!=='recv');
  document.getElementById('tabSend').classList.toggle('active', t==='send');
  document.getElementById('tabRecv').classList.toggle('active', t==='recv');
  if(t==='recv' && authToken) loadSharedFiles();
}
function getPin(){ return document.getElementById('pin').value.trim(); }

function setPicked(fileList){
  picked = Array.from(fileList||[]).filter(f=>f && typeof f.size==='number');
  const box = document.getElementById('pickedList');
  box.textContent='';
  let oversized = null;
  picked.forEach((f, idx)=>{
    const d=document.createElement('div'); d.className='item';
    const m=document.createElement('div'); m.className='meta';
    const n=document.createElement('div'); n.className='fname'; n.textContent=f.name;
    const sz=document.createElement('div'); sz.className='fsize'; sz.textContent=fmtSize(f.size);
    if(maxUploadBytes>0 && f.size>maxUploadBytes){
      oversized = f.name;
      sz.className='fsize err';
    }
    m.appendChild(n); m.appendChild(sz);
    const rm=document.createElement('button');
    rm.type='button'; rm.className='btn2'; rm.textContent='✕';
    rm.style.padding='6px 10px';
    rm.onclick=()=>{ picked.splice(idx,1); setPicked(picked); };
    d.appendChild(m); d.appendChild(rm);
    box.appendChild(d);
  });
  const st=document.getElementById('uploadStatus');
  if(oversized){
    document.getElementById('progWrap').style.display='block';
    st.className='stat err';
    st.textContent=T[lang].tooLarge+' '+oversized+' ('+fmtSize(maxUploadBytes)+')';
    document.getElementById('uploadBtn').disabled=true;
  } else {
    document.getElementById('uploadBtn').disabled = picked.length===0;
  }
}

async function collectDroppedFiles(dataTransfer){
  const items = dataTransfer && dataTransfer.items;
  if(!items || !items.length || !items[0].webkitGetAsEntry){
    return Array.from((dataTransfer && dataTransfer.files) || []);
  }
  const files = [];
  const queue = [];
  for(let i=0;i<items.length;i++){
    const entry = items[i].webkitGetAsEntry();
    if(entry) queue.push(entry);
  }
  while(queue.length && files.length < 1000){
    const entry = queue.shift();
    if(entry.isFile){
      await new Promise(res=>entry.file(f=>{ files.push(f); res(); }, ()=>res()));
    } else if(entry.isDirectory){
      const reader = entry.createReader();
      let batch = [];
      do{
        batch = await new Promise(res=>reader.readEntries(res, ()=>res([])));
        for(const child of batch) queue.push(child);
      }while(batch.length && files.length < 1000);
    }
  }
  return files;
}

document.getElementById('fileInput').addEventListener('change', e=>setPicked(e.target.files));
document.getElementById('folderInput').addEventListener('change', e=>setPicked(e.target.files));
const dz=document.getElementById('dropZone');
dz.addEventListener('dragover', e=>{e.preventDefault();dz.classList.add('over');});
dz.addEventListener('dragleave', ()=>dz.classList.remove('over'));
dz.addEventListener('drop', async e=>{
  e.preventDefault();
  dz.classList.remove('over');
  const dropped = await collectDroppedFiles(e.dataTransfer);
  setPicked(dropped);
});

async function ensureAuthenticated(){
  if(authToken) return true;
  const pin=getPin();
  const ps=document.getElementById('pinStatus');
  if(pin.length!==4){
    ps.className='stat err';
    ps.textContent=T[lang].enterPin;
    return false;
  }
  const res=await fetch('/api/auth',{
    method:'POST',
    headers:{'Content-Type':'application/json'},
    body:JSON.stringify({pin:pin})
  });
  let data={};
  try{ data=await res.json(); }catch(_){}
  if(!res.ok){
    authToken=null;
    ps.className='stat err';
    ps.textContent=data.error||('Error '+res.status);
    return false;
  }
  authToken=data.token;
  document.getElementById('pin').value='';
  ps.className='stat ok';
  ps.textContent=T[lang].connected;
  return true;
}

async function authenticateAndLoad(){
  authToken=null;
  const ok=await ensureAuthenticated();
  if(ok) await loadSharedFiles();
}

function cancelUpload(){
  uploadAborted = true;
  if(activeUploadXhr){
    try{ activeUploadXhr.abort(); }catch(_){}
  }
}

function uploadOne(file, idx, total){
  return new Promise((resolve, reject)=>{
    const xhr=new XMLHttpRequest();
    activeUploadXhr = xhr;
    const start=Date.now();
    xhr.open('POST','/upload',true);
    xhr.setRequestHeader('Authorization','Bearer '+authToken);
    xhr.setRequestHeader('Content-Type', file.type||'application/octet-stream');
    xhr.setRequestHeader('X-File-Name', encodeURIComponent(file.name));
    xhr.upload.onprogress=e=>{
      if(e.lengthComputable){
        const pct=Math.round((e.loaded/e.total)*100);
        const sec=Math.max((Date.now()-start)/1000,0.1);
        const bps=e.loaded/sec;
        const spd=fmtSize(bps)+'/s';
        const spm=fmtSize(bps*60)+'/min';
        const remSec=bps>0?Math.ceil(Math.max(0,e.total-e.loaded)/bps):0;
        const eta=remSec>=60?(Math.floor(remSec/60)+'m '+String(remSec%60).padStart(2,'0')+'s'):(remSec+'s');
        document.getElementById('progFill').style.width=pct+'%';
        document.getElementById('uploadStatus').textContent=
          T[lang].uploading+' ('+(idx+1)+'/'+total+'): '+file.name+' • '+pct+'% • '+spd+' ('+spm+') • '+eta;
      }
    };
    xhr.onload=()=>{
      activeUploadXhr=null;
      if(xhr.status>=200&&xhr.status<300) resolve();
      else{
        if(xhr.status===401) authToken=null;
        let msg='Error '+xhr.status;
        try{msg=JSON.parse(xhr.responseText).error||msg;}catch(_){}
        reject(new Error(msg));
      }
    };
    xhr.onabort=()=>{ activeUploadXhr=null; reject(new Error('__ABORTED__')); };
    xhr.onerror=()=>{ activeUploadXhr=null; reject(new Error('Network error')); };
    xhr.send(file);
  });
}

async function uploadAll(){
  const st=document.getElementById('uploadStatus');
  const cancelBtn=document.getElementById('cancelUploadBtn');
  document.getElementById('progWrap').style.display='block';
  if(!picked.length) return;
  if(maxUploadBytes>0 && picked.some(f=>f.size>maxUploadBytes)){
    st.className='stat err';
    st.textContent=T[lang].tooLarge+' '+fmtSize(maxUploadBytes);
    return;
  }
  const authed=await ensureAuthenticated();
  if(!authed){
    st.className='stat err';
    st.textContent=T[lang].enterPin;
    return;
  }
  uploadAborted=false;
  document.getElementById('uploadBtn').disabled=true;
  cancelBtn.classList.remove('hide');
  st.className='stat';
  try{
    for(let i=0;i<picked.length;i++){
      if(uploadAborted) throw new Error('__ABORTED__');
      document.getElementById('progFill').style.width='0%';
      await uploadOne(picked[i], i, picked.length);
    }
    document.getElementById('progFill').style.width='100%';
    st.className='stat ok';
    st.textContent=T[lang].done+' ('+picked.length+')';
    picked=[];
    document.getElementById('fileInput').value='';
    document.getElementById('folderInput').value='';
    document.getElementById('pickedList').textContent='';
  }catch(e){
    st.className='stat err';
    st.textContent=(e && e.message==='__ABORTED__') ? T[lang].cancelled : (T[lang].fail+': '+e.message);
  }finally{
    activeUploadXhr=null;
    cancelBtn.classList.add('hide');
    document.getElementById('uploadBtn').disabled=picked.length===0;
  }
}

async function loadSharedFiles(){
  const ps=document.getElementById('pinStatus');
  if(!authToken){
    const ok=await ensureAuthenticated();
    if(!ok) return;
  }
  try{
    const res=await fetch('/api/files',{headers:{'Authorization':'Bearer '+authToken}});
    let data={};
    try{ data=await res.json(); }catch(_){}
    if(!res.ok){
      if(res.status===401){
        authToken=null;
        ps.className='stat err';
        ps.textContent=T[lang].sessionExpired;
      }else{
        ps.className='stat err';
        ps.textContent=data.error||('Error '+res.status);
      }
      renderShared();
      return;
    }
    sharedFiles=data.files||[];
    ps.className='stat ok';
    ps.textContent=T[lang].connected+' ('+sharedFiles.length+')';
    renderShared();
  }catch(e){
    ps.className='stat err';
    ps.textContent=e.message;
  }
}

async function triggerSecureDownload(file){
  const ps=document.getElementById('pinStatus');
  if(!authToken){
    ps.className='stat err';
    ps.textContent=T[lang].sessionExpired;
    return;
  }
  try{
    const res=await fetch('/api/download-ticket',{
      method:'POST',
      headers:{
        'Authorization':'Bearer '+authToken,
        'Content-Type':'application/json'
      },
      body:JSON.stringify({id:file.id})
    });
    const data=await res.json();
    if(!res.ok || !data.ticket){
      if(res.status===401) authToken=null;
      ps.className='stat err';
      ps.textContent=data.error||T[lang].sessionExpired;
      return;
    }
    const a=document.createElement('a');
    a.href='/download?id='+encodeURIComponent(file.id)+'&ticket='+encodeURIComponent(data.ticket);
    a.download=file.name;
    document.body.appendChild(a);
    a.click();
    a.remove();
  }catch(e){
    ps.className='stat err';
    ps.textContent=e.message;
  }
}

function renderShared(){
  const box=document.getElementById('sharedList');
  const dlAllBtn=document.getElementById('dlAllBtn');
  if(!authToken){
    dlAllBtn.disabled=true;
    return;
  }
  box.textContent='';
  if(!sharedFiles.length){
    dlAllBtn.disabled=true;
    const e=document.createElement('div');
    e.className='empty';
    e.textContent=T[lang].noShared;
    box.appendChild(e);
    return;
  }
  dlAllBtn.disabled=false;
  sharedFiles.forEach(f=>{
    const row=document.createElement('div'); row.className='item';
    const meta=document.createElement('div'); meta.className='meta';
    const nm=document.createElement('div'); nm.className='fname'; nm.textContent=f.name;
    const sz=document.createElement('div'); sz.className='fsize'; sz.textContent=fmtSize(f.size);
    meta.appendChild(nm); meta.appendChild(sz);
    const btn=document.createElement('button');
    btn.type='button';
    btn.className='btn2';
    btn.textContent=T[lang].dl;
    btn.onclick=()=>triggerSecureDownload(f);
    row.appendChild(meta); row.appendChild(btn);
    box.appendChild(row);
  });
}

async function downloadAll(){
  for(let i=0;i<sharedFiles.length;i++){
    await triggerSecureDownload(sharedFiles[i]);
    await new Promise(r=>setTimeout(r, 450));
  }
}

async function fetchPortalCapabilities(){
  try{
    const res=await fetch('/info');
    if(res.ok){
      const info=await res.json();
      if(typeof info.maxUploadBytes==='number' && info.maxUploadBytes>0){
        maxUploadBytes=info.maxUploadBytes;
      }
    }
  }catch(_){}
}

(function init(){
  applyLang();
  fetchPortalCapabilities();
  // Strip any accidental query params from browser URL bar for cleanliness
  if(location.search && window.history && window.history.replaceState){
    window.history.replaceState({}, document.title, location.pathname);
  }
  setInterval(()=>{ if(authToken && !document.getElementById('panelRecv').classList.contains('hide')) loadSharedFiles(); }, 5000);
})();
</script>
</body>
</html>
        """.trimIndent()
    }
}
