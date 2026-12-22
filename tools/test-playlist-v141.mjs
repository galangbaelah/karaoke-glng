// Harness logika Pilihan/antrean karaoke v2.4.0 (tanpa Android, tanpa TV).
// Menjalankan web/app.js di VM Node dengan stub DOM/WebSocket/localStorage,
// lalu menguji skenario persis laporan user:
//  1. "+" menyimpan ke playlist (dedupe), tetap ada walau putus + reload.
//  2. Antrean TV yang menyusut saat lagu diputar TIDAK menimpa playlist.
//  3. "Putar playlist" = satu pesan berisi lagu pertama dan antrean,
//     tekan dua kali hasilnya sama (tidak menggandakan).
//  4. "+" tetap bisa saat putus (bangun playlist offline).
//  5. Tombol hapus untuk simpanan dan antrean TV terpisah.
// Jalankan: node tools/test-playlist-v141.mjs
import fs from 'node:fs';
import vm from 'node:vm';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const code = fs.readFileSync(path.join(root, 'web', 'app.js'), 'utf8');

let pass = 0, fail = 0;
function check(name, cond, extra) {
  if (cond) { pass++; console.log('  ok  ' + name); }
  else { fail++; console.log('  GAGAL  ' + name + (extra !== undefined ? ' — ' + JSON.stringify(extra) : '')); }
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function makeStorage() {
  const m = new Map();
  return {
    getItem: (k) => (m.has(k) ? m.get(k) : null),
    setItem: (k, v) => { m.set(k, String(v)); },
    removeItem: (k) => { m.delete(k); },
    _dump: () => Object.fromEntries(m),
  };
}

function makeEl(id) {
  const el = {
    id, children: [], style: {}, textContent: '', value: '',
    src: '', alt: '', referrerPolicy: '', className: '',
    onclick: null, _listeners: {},
    _cls: new Set(),
    classList: {
      add: (c) => el._cls.add(c),
      remove: (c) => el._cls.delete(c),
      toggle: (c, f) => { if (f === undefined) f = !el._cls.has(c); f ? el._cls.add(c) : el._cls.delete(c); },
      contains: (c) => el._cls.has(c),
    },
    addEventListener: (t, fn) => { (el._listeners[t] = el._listeners[t] || []).push(fn); },
    appendChild: (c) => { el.children.push(c); return c; },
    focus: () => {},
  };
  let html = '';
  Object.defineProperty(el, 'innerHTML', {
    get: () => html,
    set: (v) => { html = String(v); el.children = []; },
  });
  return el;
}

function makeDocument() {
  const byId = new Map();
  const body = makeEl('body');
  return {
    body,
    getElementById: (id) => {
      if (!byId.has(id)) byId.set(id, makeEl(id));
      return byId.get(id);
    },
    createElement: (tag) => makeEl(tag),
    querySelectorAll: () => [],
    querySelector: () => null,
    addEventListener: () => {},
  };
}

const FAKE_RESULTS = [
  { type: 'video', videoId: 'AAA', title: 'Lagu A Karaoke', author: 'Ch A', lengthSeconds: 200, videoThumbnails: [{ url: 'http://t/a.jpg', width: 320 }] },
  { type: 'video', videoId: 'BBB', title: 'Lagu B Karaoke', author: 'Ch B', lengthSeconds: 210, videoThumbnails: [{ url: 'http://t/b.jpg', width: 320 }] },
  { type: 'video', videoId: 'CCC', title: 'Lagu C Karaoke', author: 'Ch C', lengthSeconds: 190, videoThumbnails: [{ url: 'http://t/c.jpg', width: 320 }] },
  { type: 'video', videoId: 'DDD', title: 'Lagu D Karaoke', author: 'Ch D', lengthSeconds: 220, videoThumbnails: [{ url: 'http://t/d.jpg', width: 320 }] },
];

// Satu "HP": jalankan app.js mode phone di sandbox baru.
// storage boleh dipakai ulang untuk simulasi reload halaman.
function bootPhone(storage, Android, port = '8080') {
  const doc = makeDocument();
  const wsInstances = [];
  class FakeWS {
    constructor(url) { this.url = url; this.sent = []; this.readyState = 1; wsInstances.push(this); }
    send(s) { this.sent.push(JSON.parse(s)); }
    close() { this.readyState = 3; if (this.onclose) this.onclose({}); }
  }
  const sandbox = {
    console, JSON, Math, Date,
    setTimeout, clearTimeout, setInterval, clearInterval,
    URLSearchParams, AbortController, Promise,
    document: doc,
    Android,
    location: { search: '?mode=phone&code=123456', hostname: '192.168.1.5', port },
    localStorage: storage,
    WebSocket: FakeWS,
    fetch: async (url) => {
      if (String(url).startsWith('/api/search')) {
        return { ok: true, json: async () => FAKE_RESULTS };
      }
      // v1.4.2: halaman HP tanya /api/info dulu sebelum connect.
      if (String(url).startsWith('/api/info')) {
        return { ok: true, json: async () => ({ wsPort: Number(port) + 1, phoneConnected: false, codeExpiresIn: 25 }) };
      }
      return { ok: false, status: 404, json: async () => ({}) };
    },
    navigator: {},
  };
  sandbox.window = sandbox;
  sandbox.window.matchMedia = () => ({ matches: false, addEventListener() {}, removeEventListener() {} });
  vm.createContext(sandbox);
  vm.runInContext(code, sandbox, { filename: 'app.js' });
  const el = (id) => doc.getElementById(id);
  const saved = () => {
    try { return JSON.parse(storage.getItem('karaokePlaylist.v1') || '[]'); } catch { return null; }
  };
  const rows = () => el('queueList').children.filter((c) => c.className === 'queue-item');
  const ws = () => wsInstances[wsInstances.length - 1];
  const state = (queue, current) => {
    ws().onmessage({ data: JSON.stringify({ type: 'state', current: current || null, queue, playing: !!current, position: 0, duration: 0, volume: 80 }) });
  };
  function ready() {
    ws().onopen();
    ws().onmessage({data: JSON.stringify({type:'hello',ok:true})});
    state([], null);
  }
  const nativeEvent = msg => sandbox.__nativeWsEvent(JSON.stringify(msg));
  return { nativeEvent, doc, el, ws, wsInstances, saved, rows, state, storage, ready };
}

const S = (q) => q.map((id) => ({ videoId: id, title: 'Lagu ' + id, thumb: '' }));

async function main() {
  // v2.4.1: + selalu masuk Pilihan dulu; Kirim & Putar baru
  // memindahkannya ke Antrean TV lalu Pilihan kosong.
  console.log('== skenario 1: + saat terhubung masuk Pilihan dulu ==');
  const storage = makeStorage();
  const p = bootPhone(storage);
  await sleep(50);
  p.ready();
  p.el('searchInput').value = 'lagu';
  p.el('searchBtn').onclick();
  await sleep(80);
  const addBtns = p.el('results').children.map(row => row.children.find(b => b.className === 'result-add'));
  check('hasil cari tampil 4 baris', p.el('results').children.length === 4, p.el('results').children.length);
  for (let i = 0; i < 3; i++) addBtns[i].onclick({ stopPropagation() {} });
  addBtns[0].onclick({ stopPropagation() {} });
  check('Pilihan 3 lagu dedupe', JSON.stringify(p.saved().map(x=>x.videoId)) === '["AAA","BBB","CCC"]', p.saved());
  check('tab Pilihan tampil 3 baris', p.rows().length === 3, p.rows().length);
  check('counter Pilihan = 3', String(p.el('queueCount').textContent) === '3', p.el('queueCount').textContent);
  check('angka tab Antrean = 3', String(p.el('tabPlaylistCount').textContent) === '3', p.el('tabPlaylistCount').textContent);
  check('queue_add tidak terkirim', p.ws().sent.filter((m) => m.type === 'queue_add').length === 0, p.ws().sent.map((m) => m.type));

  console.log('== skenario 2: antrean TV tampil, angka tab sesuai isi ==');
  p.state(S(['AAA', 'BBB', 'CCC']), null);
  check('antrean tampil 3 di TV', p.el('liveQueueList').children.length === 3, p.el('liveQueueList').children.length);
  check('angka tab dedupe Antrean+Pilihan = 3', String(p.el('tabPlaylistCount').textContent) === '3', p.el('tabPlaylistCount').textContent);
  p.state(S(['BBB', 'CCC']), { videoId: 'AAA', title: 'Lagu AAA' });
  check('A diputar: Pilihan tetap 3 belum dikirim', p.saved().length === 3, p.saved());
  p.state(S(['DDD','EEE','FFF','GGG','HHH','III','JJJ','KKK','LLL','MMM','NNN']), { videoId: 'AAA', title: 'Lagu AAA' });
  check('angka tab = 11 antrean + 3 pilihan', String(p.el('tabPlaylistCount').textContent) === '14', p.el('tabPlaylistCount').textContent);
  p.state([], null);

  console.log('== skenario 3: Pilihan tahan putus + reload ==');
  p.ws().close();
  addBtns[0].onclick({ stopPropagation() {} });
  addBtns[1].onclick({ stopPropagation() {} });
  addBtns[2].onclick({ stopPropagation() {} });
  addBtns[0].onclick({ stopPropagation() {} }); // dedupe
  check('offline +: Pilihan 3 lagu dedupe', JSON.stringify(p.saved().map(x=>x.videoId)) === '["AAA","BBB","CCC"]', p.saved());
  check('offline +: tab tampil 3 baris', p.rows().length === 3, p.rows().length);
  const p2 = bootPhone(storage);
  await sleep(50);
  check('setelah reload: Pilihan tetap 3', p2.rows().length === 3, p2.rows().length);

  console.log('== skenario 4: Kirim & Putar memindahkan lalu mengosongkan Pilihan ==');
  p2.ready();
  const sent0 = p2.ws().sent.length;
  p2.el('btnPlayPlaylist').onclick();
  await sleep(70);
  const batch = p2.ws().sent.slice(sent0);
  check('satu playlist_play utuh AAA,BBB,CCC', batch.length === 1 &&
    batch[0].type === 'playlist_play' && batch[0].items.map(it => it.videoId).join(',') === 'AAA,BBB,CCC', batch);
  check('Pilihan bertahan sebelum TV mengonfirmasi', p2.saved().length === 3);
  p2.el('btnPlayPlaylist').onclick();
  check('ketukan ganda sebelum konfirmasi diabaikan', p2.ws().sent.length === sent0 + 1);
  p2.state(S(['BBB', 'CCC']), {videoId:'AAA',title:'Lagu A'});
  check('Pilihan kosong sesudah terkirim', p2.saved().length === 0 && p2.rows().length === 0, p2.saved());
  p2.el('btnPlayPlaylist').onclick();
  check('tekan lagi saat kosong: tidak kirim apa-apa', p2.ws().sent.length === sent0 + 1, p2.ws().sent.length);
  p2.state(S(['BBB', 'CCC']), {videoId:'AAA',title:'Lagu A'});
  p2.el('btnClearQueue').onclick();
  p2.el('btnConfirm').onclick();
  check('kosongkan antrean TV terkirim', p2.ws().sent.at(-1).type === 'queue_clear');
  p2.state([], null); // TV mengonfirmasi antrean kosong

  console.log('== skenario 5: hapus Pilihan via ✕ dan antrean TV per ID ==');
  p2.ws().close();
  p2.el('searchInput').value = 'lagu';
  p2.el('searchBtn').onclick();
  await sleep(80);
  const addBtns2 = p2.el('results').children.map(row => row.children.find(b => b.className === 'result-add'));
  addBtns2[3].onclick({ stopPropagation() {} }); // DDD offline
  addBtns2[0].onclick({ stopPropagation() {} }); // AAA offline
  check('offline: Pilihan DDD,AAA', JSON.stringify(p2.saved().map(x=>x.videoId)) === '["DDD","AAA"]', p2.saved());
  p2.rows()[0].children.find(b => b.className === 'queue-remove').onclick({ stopPropagation() {} });
  check('✕ DDD: Pilihan jadi AAA', JSON.stringify(p2.saved().map(x=>x.videoId)) === '["AAA"]', p2.saved());
  p2.el('btnReconnect').onclick();
  await sleep(50);
  p2.ready();
  p2.state(S(['BBB', 'CCC']), { videoId: 'AAA', title: 'Lagu AAA' });
  p2.el('liveQueueList').children[0].children.find(b => b.textContent === 'Keluarkan').onclick();
  const rm = p2.ws().sent.at(-1);
  check('hapus dari TV berdasarkan ID', rm.type === 'queue_remove' && rm.videoId === 'BBB', rm);

  console.log('== skenario 6: bridge koleksi Android lintas port ==');
  const prefs = makeStorage();
  const bridge = { readCollection: prefs.getItem, saveCollection: prefs.setItem };
  const initial = bootPhone(storage, bridge);
  check('impor Pilihan lama dari alamat pertama', initial.rows().length === 1 &&
    prefs.getItem('karaokePlaylist.v1') === storage.getItem('karaokePlaylist.v1'));
  const moved = bootPhone(makeStorage(), bridge, '8082');
  check('Pilihan terbaca pada port baru', moved.rows().length === 1);
  moved.rows()[0].children.find(b => b.className === 'queue-remove').onclick({ stopPropagation() {} });
  check('salinan lama tidak menggantikan perubahan baru', bootPhone(storage, bridge).rows().length === 0);

  console.log('== skenario 7: putus sebelum konfirmasi dan kapasitas TV ==');
  const offline = makeStorage();
  offline.setItem('karaokePlaylist.v1', JSON.stringify(S(['AAA', 'BBB'])));
  const pending = bootPhone(offline);
  await sleep(55);
  pending.ready();
  pending.el('singer').value = 'Nara';
  pending.el('btnPlayPlaylist').onclick();
  const request = pending.ws().sent.at(-1);
  check('penyanyi ikut setiap lagu', request.items.every(it => it.singer === 'Nara'));
  pending.ws().close();
  check('putus selama kirim tidak menghapus pilihan', pending.saved().length === 2);
  pending.el('btnReconnect').onclick();
  await sleep(55);
  pending.ready();
  pending.state(request.items, null);
  check('state setelah reconnect mengonfirmasi kiriman', pending.saved().length === 0);
  offline.setItem('karaokePlaylist.v1', JSON.stringify(S(['CCC', 'DDD'])));
  const partial = bootPhone(offline);
  await sleep(55);
  partial.ready();
  partial.el('btnPlayPlaylist').onclick();
  const items = partial.ws().sent.at(-1);
  partial.ws().onmessage({data:JSON.stringify({type:'state',batchId:items.batchId,
    current:items.items[0], queue:[], playing:true})});
  check('lagu yang tidak diterima tetap di HP', partial.saved().map(it => it.videoId).join() === 'DDD');

  console.log('== skenario 8: koneksi pulih dengan isi antrean identik ==');
  const keep = makeStorage();
  keep.setItem('karaokePlaylist.v1', JSON.stringify(S(['DDD'])));
  const remote = bootPhone(keep, {nativeSend: () => true, nativeReconnect() {}});
  const snapshot = {type:'state',current:S(['AAA'])[0],queue:S(['BBB','CCC']),playing:false};
  remote.nativeEvent(snapshot);
  remote.nativeEvent({type:'_closed',code:1006});
  check('kirim dan kosongkan terkunci saat putus',
    remote.el('btnPlayPlaylist').disabled && remote.el('btnClearQueue').disabled);
  remote.nativeEvent({type:'hello',ok:true});
  remote.nativeEvent(snapshot);
  check('status offline hilang saat antrean sama', remote.el('playlistStatus').textContent === '');
  check('tombol aktif setelah tersambung lagi',
    !remote.el('btnPlayPlaylist').disabled && !remote.el('btnClearQueue').disabled);
  check('pilihan lokal tetap ada setelah pulih', remote.saved()[0].videoId === 'DDD');

  console.log('\n' + pass + ' lolos, ' + fail + ' gagal');
  process.exit(fail ? 1 : 0);
}

main().catch((e) => { console.error(e); process.exit(2); });
