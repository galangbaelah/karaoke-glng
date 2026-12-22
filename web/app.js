/* Karaoke for TV + Remote, satu file JS untuk dua mode.
   mode=tv    : jalan di WebView TV, pegang antrean + player YouTube.
   mode=phone : jalan di WebView HP, kirim perintah + cari lagu.
   mode=hp    : karaoke HP saja, video + antrean jalan di HP ini. */
(function () {
  'use strict';

  var params = new URLSearchParams(location.search);
  var MODE = params.get('mode') === 'phone' ? 'phone' : params.get('mode') === 'hp' ? 'hp' : 'tv';
  var CODE = params.get('code') || '';
  var WS_PORT = 8081;
  /* Versi aplikasi — UBAH BARENG android:versionName di kedua
     AndroidManifest.xml (tv + remote) tiap kali rilis baru. */
  var APP_VERSION = '2.7.1';
  document.body.classList.add(MODE === 'tv' ? 'mode-tv' : 'mode-phone');
  if (MODE === 'hp') document.body.classList.add('mode-hp');

  function $(id) { return document.getElementById(id); }
  function fmt(sec) {
    sec = Math.max(0, Math.floor(sec || 0));
    var m = Math.floor(sec / 60), s = sec % 60;
    return m + ':' + (s < 10 ? '0' : '') + s;
  }
  /* Ukuran file buat tab Download + progres unduhan. */
  function fmtSize(bytes) {
    bytes = parseInt(bytes, 10);
    if (isNaN(bytes) || bytes < 0) bytes = 0;
    if (bytes < 1024) return bytes + ' B';
    if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(0) + ' KB';
    return (bytes / 1048576).toFixed(1) + ' MB';
  }

  /* ---------- Tema tampilan Remote (v1.3.8, mode HP saja) ----------
     Pilihan: system (ikut HP) / dark / light. Disimpan di aplikasi
     native lewat bridge Android (SharedPreferences) supaya layar
     pilihan native ikut ganti; kalau bridge tidak ada (dibuka di
     browser biasa), pakai localStorage. */
  var THEME_KEY = 'karaoke-theme';
  var themeMode = 'system'; // pilihan user: system | dark | light
  var themeMedia = null;    // matchMedia gelap/terang sistem

  function themeBridgeGet() {
    try {
      if (window.Android && window.Android.getTheme) {
        var t = window.Android.getTheme();
        if (t === 'dark' || t === 'light' || t === 'system' || t === 'amoled' || t === 'contrast') return t;
      }
    } catch (e) {}
    return null;
  }
  function themeBridgeSet(mode) {
    try {
      if (window.Android && window.Android.setTheme) window.Android.setTheme(mode);
    } catch (e) {}
  }
  function themeStoredGet() {
    var b = themeBridgeGet();
    if (b) return b;
    try {
      var s = localStorage.getItem(THEME_KEY);
      if (s === 'dark' || s === 'light' || s === 'system' || s === 'amoled' || s === 'contrast') return s;
    } catch (e) {}
    return 'system';
  }
  function themeStoredSet(mode) {
    themeBridgeSet(mode);
    try { localStorage.setItem(THEME_KEY, mode); } catch (e) {}
  }
  function themeIsDark() {
    if (themeMode === 'dark' || themeMode === 'amoled' || themeMode === 'contrast') return true;
    if (themeMode === 'light') return false;
    try {
      if (window.Android && window.Android.isDarkTheme) return window.Android.isDarkTheme();
      return window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches;
    } catch (e) { return true; }
  }
  function applyTheme() {
    if (MODE !== 'phone' && MODE !== 'hp') return;
    document.body.classList.toggle('theme-light', !themeIsDark());
    document.body.classList.toggle('theme-amoled', themeMode === 'amoled');
    document.body.classList.toggle('theme-contrast', themeMode === 'contrast');
    var label = themeMode === 'system' ? 'Sistem' : themeMode === 'dark' ? 'Navy' : themeMode === 'amoled' ? 'AMOLED' : themeMode === 'contrast' ? 'Kontras' : 'Terang';
    var b = $('btnTheme');
    if (b) b.textContent = 'Tema · ' + label;
    var opts = document.querySelectorAll('.theme-opt');
    for (var i = 0; i < opts.length; i++) {
      var o = opts[i];
      var on = o.getAttribute('data-theme-opt') === themeMode;
      o.classList.toggle('active', on);
      var c = o.querySelector('.theme-check');
      if (c) c.textContent = on ? ' ✓' : '';
    }
  }
  function setTheme(mode) {
    if (['dark','light','system','amoled','contrast'].indexOf(mode) < 0) return;
    themeMode = mode;
    themeStoredSet(mode);
    applyTheme();
  }
  function initTheme() {
    if (MODE !== 'phone' && MODE !== 'hp') return;
    themeMode = themeStoredGet();
    applyTheme();
    try {
      if (window.matchMedia) {
        themeMedia = window.matchMedia('(prefers-color-scheme: dark)');
        var onChange = function () { if (themeMode === 'system') applyTheme(); };
        if (themeMedia.addEventListener) themeMedia.addEventListener('change', onChange);
        else if (themeMedia.addListener) themeMedia.addListener(onChange);
      }
    } catch (e) {}
    var tb = $('btnTheme');
    if (tb) tb.onclick = function () {
      $('themeModal').classList.remove('hidden');
      if ($('btnThemeClose').focus) $('btnThemeClose').focus();
    };
    var tc = $('btnThemeClose');
    if (tc) tc.onclick = function () { $('themeModal').classList.add('hidden'); };
    var opts = document.querySelectorAll('.theme-opt');
    for (var i = 0; i < opts.length; i++) {
      (function (el) {
        el.onclick = function () {
          setTheme(el.getAttribute('data-theme-opt'));
          $('themeModal').classList.add('hidden');
        };
      })(opts[i]);
    }
    var tm = $('themeModal');
    if (tm) tm.addEventListener('click', function (e) { if (e.target === tm) tm.classList.add('hidden'); });
  }

  /* ---------- WebSocket ---------- */
  var ws = null, wsOk = false, authFailed = false, manualDisconnect = false, authTimer = null;
  /* v2.0.8 sesi pairing + heartbeat + reconnect backoff.
     Token sesi dari server disimpan per host TV; reconnect sesudah
     kode QR berotasi tetap diterima tanpa scan ulang. */
  var reconnectDelay = 1000, heartbeatTimer = null, lastPongAt = 0, reconnectTimer = null;
  var authFailCount = 0; // v2.2.1: 4001 dicoba ulang terbatas, bukan kunci permanen
  function sessionGet() {
    try { return localStorage.getItem('glng-session-' + location.hostname) || ''; } catch (e) { return ''; }
  }
  function sessionSet(t) {
    try { if (t) localStorage.setItem('glng-session-' + location.hostname, t); } catch (e) {}
  }
  /* v2.3.0: jalur native (Remote Android). WebView ditidurkan
     saat layar mati, jadi koneksi dipegang KeepAliveService.
     Browser biasa tanpa bridge tetap jalur WebSocket web. */
  function nativeBridge() {
    if (MODE !== 'phone') return null;
    try {
      if (window.Android && window.Android.nativeSend) return window.Android;
    } catch (e) {}
    return null;
  }
  window.__nativeWsEvent = function (raw) {
    var msg;
    try { msg = JSON.parse(raw); } catch (e) { return; }
    if (!msg || !msg.type || manualDisconnect) return;
    if (msg.type === '_status') {
      /* v2.4.0: status aktual dari native. Hijau hanya kalau
         benar-benar accepted; kuning saat menghubungkan; merah
         hanya putus/auth gagal. Snapshot state ikut diterapkan. */
      if (msg.connected && msg.state) {
        wsOk = true;
        $('btnDisconnect').classList.remove('hidden');
        $('btnRescan').classList.add('hidden');
        setConn('on', 'Terhubung ke TV');
      } else if (msg.authFailed) {
        wsOk = false;
        $('btnRescan').classList.remove('hidden');
        $('btnDisconnect').classList.add('hidden');
        setConn('off', 'Kode tidak cocok atau kedaluwarsa. Scan QR / masukkan kode baru dari TV.');
      } else if (msg.connecting) {
        wsOk = false;
        setConn('wait', 'Menghubungkan ke TV…');
      }
      if (msg.connected && msg.state && msg.state.type === 'state') {
        lastStateAt = Date.now();
        onMsg(msg.state);
      }
      renderPlaylist();
      return;
    }
    if (msg.type === '_closed') {
      wsOk = false;
      $('btnRescan').classList.remove('hidden');
      $('btnDisconnect').classList.add('hidden');
      if (msg.code === 4001 && msg.reason !== 'too many attempts') {
        setConn('off', 'Kode tidak cocok atau kedaluwarsa. Scan QR / masukkan kode baru dari TV.');
      } else {
        setConn('wait', 'Koneksi putus. Menghubungkan ulang…');
      }
      renderPlaylist();
      return;
    }
    if (msg.type === 'hello' && msg.ok) {
      authFailCount = 0;
      /* v2.4.1: hello bisa datang sesudah _status connected.
         Jangan turunkan hijau jadi kuning; state berikutnya
         juga selalu mengembalikan hijau. */
      if (wsOk) setConn('on', 'Terhubung ke TV');
      else setConn('wait', 'Kode diterima. Menunggu pemutar TV…');
      send({ type: 'get_state' });
      return;
    }
    if (msg.type === 'state') {
      lastStateAt = Date.now();
      if (!wsOk) {
        wsOk = true;
        $('btnDisconnect').classList.remove('hidden');
        $('btnRescan').classList.add('hidden');
      }
      setConn(true, 'Terhubung ke TV');
    }
    onMsg(msg);
  };
  function startHeartbeat(lost) {
    stopHeartbeat();
    lastPongAt = Date.now();
    heartbeatTimer = setInterval(function () {
      if (!ws || ws.readyState !== 1) return;
      if (Date.now() - lastPongAt > 45000) {
        /* Soket setengah mati (WiFi putus diam-diam): tutup paksa,
           onclose yang menjadwalkan reconnect dengan backoff. */
        lost({});
        return;
      }
      send({ type: 'ping' });
    }, 20000);
  }
  function stopHeartbeat() {
    if (heartbeatTimer) { clearInterval(heartbeatTimer); heartbeatTimer = null; }
  }
  function scheduleReconnect() {
    if (reconnectTimer) return; // satu timer saja, cegah soket ganda
    var d = reconnectDelay;
    reconnectDelay = Math.min(30000, reconnectDelay * 2);
    setConn('wait', 'Koneksi putus. Menghubungkan ulang dalam ' + Math.round(d / 1000) + ' dtk…');
    reconnectTimer = setTimeout(function () {
      reconnectTimer = null;
      if (!manualDisconnect && !authFailed) connectWithWsPort();
    }, d);
  }

  function wsUrl() { return 'ws://' + location.hostname + ':' + WS_PORT; }

  var retryTimer = null, lastStateAt = 0, checkingPort = false;
  function retryConnection() {
    if (authFailed || manualDisconnect || retryTimer) return;
    retryTimer = setTimeout(function () {
      retryTimer = null;
      connectWithWsPort();
    }, 2000);
  }

  function connect() {
    if (authFailed || manualDisconnect || ws) return;
    var socket;
    try { socket = new WebSocket(wsUrl()); } catch (e) { retryConnection(); return; }
    ws = socket;
    var accepted = false;
    var timeout = setTimeout(function () { lost({}); }, 10000);
    var heartbeat = null;

    function lost(ev) {
      if (socket !== ws) return;
      ws = null;
      wsOk = false;
      stopHeartbeat();
      clearTimeout(timeout);
      clearInterval(heartbeat);
      try { socket.close(); } catch (e) {}
      if (MODE === 'phone') {
          $('btnRescan').classList.remove('hidden');
        $('btnDisconnect').classList.add('hidden');
        /* v2.2.1: putus sementara jangan mengosongkan tampilan
           antrean/lagu; hanya putus manual yang membersihkan. */
        if (manualDisconnect) {
          $('npCard').classList.add('hidden');
          lastState = null;
          liveQueue = [];
        }
        renderPlaylist();
        if (manualDisconnect) return;
        if (ev.code === 4001 && ev.reason === 'too many attempts') {
          setConn('wait', 'Terlalu banyak percobaan pairing. Tunggu 60 detik, mencoba lagi otomatis…');
          retryTimer = setTimeout(function () { retryTimer = null; connectWithWsPort(); }, 65000);
          return;
        }
        if (ev.code === 4001) {
          /* v2.2.1: TV baru restart / sesi basi bisa menolak sesaat.
             Coba ulang terbatas dulu; baru kunci + hapus token lokal
             kalau penolakan berulang. */
          authFailCount++;
          if (authFailCount <= 3) {
            setConn('wait', 'Sesi ditolak TV, mencoba lagi… (' + authFailCount + '/3)');
            retryTimer = setTimeout(function () { retryTimer = null; connectWithWsPort(); }, 5000);
            return;
          }
          try { localStorage.removeItem('glng-session-' + location.hostname); } catch (e) {}
          authFailed = true;
          setConn(false, 'Kode tidak cocok atau kedaluwarsa. Scan QR / masukkan kode baru dari TV.');
          return;
        }
        setConn('wait', 'Koneksi putus. Menghubungkan ulang…');
      }
      scheduleReconnect();
    }

    socket.onopen = function () {
      if (socket !== ws) return;
      send({ type: 'auth', role: MODE, code: CODE, session: MODE === 'phone' ? sessionGet() : '' });
    };
    socket.onmessage = function (ev) {
      if (socket !== ws) return;
      var msg;
      try { msg = JSON.parse(ev.data); } catch (e) { return; }
      if (!msg || !msg.type) return;
      if (msg.type === 'pong') { lastPongAt = Date.now(); return; }
      if (!accepted) {
        if (msg.type !== 'hello' || !msg.ok) return;
        accepted = true;
        authFailCount = 0;
        reconnectDelay = 1000;
        startHeartbeat(lost);
        if (msg.session) sessionSet(msg.session);
        if (MODE === 'tv') {
          clearTimeout(timeout);
          wsOk = true;
          observeSession(msg.epoch);
          broadcast();
        } else {
          if (wsOk) setConn('on', 'Terhubung ke TV');
          else setConn('wait', 'Kode diterima. Menunggu pemutar TV…');
          send({ type: 'get_state' });
          heartbeat = setInterval(function () {
            if (socket !== ws) return;
            var age = Date.now() - lastStateAt;
            if (wsOk && age >= 45000) lost({});
            else if (!wsOk || age >= 5000) send({ type: 'sync' });
          }, 5000);
        }
        return;
      }
      if (MODE === 'phone' && msg.type === 'state') {
        lastStateAt = Date.now();
        if (!wsOk) {
          clearTimeout(timeout);
          wsOk = true;
          $('btnDisconnect').classList.remove('hidden');
          $('btnRescan').classList.add('hidden');
          if (window.Android && window.Android.connectedPort) window.Android.connectedPort(WS_PORT);
        }
        setConn(true, 'Terhubung ke TV');
      }
      onMsg(msg);
    };
    socket.onclose = lost;
    socket.onerror = function () { /* onclose atau timeout menangani koneksi */ };
  }

  // Selalu baca port saat menyambung, juga saat WebView TV mulai atau retry.
  function connectWithWsPort() {
    var nb = nativeBridge();
    if (nb) {
      if (manualDisconnect) return;
      try { nb.nativeReconnect(); } catch (e) {}
      try {
        var snap = nb.nativeGetState && nb.nativeGetState();
        if (snap) window.__nativeWsEvent(snap);
      } catch (e) {}
      return;
    }
    if (authFailed || manualDisconnect || ws || checkingPort) return;
    clearTimeout(retryTimer);
    retryTimer = null;
    checkingPort = true;
    var fallback = (parseInt(location.port, 10) || 8080) + 1;
    fetchTimeout('/api/info?t=' + Date.now(), 3000).then(function (r) {
      return r.json();
    }).catch(function () { return null; }).then(function (info) {
      checkingPort = false;
      WS_PORT = info && typeof info.wsPort === 'number' && info.wsPort > 0 ? info.wsPort : fallback;
      connect();
    });
  }

  function disconnectTv() {
    if (MODE === 'hp') { rescanQr(); return; }
    manualDisconnect = true;
    clearTimeout(retryTimer);
    retryTimer = null;
    wsOk = false;
    var nb = nativeBridge();
    if (nb) { try { nb.nativeDisconnect(); } catch (e) {} }
    try { if (ws) ws.close(); } catch (e) {}
    setConn(false, 'Koneksi diputus.');
    $('btnDisconnect').classList.add('hidden');
    $('btnRescan').classList.remove('hidden');
    $('npCard').classList.add('hidden');
    renderPlaylist();
  }

  function send(obj) {
    if (MODE === 'hp') { tvCommand(obj); return true; }
    var nb = nativeBridge();
    if (nb) {
      if (!wsOk && obj.type !== 'auth' && obj.type !== 'get_state' && obj.type !== 'sync' && obj.type !== 'ping') return false;
      try { return !!nb.nativeSend(JSON.stringify(obj)); } catch (e) { return false; }
    }
    if (!ws || ws.readyState !== 1) return false;
    if (!wsOk && obj.type !== 'auth' && obj.type !== 'get_state' && obj.type !== 'sync') return false;
    try { ws.send(JSON.stringify(obj)); return true; } catch (e) { return false; }
  }

  /* ================= MODE TV ================= */
  var queue = [], current = null, history = [];
  var playing = false, position = 0, duration = 0, volume = 80;
  /* Anti-lag Karaoke GLNG: kualitas saran ke player YouTube.
     Mulai 1080p. YouTube menentukan kualitas hasil pemutaran. */
  var videoQuality = 'hd1080', qualityMode = 'adaptive', buffering = false, bufferTimer = null;
  var QUALITIES = ['adaptive','default','small','medium','large','hd720','hd1080'];
  var ADAPTIVE_LADDER = ['hd1080','hd720','large'];
  var player = null, playerReady = false, ytLoaded = false, pendingVideo = null;
  var sessionEpoch = null;
  var hadPhone = false;
  var lastCode = '';      // kode pairing terakhir yang ditampilkan di layar tunggu

  /* ---------- Transpose file lokal (bukan rilis) ----------
     Musik lokal diputar native (MediaPlayer + PlaybackParams pitch),
     BUKAN YouTube: lagu YouTube tidak bisa di-transpose (iframe
     cross-origin, API-nya tidak punya kontrol pitch). Tempo tetap,
     cuma nada yang berubah -6..+6 semitone. */
  var localSongs = [];        // [{id, title, source, isVideo}] dari Android.localList()
  var localPlaying = false;
  var localPaused = false;    // lagu lokal dijeda (pause), belum di-stop
  var localId = null, localTitle = '';
  var localSemi = 0;          // semitone saat ini (-6..+6)
  var LOCAL_MIN = -6, LOCAL_MAX = 6;
  var localIsVideo = false;   // yang sedang diputar itu video atau audio
  var localFolderName = '';   // nama folder pilihan user ('' = folder bawaan)
  var localSongsRev = 0;      // naik tiap daftar lagu di-scan ulang
  var localSongsSentRev = -1; // revisi daftar yang terakhir dikirim ke HP

  function localBridge() {
    try {
      if (window.Android && window.Android.localPlay) return window.Android;
    } catch (e) {}
    return null;
  }
  function fmtSemi(n) { return (n > 0 ? '+' : '') + n; }
  function clampSemi(n) {
    n = parseInt(n, 10);
    if (isNaN(n)) return 0;
    return Math.max(LOCAL_MIN, Math.min(LOCAL_MAX, n));
  }
  function refreshLocalList(force) {
    var b = localBridge();
    if (!b) return;
    try {
      var raw = (force && b.localRefreshList) ? b.localRefreshList() : b.localList();
      var arr = JSON.parse(raw || '[]');
      /* v1.4.7: penjelajah folder ditutup — daftar lagu modal TV
         cuma dari folder unduhan, tanpa pilih folder. */
      if (Array.isArray(arr)) {
        localSongs = arr.filter(function (it) { return it.source === 'download'; });
        localSongsRev++;
      }
    } catch (e) {}
    var sel = $('localSongSel');
    if (!sel) return;
    sel.innerHTML = '';
    localSongs.forEach(function (it) {
      var o = document.createElement('option');
      o.value = it.id;
      o.textContent = it.title + (it.isVideo ? ' (video)' : '');
      sel.appendChild(o);
    });
    if (!localSongs.length) {
      var o2 = document.createElement('option');
      o2.value = '';
      o2.textContent = '(tidak ada lagu lokal)';
      sel.appendChild(o2);
    }
    refreshLocalFolderInfo();
  }
  /* Nama folder buat broadcast ke HP. v1.4.7: folder pilihan sudah
     tidak ada lagi (daftar lagu cuma dari folder unduhan), jadi
     namanya hampir selalu kosong. */
  function refreshLocalFolderInfo() {
    var b = localBridge();
    if (!b || !b.localFolderInfo) return;
    try {
      var info = JSON.parse(b.localFolderInfo() || '{}');
      localFolderName = info.folder || info.mediaFolder || '';
    } catch (e) {}
  }
  function updateLocalUi() {
    var v = $('localSemiVal'); if (v) v.textContent = fmtSemi(localSemi);
    var vp = $('localSemiValP'); if (vp) vp.textContent = fmtSemi(localSemi);
    var st = $('localStatus');
    if (st) st.textContent = localPlaying
      ? 'Memutar: ' + localTitle + ' · nada ' + fmtSemi(localSemi) + ' · loop'
      : 'Berhenti · nada ' + fmtSemi(localSemi);
    var stp = $('localStatusP');
    if (stp) stp.textContent = localPlaying
      ? 'Memutar di TV: ' + localTitle + ' · nada ' + fmtSemi(localSemi)
      : 'Belum memutar · nada ' + fmtSemi(localSemi);
    /* Tombol "Tampilkan video" cuma muncul saat video lokal diputar
       dan layarnya sedang disembunyikan (diketuk). */
    var sv = $('btnLocalShowVideo');
    if (sv) sv.classList.toggle('hidden', !(localPlaying && localIsVideo));
  }
  function localSetSemi(n) {
    n = clampSemi(n);
    localSemi = n;
    var b = localBridge();
    if (b) { try { localSemi = b.localTranspose(n) | 0; } catch (e) {} }
    updateLocalUi();
    broadcast();
  }
  function stopLocal() {
    var b = localBridge();
    if (b) { try { b.localStop(); } catch (e) {} }
    localPlaying = false; localPaused = false; localId = null; localTitle = ''; localIsVideo = false;
    updateLocalUi();
    /* v2.4.0: lagu lokal berhenti tapi HP masih terhubung ->
       tetap layar karaoke, jangan balik QR. playNow() memanggil
       showTv('player') sesudah ini, resetSession() showTv('wait')
       sendiri saat sesi benar-benar selesai. */
    if (hadPhone || peerLeftTimer || queue.length) showTvIdle(); else showTv('wait');
  }

  /* ---------- Kontrol lagu lokal dari Remote HP ----------
     Tombol play/pause/next/prev/replay + bilah progres di Remote
     sekarang berlaku juga buat lagu download, mirip kontrol stream:
     dijeda (posisi dipertahankan), dilanjutkan, pindah lagu, loncat.
     Volume sudah berlaku buat keduanya dari dulu. */
  function pauseLocal() {
    var b = localBridge();
    if (b) { try { b.localPause(); } catch (e) {} }
    localPaused = true;
    broadcast();
  }
  function resumeLocal() {
    var b = localBridge();
    if (b) { try { b.localResume(); } catch (e) {} }
    localPaused = false;
    broadcast();
  }
  function localIndex() {
    for (var k = 0; k < localSongs.length; k++) {
      if (localSongs[k].id === localId) return k;
    }
    return -1;
  }
  function localPosition() {
    var b = localBridge();
    if (b && b.localState) {
      try {
        var st = JSON.parse(b.localState() || '{}');
        if (typeof st.position === 'number') return st.position;
      } catch (e) {}
    }
    return 0;
  }
  function localNext() {
    if (!localSongs.length) refreshLocalList(true);
    var i = localIndex();
    if (i < 0 || !localSongs.length) return;
    var n = localSongs[(i + 1) % localSongs.length];
    if (n) playLocal(n.id);
  }
  function localPrev() {
    if (!localSongs.length) refreshLocalList(true);
    var i = localIndex();
    if (i < 0 || !localSongs.length) return;
    if (localPosition() > 5) { localReplay(); return; }
    var p = localSongs[(i - 1 + localSongs.length) % localSongs.length];
    if (p) playLocal(p.id);
  }
  function localReplay() {
    var b = localBridge();
    if (b) { try { b.localSeekTo(0); b.localResume(); } catch (e) {} }
    localPaused = false;
    broadcast();
  }
  function localSeekTo(sec) {
    var b = localBridge();
    if (b) { try { b.localSeekTo(Math.max(0, sec | 0)); } catch (e) {} }
    broadcast();
  }
  /* Hapus file unduhan yang dipilih di modal TV. Dua ketuk: ketuk
     pertama bersiap (tombol berubah), ketuk kedua dalam 5 detik
     benar-benar menghapus file di TV. Cuma file unduhan yang bisa
     dihapus. */
  var localDelArmed = false, localDelTimer = null;
  function deleteSelectedLocal() {
    var sel = $('localSongSel');
    var btn = $('btnLocalDelete');
    if (!sel || !sel.value) return;
    var id = sel.value;
    var it = null;
    for (var i = 0; i < localSongs.length; i++) {
      if (localSongs[i].id === id) it = localSongs[i];
    }
    if (!it || it.source !== 'download') {
      var st = $('localStatus');
      if (st) st.textContent = 'Hanya file unduhan yang bisa dihapus.';
      return;
    }
    if (!localDelArmed) {
      localDelArmed = true;
      if (btn) btn.textContent = 'Yakin hapus?';
      if (localDelTimer) clearTimeout(localDelTimer);
      localDelTimer = setTimeout(function () {
        localDelArmed = false;
        if (btn) btn.textContent = 'Hapus';
      }, 5000);
      return;
    }
    if (localDelTimer) { clearTimeout(localDelTimer); localDelTimer = null; }
    localDelArmed = false;
    if (btn) btn.textContent = 'Hapus';
    if (localPlaying && localId === id) stopLocal();
    var b = localBridge();
    var ok = false;
    if (b && b.localDeleteDownload) {
      try { ok = !!JSON.parse(b.localDeleteDownload(id) || '{}').ok; } catch (e) {}
    }
    var st2 = $('localStatus');
    if (st2) st2.textContent = ok ? 'File dihapus: ' + it.title : 'File gagal dihapus.';
    refreshLocalList();
    updateLocalUi();
    broadcast();
  }
  function playLocal(id) {
    var b = localBridge();
    if (!b) return;
    /* lagu lokal = mode terpisah: matikan dulu player YouTube, dan
       batalkan pemuatan stream yang tertunda supaya tidak mulai
       sendiri sesudahnya. */
    pendingVideo = null;
    if (player && playerReady) { try { player.stopVideo(); } catch (e) {} }
    playing = false;
    var ok = false;
    try { ok = !!b.localPlay(id); } catch (e) {}
    if (!ok) {
      var st = $('localStatus');
      if (st) st.textContent = 'Gagal memutar file lokal.';
      return;
    }
    /* v1.4.10: lagu stream yang sedang jalan diganti lagu lokal.
       Simpan ke history seperti playNow, lalu kosongkan current
       supaya status tayang dan now bar tidak ketimpa judul stream. */
    if (current) history.push(current);
    current = null;
    localPlaying = true; localPaused = false; localId = id;
    localTitle = '';
    localIsVideo = false;
    for (var i = 0; i < localSongs.length; i++) {
      if (localSongs[i].id === id) {
        localTitle = localSongs[i].title;
        localIsVideo = !!localSongs[i].isVideo;
      }
    }
    try { b.localTranspose(localSemi); } catch (e) {}
    updateLocalUi();
    /* v1.4.10: selama lagu lokal diputar, layar TV menampilkan layar
       player (judul lagu lokal di now bar), bukan halaman QR. Jadi
       kalau lapisan video sempat tersembunyi, yang terlihat adalah
       info lagu, bukan QR pairing. */
    var ns = $('nowSinger'); if (ns) ns.textContent = 'File lokal';
    var nt = $('nowTitle'); if (nt) nt.textContent = localTitle;
    var nx = $('nextTitle'); if (nx) nx.textContent = 'File lokal · nada ' + fmtSemi(localSemi);
    showTv('player');
    clearVideoFailure();
    pokeOverlay();
    broadcast();
  }
  function openLocalModal() {
    refreshLocalList();
    updateLocalUi();
    pollDownloadState();
    if (localDlPoll) clearInterval(localDlPoll);
    localDlPoll = setInterval(pollDownloadState, 1000);
    var m = $('localModal'); if (!m) return;
    m.classList.remove('hidden');
    var c = $('btnLocalClose'); if (c) c.focus();
  }
  function closeLocalModal() {
    var m = $('localModal'); if (m) m.classList.add('hidden');
    if (localDlPoll) { clearInterval(localDlPoll); localDlPoll = null; }
  }

  /* ---------- Unduh video ke TV (MP4) ----------
     HP cuma memerintah (perintah 'download' lewat WebSocket); resolve
     stream + unduh dikerjakan TV sendiri di thread background
     (VideoDownloader). Progres datang dari native lewat
     __downloadProgress (live, bukan cuma status akhir), diteruskan
     ke HP lewat broadcast state. Daftar unduhan = file di folder
     download TV, jadi tidak hilang walau HP sempat putus. */
  var lastDownload = { state: 'idle' };
  var dlLastBcAt = 0, dlLastBcPct = -1;
  var localDlPoll = null; // polling state saat modal File Lokal dibuka
  function dlProgressText(d) {
    if (!d || d.state !== 'downloading') return '';
    var pct = (d.total > 0) ? Math.floor(d.downloaded * 100 / d.total) : 0;
    var mb = fmtSize(d.downloaded) + (d.total > 0 ? ' / ' + fmtSize(d.total) : '');
    return (d.total > 0 ? pct + '% · ' : '') + mb;
  }
  /* Bukti isi file saat selesai: ukuran potongan video + audio yang
     digabung TV. Kalau Video 0 MB, file-nya memang cuma suara. */
  function dlDoneSizes(d) {
    if (!d || !d.videoBytes) return '';
    var s = ' · Video ' + fmtSize(d.videoBytes);
    if (d.audioBytes > 0) s += ' + Audio ' + fmtSize(d.audioBytes);
    return s;
  }
  /* Bar + teks progres di modal File Lokal TV. */
  function updateDownloadUi() {
    var d = lastDownload;
    var wrap = $('localDownloadProgress');
    var bar = $('localDownloadProgressBar');
    var txt = $('localDownloadProgressText');
    var st = $('localDownloadStatus');
    if (d.state === 'downloading') {
      if (wrap) wrap.classList.remove('hidden');
      var pct = (d.total > 0) ? Math.floor(d.downloaded * 100 / d.total) : 0;
      if (bar) bar.style.width = (d.total > 0 ? pct : 0) + '%';
      if (txt) txt.textContent = dlProgressText(d);
      if (st) st.textContent = 'Mengunduh ke TV: ' + (d.title || '') + ' · ' + dlProgressText(d);
    } else {
      if (wrap) wrap.classList.add('hidden');
      if (bar) bar.style.width = '0%';
      if (txt) txt.textContent = '';
      if (st) {
        if (d.state === 'done') st.textContent = 'Selesai diunduh: ' + (d.title || d.file || '') + dlDoneSizes(d) + ', sudah ada di daftar.';
        else if (d.state === 'failed') st.textContent = 'Unduhan gagal: ' + (d.message || d.error || '') + ' Ketuk ↓ lagi buat mengulang.';
        else st.textContent = '';
      }
    }
  }
  /* Satu pintu masuk semua kabar progres (push native + polling
     modal): update UI, kirim ke HP (throttle supaya WS tidak
     dibanjiri tiap potongan kecil), daftar di-scan ulang kalau
     unduhan selesai. */
  function applyDownloadProgress(d) {
    if (!d || typeof d !== 'object') return;
    var prevState = lastDownload.state;
    lastDownload = d;
    updateDownloadUi();
    if (d.state === 'done') {
      refreshLocalList();
      broadcast();
      return;
    }
    if (d.state === 'failed') { broadcast(); return; }
    if (d.state === 'downloading') {
      var pct = (d.total > 0) ? Math.floor(d.downloaded * 100 / d.total) : -1;
      var now = Date.now();
      if (prevState !== 'downloading' || pct !== dlLastBcPct || now - dlLastBcAt >= 1500) {
        dlLastBcAt = now; dlLastBcPct = pct;
        broadcast();
      }
    }
  }
  /* Dipanggil native (MainActivity) tiap progres berubah + saat
     selesai/gagal. */
  window.__downloadProgress = function (d) { applyDownloadProgress(d); };
  /* Baca state unduhan langsung dari native (dipakai polling modal
     + sinkronisasi ulang saat Remote sambung lagi). */
  function pollDownloadState() {
    var b = localBridge();
    if (!b || !b.localDownloadState) return;
    try {
      var d = JSON.parse(b.localDownloadState() || '{}');
      if (d && d.state) applyDownloadProgress(d);
    } catch (e) {}
  }
  /* Perintah unduh dari HP sampai ke halaman TV: teruskan ke native. */
  function startLocalDownload(videoId, title) {
    var b = localBridge();
    if (!b || !b.localDownload) {
      /* TV belum siap (atau versi TV lama tanpa bridge unduh):
         jangan diam — laporkan gagal supaya HP tidak menggantung. */
      lastDownload = { state: 'failed', videoId: videoId, title: title || '',
        error: 'error', message: 'TV belum siap, coba lagi sebentar lagi.' };
      updateDownloadUi();
      broadcast();
      return;
    }
    try {
      var r = JSON.parse(b.localDownload(videoId, title || '') || '{}');
      if (!r.ok) {
        lastDownload = { state: 'failed', videoId: videoId, title: title || '',
          error: r.reason || 'error',
          message: r.reason === 'busy' ? 'TV sedang mengunduh lagu lain, tunggu selesai dulu.'
            : 'Unduhan tidak bisa dimulai.' };
        updateDownloadUi();
        broadcast();
        return;
      }
      lastDownload = { state: 'downloading', videoId: videoId, title: title || '', downloaded: 0, total: -1 };
      updateDownloadUi();
      broadcast();
    } catch (e) {
      lastDownload = { state: 'failed', videoId: videoId, title: title || '', error: 'error', message: 'Unduhan tidak bisa dimulai.' };
      updateDownloadUi();
      broadcast();
    }
  }

  function showTv(id) {
    $('waitScreen').classList.toggle('hidden', id !== 'wait');
    $('playerScreen').classList.toggle('hidden', id !== 'player');
    var idle = $('idleScreen'); if (idle) idle.classList.toggle('hidden', id !== 'idle');
  }

  // Losing all controllers never interrupts playback or drops the TV queue.
  var peerLeftTimer = null;
  function peerLeftGrace() {
    showPhoneConnected(false);
    if (!current && !localPlaying) showTvIdle();
    if (peerLeftTimer) return;
    peerLeftTimer = setTimeout(function () {
      peerLeftTimer = null;
      /* v2.2.1: HP putus sementara tidak menghapus lagu/antrean.
         Reset hanya kalau memang tidak ada lagu/antrean aktif. */
      if (!hadPhone && !current && !queue.length && !localPlaying) resetSession();
    }, 60000);
  }
  function cancelPeerLeftGrace() {
    if (peerLeftTimer) { clearTimeout(peerLeftTimer); peerLeftTimer = null; }
  }
  // Reset sekali saat server menutup sesi. Abaikan balasan polling yang terlambat.
  function observeSession(epoch) {
    if (typeof epoch !== 'number') return;
    if (sessionEpoch !== null && epoch <= sessionEpoch) return;
    /* v2.2.1: epoch naik = server menutup sesi lama, BUKAN perintah
       menghapus lagu/antrean yang sedang jalan. Dulu resetSession()
       di sini membypass grace dan mengosongkan antrean TV. */
    sessionEpoch = epoch;
  }

  function stopStream() {
    clearVideoFailure();
    cancelBufferTimer();
    current = null; playing = false; buffering = false;
    position = 0; duration = 0; pendingVideo = null;
    if (player && !playerReady) {
      try { player.destroy(); } catch (e) {}
      player = null;
    } else if (player) {
      try { player.stopVideo(); }
      catch (e) { try { player.pauseVideo(); } catch (e2) {} }
    }
  }

  function resetSession() {
    stopStream();
    queue = []; history = [];
    if (localPlaying) stopLocal(); // Transpose: matikan pemutar lokal
    showTv('wait');
    broadcast();
  }


  function applyQuality() {
    if (player && playerReady && player.setPlaybackQuality) {
      try { player.setPlaybackQuality(videoQuality); } catch (e) {}
    }
  }
  /* Prefetch ringan lagu berikutnya: panaskan koneksi YouTube dan
     thumbnail antrean pertama. Tidak membuat player kedua dan tidak
     mengunduh video, jadi tidak mengganggu lagu yang sedang jalan. */
  var prefetchedThumb = '';
  function prefetchNext() {
    if (MODE !== 'tv' && MODE !== 'hp') return;
    ['https://www.youtube.com','https://i.ytimg.com'].forEach(function (href) {
      if (document.querySelector('link[data-glng-preconnect="'+href+'"]')) return;
      var l = document.createElement('link');
      l.rel = 'preconnect'; l.href = href; l.setAttribute('data-glng-preconnect', href);
      document.head.appendChild(l);
    });
    var next = queue[0];
    if (next && next.thumb && next.thumb !== prefetchedThumb) {
      prefetchedThumb = next.thumb;
      var img = new Image(); img.src = next.thumb;
    }
  }
  var videoFailed = false;
  var apiTimeout = null;
  function clearVideoFailure() {
    clearTimeout(apiTimeout);
    videoFailed = false;
    var el = $('videoFailure');
    if (el) el.classList.add('hidden');
    var hf = $('hpFailure'); if (hf) hf.classList.add('hidden');
  }
  function failVideo(code) {
    if (!current || localPlaying) return;
    var detail = code !== undefined && code !== null && code !== '' ? ' (kode ' + code + ')' : '';
    cancelBufferTimer();
    clearTimeout(apiTimeout);
    pendingVideo = null;
    videoFailed = true;
    playing = buffering = false;
    if (MODE === 'hp') { var hf2 = $('hpFailure'); if (hf2) hf2.classList.remove('hidden');
      var hft = $('hpFailureText'); if (hft) hft.textContent = 'Video tidak bisa dimuat' + detail + '. Periksa internet HP.'; }
    else {
      $('failedTitle').textContent = current.title;
      $('videoFailure').classList.remove('hidden');
      $('retryVideo').focus();
    }
    broadcast();
  }
  function retryVideo() {
    if (!videoFailed || !current) return;
    clearVideoFailure();
    if (!window.YT) ytLoaded = false;
    if (player && !playerReady) {
      try { player.destroy(); } catch (e) {}
      player = null;
    }
    playing = buffering = true;
    pokeOverlay();
    loadVideo(current);
    broadcast();
  }

  function loadYTApi() {
    if (MODE !== 'tv' && MODE !== 'hp') return; // Remote murni tidak memutar media
    if (ytLoaded || window.YT) return;
    ytLoaded = true;
    var s = document.createElement('script');
    s.src = 'https://www.youtube.com/iframe_api';
    s.onerror = function () {
      ytLoaded = false;
      if (pendingVideo && !player) failVideo('api');
    };
    document.head.appendChild(s);
  }

  window.onYouTubeIframeAPIReady = function () {
    if (pendingVideo && !player) createPlayer(pendingVideo);
  };

  function createPlayer(videoId) {
    pendingVideo = null;
    /* JANGAN PERNAH ada dua player di div yang sama: hancurkan dulu.
       Tanpa ini, player lama tetap jalan tapi tak terpegang (orphan),
       sementara `player` menunjuk ke player baru yang gagal init —
       semua perintah sesudahnya (ganti lagu, next, pause, seek) hilang. */
    if (player) { try { player.destroy(); } catch (e) {} player = null; playerReady = false; }
    player = new YT.Player(MODE === 'hp' ? 'hpPlayer' : 'player', {
      videoId: videoId,
      playerVars: { start: Math.floor(position), autoplay: playing ? 1 : 0, controls: MODE === 'hp' ? 1 : 0, fs: MODE === 'hp' ? 1 : 0, rel: 0, modestbranding: 1, playsinline: 1, enablejsapi: 1, origin: (location.origin && location.origin.indexOf('http') === 0) ? location.origin : undefined },
      events: {
        onReady: function (e) {
          if (e.target !== player || videoFailed) return;
          clearVideoFailure();
          playerReady = true;
          updateNowBar();
          try { e.target.setVolume(volume); } catch (err) {}
          applyQuality();
          /* v1.4.10: lagu lokal sedang jalan -> jangan autoplay stream.
             Player ini dibuat untuk lagu stream yang sudah dibatalkan
             saat lagu lokal diputar. */
          if (localPlaying || !current) { e.target.stopVideo(); return; }
          if (playing) e.target.playVideo();
          /* lagu yang diminta saat player masih init: putar sekarang */
          if (pendingVideo) { var v = pendingVideo; pendingVideo = null; loadVideoByIdSafe(v); }
        },
        onStateChange: function (e) {
          /* v1.4.10: stopVideo() dari playLocal memicu ENDED juga.
             Kalau lagu lokal sedang jalan, jangan lanjut ke antrean
             stream, kalau tidak stream hidup lagi di atas lagu lokal. */
          if (!current || localPlaying || e.target !== player) return;
          if (e.data === YT.PlayerState.ENDED) { playNext(); }
          else if (e.data === YT.PlayerState.PLAYING) { clearVideoFailure(); playing = true; buffering = false; clearTimeout(bufferTimer); bufferTimer = null; applyQuality(); broadcast(); }
          else if (e.data === YT.PlayerState.BUFFERING) { buffering = true; armAdaptiveDowngrade(); broadcast(); }
          else if (e.data === YT.PlayerState.PAUSED) { playing = false; buffering = false; clearTimeout(bufferTimer); bufferTimer = null; broadcast(); }
        },
        onError: function (e) { if (e.target === player) failVideo(e.data); }
      }
    });
  }

  function cancelBufferTimer() {
    clearTimeout(bufferTimer);
    bufferTimer = null;
  }

  // A quality hint must never reload a playing video. YouTube chooses the actual stream.
  function armAdaptiveDowngrade() {
    if (qualityMode !== 'adaptive' || bufferTimer || !buffering || !current || localPlaying) return;
    var i = ADAPTIVE_LADDER.indexOf(videoQuality);
    if (i < 0 || i >= ADAPTIVE_LADDER.length - 1) return;
    bufferTimer = setTimeout(function () {
      bufferTimer = null;
      if (!buffering || !current || localPlaying || qualityMode !== 'adaptive') return;
      videoQuality = ADAPTIVE_LADDER[i + 1];
      applyQuality();
      broadcast();
      armAdaptiveDowngrade();
    }, 4000);
  }

  function loadVideoByIdSafe(videoId) {
    try {
      if (videoQuality === 'default') player.loadVideoById(videoId);
      else player.loadVideoById({ videoId: videoId, suggestedQuality: videoQuality });
    } catch (e) {
      /* player rusak: bangun ulang dari nol (destroy dulu di createPlayer) */
      createPlayer(videoId);
    }
  }

  function loadVideo(v) {
    clearVideoFailure();
    if (!playerReady) apiTimeout = setTimeout(function () {
      if (!playerReady) failVideo('timeout');
    }, 20000);
    if (!player) { pendingVideo = v.videoId; loadYTApi(); if (window.YT && window.YT.Player) createPlayer(v.videoId); return; }
    /* player ada tapi belum ready (internet lambat = init bisa makan detik):
       JANGAN panggil loadVideoById dulu — simpan, onReady yang eksekusi.
       Dulu di sini langsung dipanggil dan throw-nya bikin player ganda. */
    if (!playerReady) { pendingVideo = v.videoId; return; }
    loadVideoByIdSafe(v.videoId);
  }

  function playNow(v, batchId) {
    if (current) history.push(current);
    queue = queue.filter(function (it) { return it.videoId !== v.videoId; });
    /* Transpose: lagu YouTube menggantikan pemutar lokal */
    if (localPlaying) stopLocal();
    cancelBufferTimer();
    current = v;
    if (qualityMode === 'adaptive') videoQuality = 'hd1080';
    playing = true; buffering = true; position = 0; duration = 0;
    loadVideo(v);
    updateNowBar();
    if (MODE === 'hp') { var hw = $('hpPlayerWrap'); if (hw) hw.classList.remove('hidden'); }
    else { pokeOverlay(); showTv('player'); }
    broadcast(batchId);
  }

  /* v2.4.0: layar karaoke menunggu lagu berikutnya. Dipakai saat
     antrean habis / lagu lokal berhenti tapi HP masih terhubung:
     TV TIDAK balik ke QR. QR hanya untuk belum ada HP. */
  function showTvIdle() {
    /* v2.5.0: layar tunggu penuh (bukan player kosong yang auto-hide
       jadi ungu polos): status HP, lagu terakhir, antrean berikutnya. */
    var last = history.length ? history[history.length - 1] : null;
    var il = $('idleLast'); if (il) il.textContent = last ? songLabel(last) : 'Belum ada lagu diputar';
    var inx = $('idleNext');
    if (inx) inx.textContent = queue.length ? songLabel(queue[0]) : 'Belum ada yang mengantre';
    var ip = $('idlePhone');
    if (ip) ip.innerHTML = '<i></i> ' + (hadPhone ? 'HP terhubung' : 'Menunggu HP');
    showTv('idle');
  }
  function playNext() {
    if (queue.length > 0) { playNow(queue.shift()); return; }
    if (current) history.push(current);
    stopStream();
    if (MODE === 'hp') { var hw2 = $('hpPlayerWrap'); if (hw2) hw2.classList.add('hidden'); }
    else if (hadPhone || peerLeftTimer || queue.length) showTvIdle(); else showTv('wait');
    broadcast();
  }

  function playPrev() {
    if (position > 5) { replay(); return; }
    if (history.length > 0) {
      /* v1.4.10: lagu stream sebelumnya diminta user -> lagu lokal
         yang sedang jalan berhenti dulu. */
      if (localPlaying) stopLocal();
      if (current) queue.unshift(current);
      current = null;
      playNow(history.pop());
      return;
    }
    replay();
  }

  function replay() {
    /* v1.4.10: ulang lagu stream -> lagu lokal berhenti dulu, kalau
       memang ada player stream. Tanpa player, tidak ada yang
       diulang dan lagu lokal dibiarkan jalan. */
    if (localPlaying && player) stopLocal();
    if (player && playerReady) { try { player.seekTo(0, true); player.playVideo(); } catch (e) {} }
    position = 0; playing = true; broadcast();
  }

  function updateNowBar() {
    var preparing = !!current && !playerReady && !videoFailed;
    $('playerScreen').classList.toggle('preparing', preparing);
    if (!current) return;
    $('nowTitle').textContent = current.title;
    var singer = $('nowSinger');
    if (singer) singer.textContent = current.singer || 'Sedang diputar';
    $('nextTitle').textContent = queue.length > 0 ? 'Berikutnya  /  ' + songLabel(queue[0]) : 'Antrean kosong, tambah lagu dari HP';
    var qc = $('tvOvQuality'); if (qc) qc.textContent = 'Target ' + ({medium:'360p',large:'480p',hd720:'720p',hd1080:'1080p',default:'Auto'})[videoQuality] || videoQuality;
    var tb = $('tvBuffering'); if (tb) tb.classList.toggle('hidden', !buffering && !preparing);
    /* v2.0.9: JANGAN pokeOverlay di sini. broadcast() jalan tiap
       1 dtk saat lagu diputar, jadi timer sembunyi 3,5 dtk selalu
       di-reset dan overlay tidak pernah hilang (layar penuh tulisan).
       Overlay ditampilkan hanya oleh event nyata: lagu mulai,
       ganti kualitas, sentuhan/remote TV. */
  }

  // Save queue changes immediately and progress in 15-second steps, never during a sync-only reconnect.
  var lastCheckpoint = '';
  function savePlayback() {
    if (MODE === 'hp') {
      try {
        var hpState = current || queue.length ? JSON.stringify({ current: current, queue: queue, playing: playing, position: Math.floor(position / 15) * 15 }) : '';
        if (hpState !== lastCheckpoint) { lastCheckpoint = hpState; localStorage.setItem('glng-hp-playback', hpState); }
      } catch (e) {}
      return;
    }
    if (!window.Android || !window.Android.savePlayback) return;
    var state = current || queue.length ? JSON.stringify({
      current: current, queue: queue, playing: playing, videoFailed: videoFailed,
      position: Math.floor(position / 15) * 15
    }) : '';
    if (state === lastCheckpoint) return;
    try { window.Android.savePlayback(state); lastCheckpoint = state; } catch (e) {}
  }
  function restorePlayback() {
    if (MODE === 'hp') {
      try {
        var hpSaved = JSON.parse(localStorage.getItem('glng-hp-playback') || 'null');
        if (!hpSaved || !Array.isArray(hpSaved.queue)) return;
        queue = hpSaved.queue.slice(0, 100);
        current = hpSaved.current || queue.shift() || null;
        if (!current) return;
        position = hpSaved.current ? hpSaved.position || 0 : 0;
        playing = !!hpSaved.playing; buffering = playing;
        var hw3 = $('hpPlayerWrap'); if (hw3) hw3.classList.remove('hidden');
        loadVideo(current);
      } catch (e) { current = null; queue = []; }
      return;
    }
    if (!window.Android || !window.Android.readPlayback) return;
    try {
      var state = JSON.parse(window.Android.readPlayback() || 'null');
      if (!state || !Array.isArray(state.queue)) return;
      queue = state.queue.slice(0, 100);
      current = state.current || queue.shift() || null;
      if (!current) return;
      position = state.current ? state.position || 0 : 0;
      playing = !!state.playing;
      buffering = playing;
      showTv('player');
      // A failed song needs an explicit retry. A paused iframe can otherwise stay blank.
      if (state.videoFailed) { failVideo(); return; }
      loadVideo(current);
      updateNowBar();
      pokeOverlay();
    } catch (e) { current = null; queue = []; }
  }

  function broadcast(batchId) {
    savePlayback();
    if (MODE === 'hp') {
      renderState({ type: 'state', batchId: batchId, videoFailed: videoFailed, current: current, queue: queue.slice(),
        playing: playing, position: position, duration: duration, volume: volume,
        quality: qualityMode === 'adaptive' ? 'adaptive' : videoQuality,
        actualQuality: (player && playerReady && player.getPlaybackQuality) ? (function(){ try { return player.getPlaybackQuality(); } catch(e){ return ''; } })() : '',
        buffering: buffering, local: null });
      return;
    }
    updateNowBar();
    /* Daftar lagu lokal dikirim ke HP cuma kalau ada perubahan
       (scan ulang / ganti folder), supaya broadcast tiap detik
       tidak membawa daftar yang sama berulang-ulang. */
    var includeSongs = localSongsRev !== localSongsSentRev;
    if (includeSongs) localSongsSentRev = localSongsRev;
    /* State unduhan selalu dibaca dari native (bukan ingatan
       halaman), supaya Remote yang baru sambung langsung dapat
       progres yang benar, dan unduhan yang jalan terus terlihat
       walau HP sempat putus. */
    var dl = lastDownload;
    var lp = null;
    try {
      var lb0 = localBridge();
      if (lb0 && lb0.localDownloadState) {
        var ds = JSON.parse(lb0.localDownloadState() || '{}');
        if (ds && ds.state) { dl = ds; lastDownload = ds; }
      }
      /* Posisi + durasi lagu lokal buat bilah progres Remote. */
      if (lb0 && lb0.localState) {
        try { lp = JSON.parse(lb0.localState() || '{}'); } catch (e2) {}
      }
    } catch (e) {}
    send({ type: 'state', batchId: batchId, videoFailed: videoFailed, current: current, queue: queue, playing: playing,
           position: position, duration: duration, volume: volume, quality: qualityMode === 'adaptive' ? 'adaptive' : videoQuality, actualQuality: (player && playerReady && player.getPlaybackQuality) ? (function(){ try { return player.getPlaybackQuality(); } catch(e){ return ''; } })() : '', buffering: buffering,
           /* Transpose: status pemutar lokal buat Remote */
           local: { playing: localPlaying && !localPaused, paused: localPaused,
                    id: localId, title: localTitle,
                    semitones: localSemi, isVideo: localIsVideo,
                    position: (lp && typeof lp.position === 'number') ? lp.position : 0,
                    duration: (lp && typeof lp.duration === 'number') ? lp.duration : 0,
                    folder: localFolderName, download: dl,
                    songs: includeSongs ? localSongs.slice(0, 200) : undefined } });
  }

  function tvCommand(msg) {
    switch (msg.type) {
      case 'play':
        if (msg.videoId) playNow({ videoId: msg.videoId, title: msg.title || '', thumb: msg.thumb || '' });
        break;
      case 'queue_add':
        if (msg.videoId && (!current || current.videoId !== msg.videoId)
            && queue.length < 100 && !queue.some(function (item) { return item.videoId === msg.videoId; })) {
          queue.push({ videoId: msg.videoId, title: msg.title || '', thumb: msg.thumb || '' });
          prefetchNext();
        }
        broadcast();
        break;
      case 'playlist_play':
        /* v2.4.1: Kirim & Putar memindahkan Pilihan ke Antrean TV.
           Lagu sedang jalan: semua masuk antrean (antrean lama
           tidak dihapus, lagu jalan tidak dipotong). Belum ada
           lagu jalan: lagu pertama diputar, sisanya antre. */
        if (!Array.isArray(msg.items) || !msg.items.length) break;
        var seen = Object.create(null);
        if (current) seen[current.videoId] = true;
        queue.forEach(function (it) { seen[it.videoId] = true; });
        var tracks = msg.items.filter(function (it) {
          if (!it || typeof it.videoId !== 'string' || !it.videoId || seen[it.videoId]) return false;
          seen[it.videoId] = true;
          return true;
        }).map(function (it) {
          return { videoId: it.videoId, title: it.title || '', thumb: it.thumb || '', singer: String(it.singer || '').trim().slice(0, 30) };
        });
        if (!tracks.length) { broadcast(msg.batchId); break; }
        if (current || localPlaying) {
          queue = queue.concat(tracks).slice(0, 100);
          broadcast(msg.batchId);
        } else {
          queue = queue.concat(tracks.slice(1)).slice(0, 100);
          playNow(tracks[0], msg.batchId);
        }
        prefetchNext();
        break;
      case 'set_quality':
        if (QUALITIES.indexOf(msg.value) < 0) break;
        cancelBufferTimer();
        qualityMode = msg.value === 'adaptive' ? 'adaptive' : 'fixed';
        videoQuality = qualityMode === 'adaptive' ? 'hd1080' : msg.value;
        applyQuality();
        armAdaptiveDowngrade();
        pokeOverlay();
        broadcast();
        break;
      case 'pause':
        /* Lagu lokal jalan -> jeda lagu lokal; kalau tidak, jeda stream. */
        if (localPlaying) { pauseLocal(); break; }
        if (player && playerReady) { try { player.pauseVideo(); } catch (e) {} }
        playing = false; broadcast();
        break;
      case 'resume':
        if (videoFailed) { retryVideo(); break; }
        /* Lagu lokal dijeda -> lanjutkan lagu lokal; kalau tidak,
           lanjutkan stream. */
        if (localPlaying) { resumeLocal(); break; }
        if (player && playerReady) { try { player.playVideo(); } catch (e) {} }
        playing = true; broadcast();
        break;
      case 'next':
        if (localPlaying) { localNext(); break; }
        playNext(); break;
      case 'prev':
        if (localPlaying) { localPrev(); break; }
        playPrev(); break;
      case 'replay':
        if (videoFailed) { retryVideo(); break; }
        if (localPlaying) { localReplay(); break; }
        replay(); break;
      case 'seek':
        var s = parseFloat(msg.value);
        if (localPlaying) { if (!isNaN(s)) localSeekTo(s); break; }
        if (!isNaN(s) && player && playerReady) {
          try { player.seekTo(Math.max(0, s), true); } catch (e) {}
          position = Math.max(0, s); broadcast();
        }
        break;
      case 'volume':
        volume = Math.max(0, Math.min(100, parseInt(msg.value, 10) || 0));
        if (player && playerReady) {
          try { if (volume > 0) player.unMute(); } catch (e) {}
          try { player.setVolume(volume); } catch (e) {}
        }
        /* Transpose: volume musik ikut ke pemutar lokal */
        var lb = localBridge();
        if (lb) { try { lb.localVolume(volume); } catch (e) {} }
        broadcast();
        break;
      case 'queue_remove':
        var i = msg.videoId ? queue.findIndex(function (item) {
          return item.videoId === msg.videoId;
        }) : parseInt(msg.index, 10);
        if (!isNaN(i) && i >= 0 && i < queue.length) { queue.splice(i, 1); broadcast(); }
        break;
      case 'queue_clear':
        queue = []; broadcast();
        break;
      /* ---------- Transpose file lokal (bukan rilis) ---------- */
      case 'local_play':
        if (msg.id) playLocal(msg.id);
        break;
      case 'local_stop':
        if (localPlaying) { stopLocal(); broadcast(); }
        break;
      case 'transpose':
        localSetSemi(msg.value);
        break;
      case 'transpose_delta':
        localSetSemi(localSemi + (parseInt(msg.delta, 10) || 0));
        break;
      /* ---------- Unduh video ke TV (MP4) ---------- */
      case 'download':
        if (msg.videoId) startLocalDownload(msg.videoId, msg.title || '');
        break;
      case 'delete_download':
        /* Hapus file unduhan di TV (dari tab Download HP / modal TV):
           kalau file itu sedang diputar lokal, hentikan dulu. Daftar
           di-scan ulang lalu dikirim ke HP lewat broadcast. */
        if (msg.id) {
          if (localPlaying && localId === msg.id) stopLocal();
          var delB = localBridge();
          if (delB && delB.localDeleteDownload) {
            try { delB.localDeleteDownload(msg.id); } catch (e) {}
          }
          refreshLocalList(true);
          broadcast();
        }
        break;
      case 'sync':
        broadcast();
        break;
      case 'get_state':
        /* Remote baru sambung (atau buka tab Download): baca ulang
           folder lokal dari disk, bukan cache — unduhan yang sudah
           selesai tetap muncul walau HP sempat putus. */
        refreshLocalList(true);
        broadcast();
        break;
    }
  }

  function showPhoneConnected(on) {
    var b = $('phoneConnectedBanner');
    if (b) b.classList.toggle('hidden', !on);
    var cd = $('qrCountdown');
    if (cd && on) cd.textContent = 'HP terhubung ✓ — cari lagu dari HP';
  }

  function initTv() {
    initSplashOnboard();
    document.addEventListener('mousemove', pokeOverlay);
    document.addEventListener('keydown', pokeOverlay);
    document.addEventListener('click', pokeOverlay);
    $('tvView').classList.remove('hidden');
    showTv('wait');
    restorePlayback();
    loadYTApi(); /* panaskan API sejak layar tunggu, bukan lagu pertama */
    prefetchNext();
    /* tombol Keluar: layar QR + bar bawah player, dua-duanya panggil
       bridge Android yang mematikan service lalu menutup aplikasi */
    var ex1 = $('btnExitWait'); if (ex1) ex1.onclick = exitApp;
    var ex2 = $('btnExitPlayer'); if (ex2) ex2.onclick = exitApp;
    var ab = $('btnAboutWait'); if (ab) ab.onclick = openAbout;
    var ex3 = $('btnExitIdle'); if (ex3) ex3.onclick = exitApp;
    var li = $('btnLocalIdle'); if (li) li.onclick = openLocalModal;
    /* Transpose file lokal: tombol + modal di layar tunggu dan
       tombol kecil di bar bawah player. Di browser biasa (tanpa bridge
       Android) tombolnya tetap ada tapi tidak memutar apa-apa. */
    var lw = $('btnLocalWait'); if (lw) lw.onclick = openLocalModal;
    var lp = $('btnLocalPlayer'); if (lp) lp.onclick = openLocalModal;
    var lc = $('btnLocalClose'); if (lc) lc.onclick = closeLocalModal;
    var lsv = $('btnLocalShowVideo');
    if (lsv) lsv.onclick = function () {
      var b = localBridge();
      if (b && b.localShowVideo) { try { b.localShowVideo(); } catch (e) {} }
    };
    var lplay = $('btnLocalPlay');
    if (lplay) lplay.onclick = function () {
      var sel = $('localSongSel');
      if (sel && sel.value) playLocal(sel.value);
    };
    var lstop = $('btnLocalStop'); if (lstop) lstop.onclick = function () { if (localPlaying) { stopLocal(); broadcast(); } };
    var ldel = $('btnLocalDelete'); if (ldel) ldel.onclick = deleteSelectedLocal;
    var ldown = $('btnLocalDown'); if (ldown) ldown.onclick = function () { localSetSemi(localSemi - 1); };
    var lup = $('btnLocalUp'); if (lup) lup.onclick = function () { localSetSemi(localSemi + 1); };
    var lreset = $('btnLocalReset'); if (lreset) lreset.onclick = function () { localSetSemi(0); };
    var tv = $('tvVersion'); if (tv) tv.textContent = 'v' + installedName();
    checkForUpdate(false); // cek update tiap aplikasi dibuka
    /* polling /api/info tiap detik: tampilkan kode pairing terbaru +
       hitung mundur rotasi QR, dan jadi cadangan kalau pesan peer_left
       kelewat saat WS TV sedang reconnect */
    var pageReady = false;
    function readyAfterPaint() {
      if (pageReady || !window.Android || !window.Android.onPageReady) return;
      pageReady = true;
      requestAnimationFrame(function () {
        requestAnimationFrame(function () { window.Android.onPageReady(); });
      });
    }
    if ($('retryVideo')) $('retryVideo').onclick = retryVideo;
    if ($('skipVideo')) $('skipVideo').onclick = playNext;
    var invite = $('btnInvite');
    if (invite) invite.onclick = function () { showTv('wait'); };
    var back = $('phoneConnectedBanner');
    if (back) back.onclick = function () { showTvIdle(); };
    function refreshQrInfo() {
      fetch('/api/info').then(function (r) { return r.json(); }).then(function (info) {
        observeSession(info.epoch);
        var offline = info.ip === '127.0.0.1';
        $('qrImg').classList.toggle('hidden', offline);
        $('pairCode').classList.toggle('hidden', offline);
        if (info.code && !offline) {
          $('pairCode').textContent = String(info.code).split('').join(' ');
          var qrKey = info.ip + '/' + info.code;
          var qi = $('qrImg');
          if (qrKey !== lastCode || (qi.complete && qi.naturalWidth === 0)) {
            lastCode = qrKey;
            qi.onload = readyAfterPaint;
            qi.onerror = function () { lastCode = ''; };
            qi.src = '/qr.png?t=' + Date.now();
          }
        }
        if (info.ip) $('waitIp').textContent = offline ? '' : 'TV: ' + info.ip + ' · port ' + location.port;
        var cd = $('qrCountdown');
        if (cd) {
          if (offline) cd.textContent = 'Sambungkan TV ke jaringan yang sama dengan HP.';
          else if (info.phoneConnected) cd.textContent = 'HP terhubung. QR dijeda.';
          else if (info.reconnectIn > 0) cd.textContent = 'Menunggu HP selama ' + info.reconnectIn + ' dtk';
          else if (typeof info.codeExpiresIn === 'number') cd.textContent = 'QR baru dalam ' + info.codeExpiresIn + ' dtk';
          else cd.textContent = '';
        }
        if (offline || info.phoneConnected) readyAfterPaint();
        if (!info.phoneConnected && hadPhone) {
          hadPhone = false;
          peerLeftGrace();
        }
        if (info.phoneConnected) {
          var joined = !hadPhone;
          hadPhone = true; cancelPeerLeftGrace(); showPhoneConnected(true);
          if (joined && !current && !localPlaying) showTvIdle();
        }
      }).catch(function () {});
    }
    refreshQrInfo();
    setInterval(refreshQrInfo, 1000);
    // posisi player tiap 1 detik saat jalan
    setInterval(function () {
      if (player && playerReady && playing) {
        try {
          position = player.getCurrentTime() || 0;
          duration = player.getDuration() || 0;
        } catch (e) {}
        broadcast();
      } else if (localPlaying && !localPaused) {
        /* Lagu lokal jalan: kirim posisi ke HP tiap detik supaya
           bilah progres + waktu di Remote ikut jalan. */
        broadcast();
      }
    }, 1000);
  }

  /* ================= MODE PHONE ================= */
  var lastState = null;
  var volDragging = false;

  // Pilihan tetap di HP sampai lagu terkonfirmasi pada state TV.
  var PLAYLIST_KEY = 'karaokePlaylist.v1';
  var savedPlaylist = [];      // [{videoId, title, thumb}]
  var liveQueue = [];          // antrean TV terakhir dari state

  /* ---------- Unduhan MP4 ke TV ----------
     Daftar unduhan = file di folder download TV (datang lewat
     broadcast state, sumber "download"), BUKAN simpanan di HP:
     buka tab Download / sambung ulang selalu baca ulang dari TV,
     jadi daftar tidak hilang walau HP sempat putus. */
  var dlButtons = {};          // videoId -> tombol ↓ di hasil pencarian
  var phoneLocalSongs = [];    // daftar lagu lokal terakhir dari TV
  var lastDownloadP = { state: 'idle' }; // progres unduhan terakhir dari TV
  var pendingDl = null;      // unduhan yang baru diketuk ↓, menunggu kabar TV
  var pendingDlTimer = null; // pengawas: TV diam 12 detik = beri tahu user

  // localStorage terpisah per IP:port. Aplikasi Remote menyimpan koleksi lintas alamat TV.
  function readCollection(key) {
    var bridge = window.Android;
    if (bridge && bridge.readCollection) {
      var saved = bridge.readCollection(key);
      if (saved) return saved;
    }
    var old = localStorage.getItem(key);
    if (old && bridge && bridge.saveCollection) bridge.saveCollection(key, old);
    return old;
  }

  function writeCollection(key, items) {
    var json = JSON.stringify(items);
    if (window.Android && window.Android.saveCollection) window.Android.saveCollection(key, json);
    localStorage.setItem(key, json);
  }

  function loadSavedPlaylist() {
    savedPlaylist = [];
    try {
      var raw = readCollection(PLAYLIST_KEY);
      if (raw) {
        var arr = JSON.parse(raw);
        if (Array.isArray(arr)) {
          savedPlaylist = arr.filter(function (it) { return it && it.videoId; })
            .map(function (it) { return { videoId: it.videoId, title: it.title || '', thumb: it.thumb || '' }; });
        }
      }
    } catch (e) {}
  }

  function storeSavedPlaylist() {
    try { writeCollection(PLAYLIST_KEY, savedPlaylist); }
    catch (e) { setSearchStatus('Playlist tidak dapat disimpan di HP.'); }
  }

  /* Tambah satu lagu ke playlist tersimpan (dedupe by videoId).
     Dipanggil saat user menekan "+" — langsung simpan, jangan
     tunggu gema state dari TV. */
  function addToSavedPlaylist(it) {
    if (!it || !it.videoId) return false;
    for (var i = 0; i < savedPlaylist.length; i++) {
      if (savedPlaylist[i].videoId === it.videoId) return false;
    }
    savedPlaylist.push({ videoId: it.videoId, title: it.title || '', thumb: it.thumb || '' });
    storeSavedPlaylist();
    return true;
  }

  function removeFromSavedPlaylist(videoId) {
    for (var i = 0; i < savedPlaylist.length; i++) {
      if (savedPlaylist[i].videoId === videoId) { savedPlaylist.splice(i, 1); storeSavedPlaylist(); return true; }
    }
    return false;
  }

  /* v2.4.1 alur pilihan pengguna: "+" selalu masuk Pilihan belum
     dikirim dulu, TIDAK langsung Antrean TV. Baru "Kirim & Putar"
     memindahkannya ke Antrean TV lalu Pilihan kosong. */
  function addSong(it) {
    if (lastState && lastState.current && lastState.current.videoId === it.videoId) {
      return MODE === 'hp' ? 'Lagu sedang diputar.' : 'Lagu sedang diputar di TV.';
    }
    if (liveQueue.some(function (v) { return v.videoId === it.videoId; })) {
      return MODE === 'hp' ? 'Lagu sudah ada di antrean HP.' : 'Lagu sudah ada di antrean TV.';
    }
    var added = addToSavedPlaylist(it);
    renderPlaylist();
    return added ? 'Masuk Pilihan · ' + it.title
                 : 'Lagu sudah ada di Pilihan.';
  }

  function clearSavedPlaylist() {
    savedPlaylist = [];
    storeSavedPlaylist();
  }

  function setPlaylistStatus(t) { var el = $('playlistStatus'); if (el) el.textContent = t || ''; }

  /* ---------- Favorit + Riwayat (lokal HP saja) ----------
     Tanpa akun/server: localStorage di Remote. Favorit maks 200,
     riwayat maks 50 terbaru, dedupe by videoId. */
  var FAV_KEY='karaokeFavorit.v1', HIST_KEY='karaokeRiwayat.v1';
  var favorites=[], playHistory=[], lastHistId='';
  function loadFavHist(){
    function load(k){ try{var a=JSON.parse(readCollection(k)||'[]'); return Array.isArray(a)?a.filter(function(x){return x&&x.videoId;}).map(function(x){return{videoId:x.videoId,title:x.title||'',thumb:x.thumb||''};}):[];}catch(e){return[];} }
    favorites=load(FAV_KEY).slice(0,200); playHistory=load(HIST_KEY).slice(0,50);
  }
  function storeFavHist(){ try{writeCollection(FAV_KEY,favorites);writeCollection(HIST_KEY,playHistory);}catch(e){} }
  function isFav(id){ return favorites.some(function(x){return x.videoId===id;}); }
  function toggleFav(it){
    if(!it||!it.videoId) return false;
    if(isFav(it.videoId)){ favorites=favorites.filter(function(x){return x.videoId!==it.videoId;}); }
    else { favorites.unshift({videoId:it.videoId,title:it.title||'',thumb:it.thumb||''}); favorites=favorites.slice(0,200); }
    storeFavHist(); renderFavHist(); updateFavNow(); return isFav(it.videoId);
  }
  function recordHistory(it){
    if(!it||!it.videoId||it.videoId===lastHistId) return;
    lastHistId=it.videoId;
    playHistory=playHistory.filter(function(x){return x.videoId!==it.videoId;});
    playHistory.unshift({videoId:it.videoId,title:it.title||'',thumb:it.thumb||''});
    playHistory=playHistory.slice(0,50); storeFavHist(); renderFavHist();
  }
  function favButton(it){
    var b=document.createElement('button'); b.className='result-fav'+(isFav(it.videoId)?' on':'');
    b.textContent=isFav(it.videoId)?'★':'☆'; b.title='Favorit';
    b.onclick=function(ev){ ev.stopPropagation(); var on=toggleFav(it); b.textContent=on?'★':'☆'; b.classList.toggle('on',on); setSearchStatus((on?'Ditambah ke favorit: ':'Dihapus dari favorit: ')+it.title); };
    return b;
  }
  function updateFavNow(){
    var b=$('btnFavNow'); if(!b) return;
    var cur=lastState&&lastState.current;
    b.textContent=(cur&&isFav(cur.videoId))?'★':'☆';
    b.style.color=(cur&&isFav(cur.videoId))?'#fbbf24':'';
  }
  function renderFavHist(){
    var fc=$('favCount'),hc=$('histCount'),tc=$('tabFavoritCount');
    if(fc)fc.textContent=favorites.length; if(hc)hc.textContent=playHistory.length; if(tc)tc.textContent=favorites.length || '';
    function fill(id,items,emptyText,isHist){
      var list=$(id); if(!list)return; list.innerHTML='';
      if(!items.length){var e=document.createElement('div');e.className='queue-empty';e.textContent=emptyText;list.appendChild(e);return;}
      items.forEach(function(it){
        var row=document.createElement('div');row.className='queue-item';
        var img=document.createElement('img');img.src=it.thumb||'';img.alt='';img.referrerPolicy='no-referrer';
        var t=document.createElement('div');t.className='result-title';t.textContent=it.title;t.style.flex='1';
        var add=document.createElement('button');add.className='result-add';add.textContent='+';add.title='Tambah ke Pilihan';
        add.onclick=function(ev){ev.stopPropagation();$('favoriteStatus').textContent=addSong(it);};
        var rm=document.createElement('button');rm.className='queue-remove';rm.textContent='✕';rm.title='Hapus';
        rm.onclick=function(ev){ev.stopPropagation();if(isHist){playHistory=playHistory.filter(function(x){return x.videoId!==it.videoId;});if(lastHistId===it.videoId)lastHistId='';}else{favorites=favorites.filter(function(x){return x.videoId!==it.videoId;});}storeFavHist();renderFavHist();updateFavNow();};
        row.appendChild(img);row.appendChild(t);row.appendChild(favButton(it));row.appendChild(add);row.appendChild(rm);
        row.onclick = function () { $('favoriteStatus').textContent = addSong(it); };
        list.appendChild(row);
      });
    }
    fill('favList',favorites,'Belum ada favorit. Ketuk ☆ di hasil cari, playlist, atau lagu yang diputar.',false);
    fill('histList',playHistory,'Riwayat kosong. Lagu yang diputar akan tercatat di sini.',true);
  }


  // Antrean TV dapat berubah dari HP lain. Hapus berdasarkan ID, bukan posisi lama.
  function renderLiveQueue() {
    var list = $('liveQueueList');
    list.innerHTML = '';
    $('btnClearQueue').disabled = !wsOk || !liveQueue.length;
    liveQueue.forEach(function (it, idx) {
      var row = document.createElement('div');
      row.className = 'queue-item';
      var title = document.createElement('div');
      title.className = 'result-title';
      title.style.flex = '1';
      title.textContent = (idx + 1) + '. ' + songLabel(it);
      var remove = document.createElement('button');
      remove.className = 'btn small danger-outline';
      remove.textContent = 'Keluarkan';
      remove.title = 'Keluarkan dari antrean TV';
      remove.disabled = !wsOk;
      remove.onclick = function () { send({ type: 'queue_remove', videoId: it.videoId }); };
      row.appendChild(title);
      row.appendChild(remove);
      list.appendChild(row);
    });
  }

  // A reconnect can return the exact same queue but must unlock its controls.
  var playlistConnected = false;
  function renderPlaylist() {
    playlistConnected = wsOk;
    renderLiveQueue();
    var tab = $('tabPlaylist');
    if (tab) tab.classList.toggle('no-selection', !savedPlaylist.length);
    var submit = $('btnPlayPlaylist');
    if (submit) submit.disabled = !!pendingBatch || !savedPlaylist.length || !wsOk;
    var clear = $('btnDeleteSaved'); if (clear) clear.disabled = !!pendingBatch;
    var count = $('liveCount');
    if (count) count.textContent = liveQueue.length;
    var now = $('queueNow');
    if (now) now.textContent = lastState && lastState.current ? songLabel(lastState.current) : '';
    var list = $('queueList');
    $('queueCount').textContent = savedPlaylist.length;
    var tabCount = $('tabPlaylistCount');
    if (tabCount) {
      /* v2.4.1: angka tab = isi tab sebenarnya (Antrean TV +
         Pilihan, dedupe videoId), bukan Pilihan saja. */
      var ids = Object.create(null), total = 0;
      liveQueue.concat(savedPlaylist).forEach(function (it) {
        if (it && it.videoId && !ids[it.videoId]) { ids[it.videoId] = true; total++; }
      });
      tabCount.textContent = total || '';
    }
    list.innerHTML = '';
    if (!savedPlaylist.length) {
      var empty = document.createElement('div');
      empty.className = 'queue-empty';
      empty.textContent = 'Tambahkan lagu dari Cari atau Favorit.';
      list.appendChild(empty);
    } else {
      savedPlaylist.forEach(function (it, idx) {
        var row = document.createElement('div');
        row.className = 'queue-item';
        var img = document.createElement('img');
        img.src = it.thumb || '';
        img.alt = '';
        img.referrerPolicy = 'no-referrer';
        var t = document.createElement('div');
        t.className = 'result-title';
        t.textContent = (idx + 1) + '. ' + it.title;
        t.style.flex = '1';
        var rm = document.createElement('button');
        rm.className = 'queue-remove';
        rm.textContent = '✕';
        rm.title = 'Hapus dari Pilihan';
        rm.disabled = !!pendingBatch;
        rm.onclick = function (ev) {
          ev.stopPropagation();
          removeFromSavedPlaylist(it.videoId);
          renderPlaylist();
        };
        row.appendChild(img); row.appendChild(t); row.appendChild(favButton(it)); row.appendChild(rm);
        list.appendChild(row);
      });
    }
    setPlaylistStatus(pendingBatch ? (MODE === 'hp' ? 'Memasukkan ke antrean HP…' : 'Menunggu konfirmasi TV…') :
      !wsOk && savedPlaylist.length ? 'Pilihan tersimpan di HP. Sambungkan TV untuk mengirim.' : '');
  }

  /* ---------- Tab Download (unduhan MP4 di TV) ----------
     Daftar = file sumber "download" dari daftar lagu TV terakhir.
     Dibaca ulang tiap tab dibuka (get_state) dan tiap broadcast
     membawa daftar baru, jadi tetap benar walau HP sempat putus.
     Ketuk file = putar lokal di TV (transpose tetap jalan). */
  function renderDownloads() {
    var list = $('downloadList');
    if (!list) return;
    var items = phoneLocalSongs.filter(function (it) { return it.source === 'download'; });
    var c = $('tabDownloadCount'); if (c) c.textContent = items.length || '';
    var dc = $('downloadCount'); if (dc) dc.textContent = items.length;
    list.innerHTML = '';
    if (!items.length) {
      var empty = document.createElement('div');
      empty.className = 'queue-empty';
      empty.textContent = 'Belum ada unduhan. Ketuk ↓ di hasil pencarian untuk mengunduh video ke TV.';
      list.appendChild(empty);
      return;
    }
    items.forEach(function (it) {
      var row = document.createElement('div');
      row.className = 'queue-item';
      var wrap = document.createElement('div');
      wrap.style.flex = '1'; wrap.style.minWidth = '0';
      var t = document.createElement('div');
      t.className = 'result-title';
      t.textContent = it.title + (it.isVideo ? ' (video)' : '');
      var meta = document.createElement('div');
      meta.className = 'dl-size';
      meta.textContent = (it.size > 0 ? fmtSize(it.size) : '');
      wrap.appendChild(t); wrap.appendChild(meta);
      row.appendChild(wrap);
      /* Tombol hapus file dari TV. Dua ketuk: ketuk pertama bersiap
         (tombol berubah), ketuk kedua dalam 5 detik benar-benar
         menghapus. Daftar diperbarui lewat broadcast dari TV. */
      var del = document.createElement('button');
      del.className = 'result-del';
      del.textContent = 'Hapus';
      del.title = 'Hapus file dari TV';
      var delArmed = false, delTimer = null;
      del.onclick = function (ev) {
        ev.stopPropagation();
        if (!wsOk) { setSearchStatus('Belum terhubung ke TV. Sambungkan dulu (scan QR).'); return; }
        if (!delArmed) {
          delArmed = true;
          del.textContent = 'Yakin?';
          del.classList.add('armed');
          delTimer = setTimeout(function () {
            delArmed = false; del.textContent = 'Hapus'; del.classList.remove('armed');
          }, 5000);
          return;
        }
        if (delTimer) { clearTimeout(delTimer); delTimer = null; }
        delArmed = false;
        send({ type: 'delete_download', id: it.id });
        setSearchStatus('Menghapus: ' + it.title);
      };
      row.appendChild(del);
      row.onclick = function () {
        if (!wsOk) { setSearchStatus('Belum terhubung ke TV. Sambungkan dulu (scan QR).'); return; }
        send({ type: 'local_play', id: it.id });
        setSearchStatus('Memutar lokal: ' + it.title);
      };
      list.appendChild(row);
    });
  }

  /* Bar + teks progres unduhan di tab Download (live dari TV). */
  function updateDownloadTab() {
    var d = lastDownloadP || { state: 'idle' };
    var st = $('downloadStatus');
    var wrap = $('downloadProgress');
    var bar = $('downloadProgressBar');
    var txt = $('downloadProgressText');
    if (d.state === 'downloading') {
      if (wrap) wrap.classList.remove('hidden');
      var pct = (d.total > 0) ? Math.floor(d.downloaded * 100 / d.total) : 0;
      if (bar) bar.style.width = (d.total > 0 ? pct : 0) + '%';
      if (txt) txt.textContent = dlProgressText(d);
      if (st) st.textContent = 'Mengunduh ke TV: ' + (d.title || '') + ' · ' + dlProgressText(d);
    } else {
      if (wrap) wrap.classList.add('hidden');
      if (bar) bar.style.width = '0%';
      if (txt) txt.textContent = '';
      if (st) {
        if (d.state === 'done') st.textContent = 'Selesai diunduh: ' + (d.title || d.file || '') + dlDoneSizes(d) + ', sudah ada di daftar bawah.';
        else if (d.state === 'failed') st.textContent = 'Unduhan gagal: ' + (d.message || d.error || '') + ' Ketuk ↓ lagi buat mengulang.';
        else st.textContent = '';
      }
    }
  }

  /* Tombol ↓ di hasil pencarian mengikuti progres TV: yang sedang
     diunduh jadi … dan tidak bisa ditekan dua kali. */
  function updateDlButtons() {
    var d = lastDownloadP || { state: 'idle' };
    for (var vid in dlButtons) {
      var btn = dlButtons[vid];
      if (!btn) continue;
      if (d.videoId === vid && d.state === 'downloading') {
        btn.disabled = true; btn.textContent = '…';
      } else {
        btn.disabled = false; btn.textContent = '↓';
      }
    }
  }

  function songLabel(track) {
    return (track.singer ? track.singer + '  ·  ' : '') + track.title;
  }

  // Keep the local selection durable until the TV reports the songs it accepted.
  var pendingBatch = null;
  function confirmPlaylist(state) {
    if (!pendingBatch) return;
    var tracks = (state.queue || []).concat(state.current || []);
    var confirmed = pendingBatch.items.filter(function (it) {
      return tracks.some(function (t) {
        return t.videoId === it.videoId && (t.singer || '') === it.singer;
      });
    });
    if (state.batchId !== pendingBatch.id && confirmed.length !== pendingBatch.items.length) return;
    clearTimeout(pendingBatch.timer);
    var missed = pendingBatch.items.length - confirmed.length;
    pendingBatch = null;
    var accepted = Object.create(null);
    confirmed.forEach(function (it) { accepted[it.videoId] = true; });
    savedPlaylist = savedPlaylist.filter(function (it) { return !accepted[it.videoId]; });
    storeSavedPlaylist();
    setSearchStatus('');
    renderPlaylist();
    setPlaylistStatus(missed ? missed + ' lagu belum masuk. Periksa kapasitas dan duplikat.' :
      (MODE === 'hp' ? 'Masuk antrean HP: ' : 'TV menerima ') + confirmed.length + ' lagu.');
  }

  function playSavedPlaylist() {
    if (pendingBatch || !savedPlaylist.length) return;
    if (!wsOk) { setPlaylistStatus('Sambungkan HP ke TV untuk mengirim Pilihan.'); return; }
    var singer = String(($('singer') || {}).value || '').trim().slice(0, 30);
    var items = savedPlaylist.map(function (it) {
      return {videoId: it.videoId, title: it.title, thumb: it.thumb, singer: singer};
    });
    var id = Date.now().toString(36) + Math.random().toString(36).slice(2);
    if (!send({ type: 'playlist_play', items: items, batchId: id })) {
      setPlaylistStatus('Pilihan gagal dikirim. Periksa koneksi TV.');
      return;
    }
    pendingBatch = { id: id, items: items, timer: setTimeout(function () {
      pendingBatch = null;
      renderPlaylist();
      setPlaylistStatus('Belum ada konfirmasi TV. Periksa antrean sebelum mengirim ulang.');
    }, 15000) };
    if (MODE === 'hp') broadcast(); // konfirmasi lokal sesudah pendingBatch tercatat
    renderPlaylist();
  }

  /* v2.4.0 status 3 warna: 'on' hijau terhubung, 'wait' kuning
     menghubungkan/reconnect, 'off' merah putus/perlu scan.
     Boolean lama tetap diterima (true=on, false=off). */
  function setConn(state, text) {
    var st = state === true ? 'on' : state === false ? 'off' : state;
    var dot = $('connDot');
    if (dot) dot.className = 'conn-dot ' + st;
    var m = $('connMsg');
    if (m) m.textContent = text || (st === 'on' ? 'Terhubung ke TV'
      : st === 'wait' ? 'Menghubungkan ke TV…' : 'Tidak terhubung');
  }

  function setSearchStatus(t) { var el = $('searchStatus'); if (el) el.textContent = t || ''; }

  function fetchTimeout(url, ms) {
    // WebView Android 7 lama belum memiliki AbortController atau Promise.finally.
    var ctrl = window.AbortController ? new AbortController() : null;
    return new Promise(function (resolve, reject) {
      var timer = setTimeout(function () {
        if (ctrl) ctrl.abort();
        reject(new Error('timeout'));
      }, ms);
      fetch(url, ctrl ? { signal: ctrl.signal } : {}).then(function (r) {
        clearTimeout(timer); resolve(r);
      }, function (e) {
        clearTimeout(timer); reject(e);
      });
    });
  }

  /* Instance Invidious yang masih hidup (dicek 6 Nov 2026):
     - yt.chocolatemoo53.com (api=true, cors=true di registry resmi)
     - invidious.materialio.us (hasil JSON ok, tapi CORS-nya cuma
       mengizinkan origin sendiri -> dari HP langsung bakal gagal CORS,
       makanya pencarian utama lewat proxy server TV /api/search).
     Yang sudah MATI semua: vid.puffyan.us (timeout), inv.nadeko.net
     (API dimatikan, 403), yewtu.be (balikin HTML), piped.video +
     piped.adminforge.de (API mati). Piped sudah tidak dipakai. */
  var INVIDIOUS = ['https://yt.chocolatemoo53.com', 'https://invidious.materialio.us'];

  function pickThumb(thumbs) {
    if (!thumbs || !thumbs.length) return '';
    var best = thumbs[0];
    for (var i = 0; i < thumbs.length; i++) {
      var t = thumbs[i];
      var w = t.width || 0;
      if (w >= 200 && w <= 480) return t.url;
      if (w > (best.width || 0)) best = t;
    }
    return best.url || '';
  }

  function normInv(x) {
    return { videoId: x.videoId, title: x.title || '', channel: x.author || '',
             duration: x.lengthSeconds || 0, thumb: pickThumb(x.videoThumbnails) };
  }

  function showSearchResult(items) {
    if (items && items.length) {
      setSearchStatus(items.length + ' lagu ditemukan. Ketuk judul atau + untuk memilih.');
      renderResults(items);
      return true;
    }
    return false;
  }

  function loadSearchHistory() { try { return JSON.parse(localStorage.getItem('glng-search-hist') || '[]'); } catch (e) { return []; } }
  function saveSearchHistory(q) {
    var a = loadSearchHistory().filter(function (x) { return x !== q; });
    a.unshift(q); a = a.slice(0, 8);
    try { localStorage.setItem('glng-search-hist', JSON.stringify(a)); } catch (e) {}
  }
  function renderSearchHistory() {
    var box = $('searchHistory'); if (!box) return;
    box.innerHTML = '';
    loadSearchHistory().forEach(function (q) {
      var b = document.createElement('button'); b.className = 'hist-chip'; b.textContent = q;
      b.onclick = function () { $('searchInput').value = q; doSearch(); };
      box.appendChild(b);
    });
  }
  function doSearch() {
    var q = ($('searchInput').value || '').trim();
    if (!q) { setSearchStatus('Ketik judul lagu dulu.'); return; }
    if (!/karaoke/i.test(q)) q += ' karaoke';
    setSearchStatus('Mencari…');
    saveSearchHistory(q); renderSearchHistory();
    if ($('searchArt')) $('searchArt').classList.add('hidden');
    $('results').innerHTML = '<div class="skeleton"></div><div class="skeleton"></div><div class="skeleton"></div>';
    /* Jalur utama: proxy server TV (/api/search) — same-origin, bebas CORS,
       server yang fetch ke instance Invidious. Kalau proxy kosong/gagal,
       fallback ke fetch langsung dari HP (instance cadangan). */
    if (MODE === 'hp') {
      searchChain(q).then(showSearchResult).then(function (ok) {
        if (!ok) { $('results').innerHTML = ''; setSearchStatus('Lagu tidak ditemukan. Periksa internet atau coba kata lain.'); }
      });
      return;
    }
    fetchTimeout('/api/search?q=' + encodeURIComponent(q), 20000)
      .then(function (r) { if (!r.ok) throw new Error('http ' + r.status); return r.json(); })
      .then(function (d) {
        var arr = Array.isArray(d) ? d : [];
        var items = arr.filter(function (x) { return x.type === 'video' && x.videoId; }).map(normInv);
        if (showSearchResult(items)) return true;
        return searchChain(q).then(showSearchResult);
      })
      .catch(function () { return searchChain(q).then(showSearchResult); })
      .then(function (ok) {
        if (!ok) {
          $('results').innerHTML = '';
          setSearchStatus('Lagu tidak ditemukan. Periksa internet atau coba kata lain.');
        }
      });
  }

  function searchChain(q) {
    var chain = [];
    INVIDIOUS.forEach(function (base) {
      chain.push(function () {
        return fetchTimeout(base + '/api/v1/search?q=' + encodeURIComponent(q) + '&type=video', 8000)
          .then(function (r) { if (!r.ok) throw new Error('http ' + r.status); return r.json(); })
          .then(function (d) {
            var arr = Array.isArray(d) ? d : [];
            return arr.filter(function (x) { return x.type === 'video' && x.videoId; }).map(normInv);
          });
      });
    });
    var p = Promise.resolve(null);
    chain.forEach(function (fn) {
      p = p.then(function (found) {
        if (found && found.length) return found;
        return fn().catch(function () { return null; }).then(function (items) {
          return (items && items.length) ? items : null;
        });
      });
    });
    return p.then(function (items) { return items || []; });
  }

  function renderResults(items) {
    var box = $('results');
    var art = $('searchArt'); if (art) art.classList.toggle('hidden', !!items.length);
    box.innerHTML = '';
    dlButtons = {}; // tombol ↓ lama (hasil pencarian sebelumnya) dibuang
    items.slice(0, 20).forEach(function (it) {
      var row = document.createElement('div');
      row.className = 'result-item';
      var img = document.createElement('img');
      img.src = it.thumb || '';
      img.alt = '';
      img.referrerPolicy = 'no-referrer';
      var info = document.createElement('div');
      info.className = 'result-info';
      var t = document.createElement('div');
      t.className = 'result-title';
      t.textContent = it.title;
      var meta = document.createElement('div');
      meta.className = 'result-meta';
      meta.textContent = it.channel + (it.duration ? ' · ' + fmt(it.duration) : '');
      info.appendChild(t); info.appendChild(meta);
      var add = document.createElement('button');
      add.className = 'result-add';
      add.textContent = '+';
      add.title = 'Tambah ke Pilihan';
      add.onclick = function (ev) {
        ev.stopPropagation();
        setSearchStatus(addSong(it));
      };
      /* Tombol unduh: TV yang mengunduh video ini sebagai MP4 ke
         folder download-nya; HP cuma memerintah. */
      var dl = document.createElement('button');
      dl.className = 'result-dl';
      dl.textContent = '↓';
      dl.title = 'Unduh ke TV (MP4)';
      dlButtons[it.videoId] = dl;
      dl.onclick = function (ev) {
        ev.stopPropagation();
        if (!wsOk) { setSearchStatus('Belum terhubung ke TV. Sambungkan dulu (scan QR).'); return; }
        dl.disabled = true; dl.textContent = '…';
        send({ type: 'download', videoId: it.videoId, title: it.title });
        setSearchStatus('Mengunduh ke TV: ' + it.title);
        /* Unduhan yang dikirim tapi tidak pernah dikabari TV jangan
           menggantung: kalau 12 detik tidak ada kabar progres dari
           TV, beri tahu user dan jangan biarkan status lama. */
        if (pendingDlTimer) clearTimeout(pendingDlTimer);
        pendingDl = { videoId: it.videoId, title: it.title };
        pendingDlTimer = setTimeout(function () {
          pendingDlTimer = null;
          if (pendingDl && (!lastDownloadP || lastDownloadP.videoId !== pendingDl.videoId
              || lastDownloadP.state === 'idle')) {
            setSearchStatus('TV tidak merespon unduhan "' + pendingDl.title + '". Pastikan TV menyala dan tersambung, lalu ketuk ↓ lagi.');
            pendingDl = null;
          }
        }, 12000);
      };
      row.appendChild(img); row.appendChild(info); row.appendChild(favButton(it)); if (MODE !== 'hp') row.appendChild(dl); row.appendChild(add);
      row.onclick = function () { setSearchStatus(addSong(it)); };
      box.appendChild(row);
    });
  }

  function transportIcon(playing) {
    var button = $('btnPlayPause');
    var name = playing ? 'pause' : 'play';
    if (button.iconName === name) return;
    button.iconName = name;
    button.innerHTML = '<svg aria-hidden="true"><use xlink:href="#' + name + '"/></svg>';
    button.title = playing ? 'Jeda' : 'Putar';
  }

  function renderState(s) {
    /* Sinkron pilihan kualitas dari TV + tampilkan kualitas aktif
       jujur (yang benar-benar diputar player, bisa beda dari saran). */
    if (s && s.quality) {
      var qsEl = $('qualitySelect');
      if (qsEl && document.activeElement !== qsEl) qsEl.value = s.quality;
      var ql = $('qualityActive');
      if (ql) {
        var names = { medium: '360p', large: '480p', hd720: '720p', hd1080: '1080p', default: 'Auto', small: '240p', tiny: '144p' };
        ql.textContent = names[s.actualQuality] ? 'Aktif ' + names[s.actualQuality] : 'Diatur YouTube';
      }
    }
    var previous = lastState;
    lastState = s;
    /* Transpose: panel file lokal di HP ikut status dari TV */
    var loc = s.local || null;
    if (loc) {
      var vp = $('localSemiValP'); if (vp) vp.textContent = fmtSemi(loc.semitones);
      var stp = $('localStatusP');
      if (stp) stp.textContent = loc.playing
        ? 'Memutar di TV · nada ' + fmtSemi(loc.semitones) + (loc.isVideo ? ' · video' : '')
        : (loc.paused ? 'Dijeda di TV · nada ' + fmtSemi(loc.semitones) : 'Belum memutar · nada ' + fmtSemi(loc.semitones));
      /* Judul lagu lokal yang sedang diputar (bukan pilihan dropdown:
         pilihan itu tidak berpengaruh ke lagu yang dimainkan). */
      var nt = $('localNowTitleP');
      if (nt) nt.textContent = (loc.playing || loc.paused) ? (loc.title || '') : 'Belum ada lagu lokal yang diputar';
      /* Daftar lagu datang dari TV cuma kalau ada perubahan (scan
         ulang / ganti folder); pilihan user dipertahankan. */
      if (loc.songs && Array.isArray(loc.songs)) {
        phoneLocalSongs = loc.songs.slice();
        renderDownloads();
      }
      if (typeof loc.folder === 'string') {
        var fi = $('localFolderInfoP');
        if (fi) fi.textContent = loc.folder ? ('Folder: ' + loc.folder) : 'Folder bawaan aplikasi';
      }
      /* Progres unduhan dari TV (live): tab Download + tombol ↓. */
      if (loc.download) {
        lastDownloadP = loc.download;
        updateDownloadTab();
        updateDlButtons();
        /* Kabar unduhan juga tampil di tab Cari (tempat tombol ↓
           ditekan): status di sana tadi cuma tebakan optimis, jadi
           kalau kabar asli datang, ganti dengan yang benar — progres
           live, selesai, atau gagal beserta alasannya. */
        if (pendingDl && loc.download.videoId === pendingDl.videoId) {
          if (pendingDlTimer) { clearTimeout(pendingDlTimer); pendingDlTimer = null; }
          if (loc.download.state === 'downloading') {
            setSearchStatus('Mengunduh ke TV: ' + (loc.download.title || pendingDl.title) + ' · ' + dlProgressText(loc.download));
          } else if (loc.download.state === 'done') {
            setSearchStatus('Selesai diunduh: ' + (loc.download.title || pendingDl.title) + ', ada di tab Download.');
            pendingDl = null;
          } else if (loc.download.state === 'failed') {
            setSearchStatus('Unduhan gagal: ' + (loc.download.message || loc.download.error || '') + ' Ketuk ↓ lagi buat mengulang.');
            pendingDl = null;
          }
        }
      }
    }
    /* Kartu kontrol tampil buat stream maupun lagu download, isinya
       sama: judul, bilah progres + waktu, play/pause, next/prev,
       replay, volume. */
    var card = $('npCard');
    var locActive = loc && (loc.playing || loc.paused);
    var status = locActive ? (loc.paused ? 'Dijeda' : 'Sedang diputar') :
      s.videoFailed ? 'Pemutaran tertunda' : s.buffering ? 'Memuat video' : s.playing ? 'Sedang diputar' : 'Dijeda';
    var playbackLabel = $('playbackLabel');
    if (playbackLabel) playbackLabel.textContent = status;
    var queueLabel = $('queueLabel');
    if (queueLabel) queueLabel.textContent = s.current ? status : '';
    if (s.current || locActive) {
      card.classList.remove('hidden');
      if (locActive) {
        $('npTitle').textContent = (loc.title || '') + (loc.paused ? ' (dijeda)' : '');
        var lp2 = loc.position || 0, ld2 = loc.duration || 0;
        $('npBar').style.width = (ld2 > 0 ? Math.min(100, (lp2 / ld2) * 100) : 0) + '%';
        $('npTime').textContent = fmt(lp2) + ' / ' + fmt(ld2);
        transportIcon(loc.playing);
      } else {
        $('npTitle').textContent = songLabel(s.current) + (s.videoFailed ? ' · Tekan putar untuk mencoba lagi' : '');
        $('npBar').style.width = (s.duration > 0 ? Math.min(100, (s.position / s.duration) * 100) : 0) + '%';
        $('npTime').textContent = fmt(s.position) + ' / ' + fmt(s.duration);
        transportIcon(s.playing);
      }
      /* jangan rebut slider saat user lagi geser: broadcast tiap detik
         sempat bikin jempol balik ke nilai lama, volume jadi susah diatur */
      if (typeof s.volume === 'number' && !volDragging) {
        $('volSlider').value = s.volume;
        $('volVal').textContent = s.volume;
      }
    } else {
      card.classList.add('hidden');
      transportIcon(false);
    }
    if (s.current && s.current.videoId && s.playing && !s.buffering && !s.videoFailed) recordHistory(s.current);
    updateFavNow();
    var q = s.queue || [];
    var changed = !previous || playlistConnected !== wsOk
      || (previous.current || {}).videoId !== (s.current || {}).videoId
      || (previous.current || {}).singer !== (s.current || {}).singer
      || (previous.current || {}).title !== (s.current || {}).title
      || liveQueue.length !== q.length || q.some(function (it, i) {
        return liveQueue[i].videoId !== it.videoId || liveQueue[i].title !== it.title || liveQueue[i].singer !== it.singer;
      });
    liveQueue = q;
    if (changed) renderPlaylist();
    confirmPlaylist(s);
  }

  /* v2.0.5 splash + onboarding/pilih peran (sekali, HP saja) */
  function initSplashOnboard() {
    var sp = $('splash');
    /* v2.4.0: di TV splash dipegang native sejak frame pertama.
       Splash web di sini bikin urutan terbalik (pairing raksasa
       dulu, splash belakangan) seperti video pengguna. */
    if (MODE === 'tv') { if (sp) sp.remove(); return; }
    setTimeout(function () { if (sp) { sp.classList.add('gone'); setTimeout(function(){ sp.remove(); }, 500); } }, 1100);
    if (MODE !== 'phone' || CODE || nativeBridge()) return; // pairing dulu, onboarding jangan menutupi status koneksi
    var seen = false;
    try { seen = localStorage.getItem('glng-onboard-v205') === '1'; } catch (e) {}
    if (seen) return;
    var pages = [
      '<b>Satu jaringan</b><br>Hubungkan HP dan TV ke Wi-Fi yang sama.',
      '<b>Pilih lagu</b><br>Ketuk judul atau + untuk menyimpan lagu di Pilihan.',
      '<b>Giliranmu</b><br>Isi nama penyanyi, lalu ketuk Kirim &amp; Putar.'
    ];
    var i = 0, modal = $('onboardModal'), body = $('onboardBody'), dots = $('onboardDots'), next = $('btnOnboardNext');
    function render() {
      body.innerHTML = pages[i];
      dots.innerHTML = pages.map(function (_, k) { return '<i class="' + (k === i ? 'on' : '') + '"></i>'; }).join('');
      next.textContent = i === pages.length - 1 ? 'Mulai karaoke' : 'Lanjut';
    }
    function done() { try { localStorage.setItem('glng-onboard-v205', '1'); } catch (e) {} modal.classList.add('hidden'); }
    next.onclick = function () { if (i < pages.length - 1) { i++; render(); } else done(); };
    $('btnOnboardSkip').onclick = done;
    render(); modal.classList.remove('hidden');
  }
  /* Overlay TV menghilang setelah 3,5 detik. */
  var overlayTimer = null;
  function pokeOverlay() {
    var ps = $('playerScreen'); if (!ps) return;
    ps.classList.remove('overlay-hidden');
    if (overlayTimer) clearTimeout(overlayTimer);
    overlayTimer = setTimeout(function () { ps.classList.add('overlay-hidden'); }, 3500);
  }
  function initPhone() {
    $('phoneView').classList.remove('hidden');
    initSplashOnboard();
    initTheme(); // tema Sistem/Gelap/Terang (v1.3.8)
    if (MODE === 'hp') {
      wsOk = true;
      setConn('on', 'Mode HP · karaoke tanpa TV');
      var dc = $('btnDisconnect'); dc.textContent = 'Ganti mode'; dc.classList.remove('hidden');
      var lqt = $('liveQueueTitle'); if (lqt) lqt.textContent = 'Antrean HP';
      var pb = $('btnPlayPlaylist'); if (pb) pb.textContent = 'Putar di HP';
      var sat = $('searchArtText'); if (sat) sat.textContent = 'Ketuk judul atau + untuk menyimpan lagu di Pilihan, lalu Putar di HP. Video tampil di layar ini.';
      var hr = $('hpRetry'); if (hr) hr.onclick = retryVideo;
      var hs = $('hpSkip'); if (hs) hs.onclick = playNext;
      loadYTApi();
      setInterval(function () {
        if (player && playerReady && playing) {
          try { position = player.getCurrentTime() || 0; duration = player.getDuration() || 0; } catch (e) {}
          broadcast();
        }
      }, 1000);
    } else setConn('wait', 'Menghubungkan ke TV…');
    /* v1.4.4: tiga tab. Cari = pencarian + kontrol lagu. Playlist =
       antrean tersimpan di HP. Download = unduhan MP4 di TV (daftar
       dibaca dari folder download TV, bukan dari ingatan HP). */
    var tabCari = $('tabCari'), tabPlaylist = $('tabPlaylist'), tabDownload = $('tabDownload'), tabFavorit = $('tabFavorit');
    var tabBtnCari = $('tabBtnCari'), tabBtnPlaylist = $('tabBtnPlaylist'), tabBtnDownload = $('tabBtnDownload'), tabBtnFavorit = $('tabBtnFavorit');
    function showTab(name) {
      $('phoneView').scrollTop = 0;
      if (tabCari) tabCari.classList.toggle('hidden', name !== 'cari');
      if (tabPlaylist) tabPlaylist.classList.toggle('hidden', name !== 'playlist');
      if (tabDownload) tabDownload.classList.toggle('hidden', name !== 'download');
      if (tabFavorit) tabFavorit.classList.toggle('hidden', name !== 'favorit');
      if (tabBtnCari) tabBtnCari.classList.toggle('active', name === 'cari');
      if (tabBtnPlaylist) tabBtnPlaylist.classList.toggle('active', name === 'playlist');
      if (tabBtnDownload) tabBtnDownload.classList.toggle('active', name === 'download');
      if (tabBtnFavorit) tabBtnFavorit.classList.toggle('active', name === 'favorit');
      if (name === 'download') {
        /* Buka tab Download = baca ulang daftar dari TV (bukan
           ingatan HP): unduhan yang sudah selesai tetap muncul
           walau HP sempat putus. */
        if (wsOk) send({ type: 'get_state' });
        renderDownloads();
        updateDownloadTab();
      }
    }
    if (tabBtnCari) tabBtnCari.onclick = function () { showTab('cari'); };
    if (tabBtnPlaylist) tabBtnPlaylist.onclick = function () { showTab('playlist'); };
    if (tabBtnDownload) tabBtnDownload.onclick = function () { showTab('download'); };
    if (tabBtnFavorit) tabBtnFavorit.onclick = function () { renderFavHist(); showTab('favorit'); };
    loadSavedPlaylist(); loadFavHist(); renderSearchHistory();
    if (MODE === 'hp') { restorePlayback(); broadcast(); }
    renderPlaylist(); renderFavHist();
    var bf=$('btnFavNow'); if(bf) bf.onclick=function(){ if(lastState&&lastState.current) toggleFav(lastState.current); };
    var bh=$('btnClearHistory'); if(bh) bh.onclick=function(){ playHistory=[]; lastHistId=''; storeFavHist(); renderFavHist(); };
    $('btnDisconnect').onclick = disconnectTv;
    if (MODE !== 'hp') $('btnDisconnect').classList.add('hidden');
    $('btnReconnect').onclick = function () {
      if (ws) return;
      manualDisconnect = false;
      authFailed = false;
      setConn('wait', 'Menghubungkan ulang…');
      connectWithWsPort();
    };
    var abp = $('btnAboutPhone'); if (abp) abp.onclick = openAbout;
    var exp = $('btnExitPhone'); if (exp) exp.onclick = exitApp;
    checkForUpdate(false); // cek update tiap aplikasi dibuka
    $('searchBtn').onclick = doSearch;
    $('searchInput').addEventListener('keydown', function (e) { if (e.key === 'Enter') doSearch(); });
    $('btnPlayPause').onclick = function () {
      if (!lastState) return;
      var lc = lastState.local;
      if (lc && lc.playing) { send({ type: 'pause' }); return; }
      if (lc && lc.paused) { send({ type: 'resume' }); return; }
      if (!lastState.current) return;
      send({ type: lastState.playing ? 'pause' : 'resume' });
    };
    /* Transpose file lokal: panel di HP kirim perintah nada ke TV.
       Tidak ada lagi tombol Putar/Stop di sini: lagu lokal diputar
       dari tab Download (ketuk file), nadanya diatur dari kartu ini. */
    var ldp = $('btnLocalDownP'); if (ldp) ldp.onclick = function () { send({ type: 'transpose_delta', delta: -1 }); };
    var lup2 = $('btnLocalUpP'); if (lup2) lup2.onclick = function () { send({ type: 'transpose_delta', delta: 1 }); };
    var lrp = $('btnLocalResetP'); if (lrp) lrp.onclick = function () { send({ type: 'transpose', value: 0 }); };
    $('btnNext').onclick = function () { send({ type: 'next' }); };
    $('btnPrev').onclick = function () { send({ type: 'prev' }); };
    $('btnReplay').onclick = function () { send({ type: 'replay' }); };
    function askClear(title, detail, onClear) {
      var modal = $('confirmModal');
      $('confirmTitle').textContent = title;
      $('confirmDetail').textContent = detail;
      modal.classList.remove('hidden');
      $('btnCancel').onclick = function () { modal.classList.add('hidden'); };
      $('btnConfirm').onclick = function () {
        modal.classList.add('hidden');
        onClear();
      };
      if ($('btnCancel').focus) $('btnCancel').focus();
    }
    $('btnClearQueue').onclick = function () {
      if (wsOk) askClear(MODE === 'hp' ? 'Kosongkan antrean HP?' : 'Kosongkan antrean TV?', 'Lagu yang sedang diputar akan tetap berjalan.',
        function () { send({ type: 'queue_clear' }); });
    };
    /* v1.4.1: tombol Putar playlist + hapus simpanan. */
    var playBtn = $('btnPlayPlaylist');
    if (playBtn) playBtn.onclick = playSavedPlaylist;
    var delBtn = $('btnDeleteSaved');
    if (delBtn) delBtn.onclick = function () {
      if (!savedPlaylist.length || pendingBatch) return;
      askClear('Hapus Pilihan?', MODE === 'hp' ? 'Antrean HP tidak berubah.' : 'Antrean TV tidak berubah.', function () {
        clearSavedPlaylist();
        renderPlaylist();
      });
    };
    /* ketuk bilah progres = loncat (seek) ke bagian lagu itu */
    $('npProgress').addEventListener('click', function (ev) {
      if (!lastState) return;
      var dur = 0;
      var lc = lastState.local;
      if (lc && (lc.playing || lc.paused) && lc.duration) dur = lc.duration;
      else if (lastState.current && lastState.duration) dur = lastState.duration;
      if (!dur) return;
      var r = this.getBoundingClientRect();
      var frac = (ev.clientX - r.left) / r.width;
      frac = Math.max(0, Math.min(1, frac));
      var sec = Math.floor(frac * dur);
      send({ type: 'seek', value: sec });
      setSearchStatus('Loncat ke ' + fmt(sec) + '.');
    });
    /* Anti-lag: pilihan kualitas disimpan di HP dan dikirim ke TV. */
    var qs = $('qualitySelect');
    if (qs) {
      qs.value = 'adaptive';
      qs.addEventListener('change', function () {
        send({ type: 'set_quality', value: qs.value });
        setSearchStatus('Kualitas video: ' + qs.options[qs.selectedIndex].text + '.');
      });
    }
    /* volume: kirim langsung tiap geseran (tanpa debounce), dan tandai
       saat jempol nempel di slider supaya broadcast tidak merebutnya */
    var vol = $('volSlider');
    vol.addEventListener('pointerdown', function () { volDragging = true; });
    vol.addEventListener('pointerup', function () { volDragging = false; });
    vol.addEventListener('pointercancel', function () { volDragging = false; });
    vol.addEventListener('change', function () { volDragging = false; });
    vol.addEventListener('input', function () {
      var v = parseInt(this.value, 10);
      $('volVal').textContent = v;
      send({ type: 'volume', value: v });
    });
  }

  function rescanQr() {
    manualDisconnect = true;
    clearTimeout(retryTimer);
    if (ws) ws.close();
    if (window.Android && window.Android.rescan) { window.Android.rescan(); }
    else setConn(false, 'Scan QR pairing di TV untuk membuka koneksi baru.');
  }
  window.rescanQr = rescanQr;

  /* Keluar dari aplikasi TV: panggil bridge Android di MainActivity,
     yang mematikan service server lalu menutup activity. */
  function exitApp() {
    if (window.Android && window.Android.exitApp) { window.Android.exitApp(); }
  }
  window.exitApp = exitApp;

  /* ---------- Update di dalam aplikasi (v1.2.0, progress + Pasang otomatis v1.3.2) ---------- */
  /* version.json di repo adalah sumber versi terbaru. Aplikasi cek tiap
     dibuka; kalau ada yang baru, muncul dialog Update. Tombol Update
     download APK lewat DownloadManager, halaman web memantau progress
     tiap 500 ms (bar + persen di dialog), dan begitu download selesai
     installer sistem langsung dibuka otomatis. Tombol Pasang tetap ada
     sebagai cadangan kalau installer gagal kebuka sendiri. */
  var UPDATE_URL = 'https://raw.githubusercontent.com/galangbaelah/karaoke-glng/main/version.json';
  var pendingUpdate = null; // {version, code, url, notes} kalau ada update baru
  var updatePoll = null;      // interval pantau progress download
  var updateFinished = false; // sudah terminal (done/failed) untuk download ini
  var updateAutoFired = false; // installUpdate() otomatis sudah dipanggil

  function installedCode() {
    try {
      if (window.Android && window.Android.getVersionCode) return window.Android.getVersionCode() | 0;
    } catch (e) {}
    return 0;
  }

  function installedName() {
    try {
      if (window.Android && window.Android.getVersionName) {
        var v = window.Android.getVersionName();
        if (v) return v;
      }
    } catch (e) {}
    return APP_VERSION;
  }

  /* manual=true = dari tombol "Cek update" di About (tampilkan status).
     Diam kalau offline / tidak ada bridge / sudah versi terbaru. */
  function checkForUpdate(manual) {
    if (!window.Android || !window.Android.getVersionCode) return;
    var installed = installedCode();
    if (!installed) return;
    var statusEl = $('updateCheckStatus');
    function setStatus(t) { if (statusEl) statusEl.textContent = t || ''; }
    if (manual) setStatus('Mengecek update…');
    fetchTimeout(UPDATE_URL + '?t=' + Date.now(), 8000)
      .then(function (r) { if (!r.ok) throw new Error('http ' + r.status); return r.json(); })
      .then(function (d) {
        var code = parseInt(d.code, 10) || 0;
        if (code > installed) {
          pendingUpdate = {
            version: d.version || ('v' + code),
            code: code,
            url: MODE === 'tv' ? (d.tv || '') : (d.remote || ''),
            notes: d.notes || ''
          };
          if (!pendingUpdate.url) { if (manual) setStatus('Link update tidak tersedia.'); return; }
          var dismissed = null;
          try { dismissed = window.localStorage.getItem('karaokeUpdateDismissed'); } catch (e) {}
          if (manual || String(code) !== dismissed) openUpdateModal();
        } else {
          if (manual) setStatus('Sudah versi terbaru (' + installedName() + ').');
        }
      })
      .catch(function () {
        if (manual) setStatus('Tidak bisa cek update, cek internet lalu coba lagi.');
      });
  }


  function openUpdateModal() {
    var m = $('updateModal'); if (!m || !pendingUpdate) return;
    var am = $('aboutModal'); if (am) am.classList.add('hidden');
    $('updateTitle').textContent = 'Update tersedia';
    $('updateVersion').textContent = 'Versi ' + pendingUpdate.version + ' (yang terinstall ' + installedName() + ')';
    var n = $('updateNotes');
    n.textContent = pendingUpdate.notes || '';
    n.classList.toggle('hidden', !pendingUpdate.notes);
    if (!updatePoll) { // jangan reset kalau download sedang jalan
      $('updateStatus').textContent = '';
      hideUpdateProgress();
      setUpdateButton('update');
    }
    m.classList.remove('hidden');
    var b = $('btnUpdateNow'); if (b) b.focus(); // fokus ke Update (penting buat D-pad TV)
  }

  function closeUpdateModal(dismiss) {
    var m = $('updateModal'); if (m) m.classList.add('hidden');
    if (dismiss && pendingUpdate) {
      try { window.localStorage.setItem('karaokeUpdateDismissed', String(pendingUpdate.code)); } catch (e) {}
    }
  }

  function setUpdateProgress(pct, label) {
    var wrap = $('updateProgress'); if (!wrap) return;
    wrap.classList.remove('hidden');
    var bar = $('updateProgressBar');
    if (bar) bar.style.width = Math.max(0, Math.min(100, pct)) + '%';
    var t = $('updateProgressText'); if (t) t.textContent = label || '';
  }

  function hideUpdateProgress() {
    var wrap = $('updateProgress'); if (wrap) wrap.classList.add('hidden');
  }

  /* mode: 'update' | 'downloading' | 'install' | 'retry' */
  function setUpdateButton(mode) {
    var b = $('btnUpdateNow'); if (!b) return;
    if (mode === 'downloading') { b.textContent = 'Mengunduh…'; b.disabled = true; }
    else if (mode === 'install') { b.textContent = 'Pasang sekarang'; b.disabled = false; b.onclick = installUpdateNow; }
    else if (mode === 'retry') { b.textContent = 'Coba lagi'; b.disabled = false; b.onclick = doUpdate; }
    else { b.textContent = 'Update sekarang'; b.disabled = false; b.onclick = doUpdate; }
  }

  /* Tombol Pasang cadangan: buka lagi installer untuk APK yang sudah selesai di-download. */
  function installUpdateNow() {
    if (!window.Android || !window.Android.installUpdate) return;
    var ok = false;
    try { ok = !!window.Android.installUpdate(true); } catch (e) {}
    var st = $('updateStatus');
    if (st) st.textContent = ok ? 'Installer dibuka, ketuk Pasang.'
      : 'Installer tidak bisa dibuka. Coba lagi, atau pasang dari notifikasi download.';
  }

  function stopUpdatePoll() {
    if (updatePoll) { clearInterval(updatePoll); updatePoll = null; }
  }

  /* Download selesai: buka installer otomatis sekali, tombol Pasang tetap
     ada sebagai cadangan. Dipanggil polling dan callback native. */
  function onUpdateDone() {
    if (updateFinished) return;
    updateFinished = true;
    stopUpdatePoll();
    setUpdateProgress(100, 'Download selesai');
    setUpdateButton('install');
    var st = $('updateStatus');
    if (!updateAutoFired) {
      updateAutoFired = true;
      var ok = false;
      try { ok = !!(window.Android && window.Android.installUpdate && window.Android.installUpdate(false)); } catch (e) {}
      if (st) st.textContent = ok ? 'Download selesai. Installer dibuka, ketuk Pasang.'
        : 'Download selesai, tapi installer tidak terbuka otomatis. Ketuk Pasang sekarang.';
    } else if (st) {
      st.textContent = 'Download selesai. Installer dibuka, ketuk Pasang.';
    }
  }

  function onUpdateFailed() {
    if (updateFinished) return;
    updateFinished = true;
    stopUpdatePoll();
    var st = $('updateStatus');
    if (st) st.textContent = 'Download gagal. Cek internet lalu coba lagi.';
    setUpdateButton('retry');
  }

  function pollUpdateProgress() {
    if (!window.Android || !window.Android.getUpdateProgress) { stopUpdatePoll(); return; }
    var p = null;
    try { p = JSON.parse(window.Android.getUpdateProgress()); } catch (e) { return; }
    if (!p) return;
    if (p.state === 'done') { onUpdateDone(); return; }
    if (p.state === 'failed') { onUpdateFailed(); return; }
    if (p.state === 'downloading') {
      var pct = (p.total > 0) ? Math.floor(p.downloaded * 100 / p.total) : 0;
      setUpdateProgress(pct, p.total > 0 ? ('Mengunduh… ' + pct + '%') : 'Mengunduh…');
      var st = $('updateStatus');
      if (st) st.textContent = 'Mengunduh update…';
    }
  }

  /* Dipanggil native (cadangan polling) saat download selesai / gagal /
     installer gagal dibuka. */
  window.__updateState = function (state) {
    if (state === 'done' || state === 'installed') onUpdateDone();
    else if (state === 'failed') onUpdateFailed();
    else if (state === 'installFailed') {
      if (updateFinished) return;
      updateFinished = true;
      stopUpdatePoll();
      setUpdateProgress(100, 'Download selesai');
      setUpdateButton('install');
      var st = $('updateStatus');
      if (st) st.textContent = 'Download selesai, tapi installer tidak terbuka otomatis. Ketuk Pasang sekarang.';
    }
  };

  function doUpdate() {
    if (!pendingUpdate || !pendingUpdate.url) return;
    var st = $('updateStatus');
    if (window.Android && window.Android.canInstallUnknown && !window.Android.canInstallUnknown()) {
      if (st) st.textContent = 'Izinkan dulu install dari sumber tak dikenal, lalu ketuk Update lagi.';
      if (window.Android.openInstallSettings) window.Android.openInstallSettings();
      return;
    }
    if (window.Android && window.Android.startUpdate) {
      updateFinished = false;
      updateAutoFired = false;
      window.Android.startUpdate(pendingUpdate.url);
      setUpdateButton('downloading');
      setUpdateProgress(0, 'Mengunduh…');
      if (st) st.textContent = 'Mengunduh update…';
      stopUpdatePoll();
      if (window.Android.getUpdateProgress) {
        updatePoll = setInterval(pollUpdateProgress, 500);
      }
    }
  }
  window.checkForUpdate = checkForUpdate;

  /* ---------- About (TV + HP) ---------- */
  function openAbout() {
    var m = $('aboutModal'); if (!m) return;
    $('aboutTitle').textContent = MODE === 'tv' ? 'Karaoke GLNG TV' : MODE === 'hp' ? 'Karaoke GLNG HP' : 'Karaoke GLNG Remote';
    $('aboutVersion').textContent = 'Versi ' + installedName();
    var s = $('updateCheckStatus'); if (s) s.textContent = '';
    m.classList.remove('hidden');
    var c = $('btnAboutClose'); if (c) c.focus(); // fokus ke Tutup (penting buat D-pad TV)
  }
  function closeAbout() {
    var m = $('aboutModal'); if (m) m.classList.add('hidden');
  }
  window.openAbout = openAbout;
  window.closeAbout = closeAbout;

  /* ---------- dispatch ---------- */
  function onMsg(msg) {
    if (MODE === 'tv') {
      if (msg.type === 'state' || msg.type === 'hello') return; // dari TV sendiri / server
      if (msg.type === 'peer_joined') {
        hadPhone = true; cancelPeerLeftGrace(); showPhoneConnected(true);
        /* HP terhubung = layar karaoke, bukan QR, walau belum ada lagu. */
        if (!current && !localPlaying) showTvIdle();
        return;
      }
      if (msg.type === 'peer_left') { hadPhone = false; peerLeftGrace(); observeSession(msg.epoch); return; }
      tvCommand(msg);
    } else {
      if (msg.type === 'state') renderState(msg);
      else if (msg.type === 'pong') { lastPongAt = Date.now(); }
    }
  }

  // Android Back first dismisses the frontmost dialog, preserving the room.
  window.dismissDialog = function () {
    var dialogs = ['updateModal','confirmModal','themeModal','aboutModal','localModal','onboardModal'];
    var buttons = ['btnUpdateLater','btnCancel','btnThemeClose','btnAboutClose','btnLocalClose','btnOnboardSkip'];
    for (var i = 0; i < dialogs.length; i++) {
      var modal = $(dialogs[i]);
      if (modal && !modal.classList.contains('hidden')) {
        $(buttons[i]).click();
        return true;
      }
    }
    return false;
  };
  document.addEventListener('keydown', function (e) {
    if (e.key === 'Escape' && window.dismissDialog()) e.preventDefault();
  });
  if (MODE === 'tv') initTv(); else initPhone();
  /* tombol Tutup + ketuk area gelap di luar kartu = tutup dialog About */
  var bc = $('btnAboutClose'); if (bc) bc.onclick = closeAbout;
  var am = $('aboutModal');
  if (am) am.addEventListener('click', function (e) { if (e.target === am) closeAbout(); });
  var cu = $('btnCheckUpdate'); if (cu) cu.onclick = function () { checkForUpdate(true); };
  /* dialog Update: tombol Update / Nanti + ketuk area gelap = Nanti */
  var un = $('btnUpdateNow'); if (un) un.onclick = doUpdate;
  var ul = $('btnUpdateLater'); if (ul) ul.onclick = function () { closeUpdateModal(true); };
  var um = $('updateModal');
  if (um) um.addEventListener('click', function (e) { if (e.target === um) closeUpdateModal(true); });
  /* v2.2.1: layar HP menyala lagi / WiFi pulih = langsung sambung
     ulang atau sync, jangan tunggu timer reconnect. */
  if (document.addEventListener) document.addEventListener('visibilitychange', function () {
    if (MODE === 'hp' || document.visibilityState !== 'visible' || manualDisconnect) return;
    if (!ws || ws.readyState !== 1) { authFailed = false; authFailCount = 0; connectWithWsPort(); }
    else if (MODE === 'phone') { send({ type: 'sync' }); send({ type: 'ping' }); }
  });
  if (window.addEventListener) window.addEventListener('online', function () {
    if (MODE !== 'hp' && !manualDisconnect && (!ws || ws.readyState !== 1)) {
      authFailed = false; authFailCount = 0; connectWithWsPort();
    }
  });
  if (MODE !== 'hp') connectWithWsPort();
})();
