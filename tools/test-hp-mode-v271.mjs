// Mode HP saja v2.7.1: tanpa TV/WS, cari Invidious langsung,
// Pilihan -> Putar di HP -> antrean lokal + player hpPlayer.
import fs from 'node:fs'; import vm from 'node:vm'; import path from 'node:path';
import { fileURLToPath } from 'node:url';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const code = fs.readFileSync(path.join(root,'web','app.js'),'utf8');
let pass=0,fail=0; const check=(n,c,x)=>{c?(pass++,console.log('  ok  '+n)):(fail++,console.log('  GAGAL '+n+' '+(x??'')))};
const sleep=ms=>new Promise(r=>setTimeout(r,ms));
function makeEl(id){const el={id,children:[],style:{},textContent:'',value:'',src:'',className:'',onclick:null,_l:{},_cls:new Set(['hidden']),
 classList:{add:c=>el._cls.add(c),remove:c=>el._cls.delete(c),toggle:(c,f)=>{if(f===undefined)f=!el._cls.has(c);f?el._cls.add(c):el._cls.delete(c)},contains:c=>el._cls.has(c)},
 setAttribute(){},addEventListener:(t,f)=>{(el._l[t]=el._l[t]||[]).push(f)},appendChild:c=>{el.children.push(c);return c},focus(){},remove(){}};
 let h='';Object.defineProperty(el,'innerHTML',{get:()=>h,set:v=>{h=String(v);el.children=[]}});return el}
const byId=new Map(), body=makeEl('body');
const doc={body,head:makeEl('head'),getElementById:id=>{if(!byId.has(id))byId.set(id,makeEl(id));return byId.get(id)},
 createElement:t=>makeEl(t),querySelectorAll:()=>[],querySelector:()=>null,addEventListener(){}};
const store=new Map(); const storage={getItem:k=>store.get(k)??null,setItem:(k,v)=>store.set(k,String(v)),removeItem:k=>store.delete(k)};
const RESULTS=['AAA','BBB','CCC'].map(id=>({type:'video',videoId:id,title:'Lagu '+id,author:'Ch',lengthSeconds:200,videoThumbnails:[{url:'http://t/x.jpg',width:320}]}));
let wsMade=0, playerTarget=null, loaded=[], playerOpts=null, playerInst=null;
class FakeWS{constructor(){wsMade++}}
const sandbox={console,JSON,Math,Date,setTimeout,clearTimeout,setInterval,clearInterval,URLSearchParams,AbortController,Promise,
 document:doc,Image:class{},location:{search:'?mode=hp',hostname:'localhost',port:'18080',origin:'http://localhost:18080'},localStorage:storage,WebSocket:FakeWS,navigator:{},
 fetch:async url=>{ if(String(url).includes('/api/v1/search')) return {ok:true,json:async()=>RESULTS};
   return {ok:false,status:404,json:async()=>({})}; }};
sandbox.window=sandbox; sandbox.window.matchMedia=()=>({matches:true,addEventListener(){}});
sandbox.YT={Player:class{constructor(target,opts){playerTarget=target;playerOpts=opts;playerInst=this;this.opts=opts;setTimeout(()=>opts.events.onReady({target:this}),0)}
 playVideo(){} pauseVideo(){} stopVideo(){} setVolume(){} setPlaybackQuality(){} getPlaybackQuality(){return 'hd1080'}
 getCurrentTime(){return 5} getDuration(){return 200} loadVideoById(v){loaded.push(typeof v==='string'?v:v.videoId)} destroy(){}},
 PlayerState:{ENDED:0,PLAYING:1,PAUSED:2,BUFFERING:3}};
vm.createContext(sandbox); vm.runInContext(code,sandbox,{filename:'app.js'});
const el=id=>doc.getElementById(id);
await sleep(30);
check('tanpa WebSocket/TV',wsMade===0,wsMade);
check('status Mode HP',/Mode HP/.test(el('connMsg').textContent),el('connMsg').textContent);
check('tombol Putar di HP',el('btnPlayPlaylist').textContent==='Putar di HP');
el('searchInput').value='lagu'; el('searchBtn').onclick(); await sleep(60);
check('cari Invidious langsung 3 hasil',el('results').children.length===3,el('results').children.length);
check('tanpa tombol unduh TV',!el('results').children[0].children.some(b=>b.className==='result-dl'));
el('results').children.forEach(r=>r.children.find(b=>b.className==='result-add').onclick({stopPropagation(){}}));
check('Pilihan 3 lagu',JSON.parse(store.get('karaokePlaylist.v1')).length===3);
el('singer').value='Galang'; el('btnPlayPlaylist').onclick(); await sleep(60);
check('player di hpPlayer',playerTarget==='hpPlayer',playerTarget);
check('video tampil di HP',!el('hpPlayerWrap').classList.contains('hidden'));
check('Pilihan kosong sesudah putar',JSON.parse(store.get('karaokePlaylist.v1')).length===0);
check('antrean HP 2 lagu',el('liveQueueList').children.length===2,el('liveQueueList').children.length);
check('judul antrean HP',el('liveQueueTitle').textContent==='Antrean HP');
el('btnNext').onclick(); await sleep(30);
check('Berikutnya memuat lagu antrean',loaded.includes('BBB'),loaded.join(','));
check('sesi tersimpan lokal',!!store.get('glng-hp-playback'));
check('origin player localhost (bukan file://)',playerOpts.playerVars.origin==='http://localhost:18080',playerOpts.playerVars.origin);
check('enablejsapi aktif',playerOpts.playerVars.enablejsapi===1);
playerOpts.events.onError({target:playerInst,data:153}); await sleep(10);
check('gagal tampil + kode error',!el('hpFailure').classList.contains('hidden')&&/kode 153/.test(el('hpFailureText').textContent),el('hpFailureText').textContent);
console.log(`\n${pass} lolos, ${fail} gagal`); process.exit(fail?1:0);
