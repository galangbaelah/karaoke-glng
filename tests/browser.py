"""Uji aset APK, server produksi dan dua WebSocket. Bridge, pencarian dan player disimulasikan."""
import os
import shutil
import subprocess
from pathlib import Path
from playwright.sync_api import sync_playwright

INIT = """
window.loads = 0;
window.stops = 0;
window.hints = [];
window.batches = 0;
window.WebSocket = class extends WebSocket {
  constructor(...args) {
    super(...args);
    window.sock = this;
    this.addEventListener('message', e => {
      const data = JSON.parse(e.data);
      if (data.type === 'state') window.stateTV = data;
      if (data.type === 'playlist_play') window.batches++;
    });
  }
};
window.Android = {
  getVersionCode: () => 260,
  localList: () => JSON.stringify([{source:"download", id:'local-1',
    title:"Latihan vokal", size:21387546, isVideo:true}]),
  localPlay: () => true,
  savePlayback: value => sessionStorage.setItem("playback",value),
  readPlayback: () => sessionStorage.getItem("playback"),
  onPageReady: () => window.ready = true
};
window.YT = {
  PlayerState: {ENDED: 0, PLAYING: 1, PAUSED: 2, BUFFERING: 3},
  Player: class {
    constructor(id, opts) {
      window.playerTest = this;
      window.loads++;
      this.events = opts.events;
      document.getElementById(id).style.background = '#0d1729';
      setTimeout(() => this.events.onReady({target: this}), 20);
    }
    setVolume() {}
    setPlaybackQuality(v) { window.hints.push(v); }
    getPlaybackQuality() { return 'hd720'; }
    emit(data) { this.events.onStateChange({target:this, data}); }
    playVideo() { this.emit(1); }
    pauseVideo() { this.emit(2); }
    stopVideo() { window.stops++; }
    loadVideoById(v) { window.loads++; this.playVideo(); }
    getCurrentTime() { return 21; }
    getDuration() { return 245; }
  }
};
"""
TITLES = ["Senja di Kota", "Kembali Pulang", "Langit Utara", "Judul panjang " * 8]
BASELINE = os.getenv("BASELINE") == "1"
DEST = Path(os.getenv("SHOTS", "build/screens")) / ("sebelum" if BASELINE else "sesudah")
DEST.mkdir(parents=True, exist_ok=True)


def cover(route):
    n = int(route.request.url[-1])
    color = ["#277763", "#934747", "#346195", "#6b568a"][n]
    route.fulfill(content_type="image/svg+xml", body=f"""
    <svg xmlns="http://www.w3.org/2000/svg" width="160" height="90">
      <rect width="160" height="90" fill="{color}"/>
      <circle cx="{50+20*n}" cy="45" r="31" fill="#ffe8bd"/>
      <path d="M0 56L41 40L92 62L132 43L160 52V90H0" fill="#12273c"/>
      <path d="M0 70L60 53L110 75L160 64V90H0" fill="#06152b"/>
    </svg>""")


def snap(page, name):
    page.evaluate("document.fonts.ready")
    page.wait_for_timeout(250)
    page.screenshot(path=DEST / (name + ".png"), animations="disabled")
    if not BASELINE:
        assert not page.evaluate("""() => [...document.querySelectorAll(
            'main,.stage,nav,.modal article,.panel,.result-item,.queue-item')].some(
                el => el.clientWidth && el.scrollWidth > el.clientWidth + 1)"""), name


def run(browser, server):
    port = int(server.stdout.readline())
    assert port == 18080
    base = f"http://127.0.0.1:{port}/"
    errors = []
    ctx = browser.new_context(color_scheme="dark", reduced_motion="reduce")
    ctx.set_default_timeout(15000)
    ctx.add_init_script(INIT)
    ctx.route("**/*", lambda r: r.continue_() if r.request.url.startswith(base) else r.abort())
    ctx.route("**/cover/*", cover)
    ctx.route("**/api/search?*", lambda r: r.fulfill(json=[
        dict(type="video", videoId=x, title=TITLES[i], author="Studio GLNG", lengthSeconds=245,
             videoThumbnails=[dict(width=320, url=base + "cover/" + str(i))])
        for i, x in enumerate("ABCD")]))
    tv, hp = ctx.new_page(), ctx.new_page()
    for page in (tv, hp):
        page.on("pageerror", lambda error: errors.append(str(error)))
    tv.set_viewport_size({"width":1280, "height":720})
    hp.set_viewport_size({"width":360, "height":640})
    tv.goto(base + "?mode=tv")
    tv.wait_for_function("window.ready && qrImg.naturalWidth > 0")
    snap(tv, "web-tv-qr")
    tv.click("#btnAboutWait")
    snap(tv, "web-tv-tentang")
    tv.click("#btnAboutClose")
    tv.click("#btnLocalWait")
    snap(tv, "web-tv-lokal")
    tv.click("#btnLocalClose")
    hp.goto(base + "?mode=phone&code=123456")
    hp.wait_for_selector("#btnDisconnect")
    hp.wait_for_selector("#splash", state="detached")
    assert not hp.query_selector("#btnMic")
    tv.wait_for_selector("#idleScreen")
    snap(tv, "web-tv-idle")
    snap(hp, "web-hp-cari")
    print("PASS pairing, QR, about, file lokal, idle, tanpa mic")
    hp.click("#btnTheme")
    snap(hp, "web-hp-tema")
    hp.click("#btnThemeClose")
    if not BASELINE:
        for key in ["light", "amoled", "contrast", "dark"]:
            hp.click("#btnTheme")
            hp.click('[data-theme-opt="' + key + '"]')
            snap(hp, "web-hp-" + key)
        hp.click("#btnAboutPhone")
        snap(hp, "web-hp-tentang")
        hp.click("#btnAboutClose")
    hp.fill("#searchInput", "karaoke")
    hp.click("#searchBtn")
    hp.wait_for_selector(".result-add")
    snap(hp, "web-hp-hasil")
    hp.locator(".result-fav").first.click()
    if BASELINE:
        hp.locator(".result-add").first.click()
        hp.click("#tabBtnPlaylist")
        snap(hp, "web-hp-pilihan")
        ctx.close()
        return
    hp.locator("#results .result-title").first.click()
    hp.locator("#results .result-add").nth(1).click()
    hp.click("#tabBtnFavorit")
    hp.locator("#favList .result-title").first.click()
    snap(hp, "web-hp-favorit")
    hp.click("#tabBtnDownload")
    snap(hp, "web-hp-unduhan")
    hp.click("#tabBtnPlaylist")
    assert hp.locator("#queueList .queue-item").count() == 2
    assert tv.evaluate("loads===0 && batches===0")
    hp.fill("#singer", "Nara")
    snap(hp, "web-hp-pilihan")
    hp.click("#btnDeleteSaved")
    snap(hp, "web-hp-hapus")
    hp.click("#btnCancel")
    hp.evaluate("btnPlayPlaylist.click();btnPlayPlaylist.click()")
    hp.wait_for_function("stateTV.current?.videoId==='A' && stateTV.queue.length===1 && queueCount.textContent==='0'")
    assert tv.evaluate("batches===1 && nowSinger.textContent==='Nara'")
    snap(tv, "web-tv-overlay")
    snap(hp, "web-hp-antrean")
    hp.click("#btnClearQueue")
    snap(hp, "web-hp-kosongkan")
    hp.click("#btnCancel")
    assert hp.evaluate("stateTV.queue.length===1")
    hp.click("#tabBtnCari")
    snap(hp, "web-hp-putar")
    hp.click("#btnPlayPause")
    hp.wait_for_function("!stateTV.playing")
    hp.locator("#results .result-add").nth(2).click()
    hp.click("#tabBtnPlaylist")
    hp.fill("#singer", "Raka")
    hp.click("#btnPlayPlaylist")
    hp.wait_for_function("stateTV.queue.length===2 && !stateTV.playing")
    assert hp.evaluate("stateTV.current.videoId==='A' && stateTV.queue.map(t=>t.singer).join()==='Nara,Raka'")
    hp.evaluate("phoneView.scrollTop = phoneView.scrollHeight")
    snap(hp, "web-hp-dua-penyanyi")
    print("PASS judul, favorit, + masuk Pilihan, dua ketukan satu batch, ACK, tambah saat jeda, dua penyanyi")
    hp.click("#tabBtnCari")
    hp.click("#btnPlayPause")
    hp.wait_for_function("stateTV.playing")
    hp.evaluate("window.oldSock=sock;sock.close()")
    hp.wait_for_function("window.sock!==oldSock && connDot.classList.contains('on')")
    assert tv.evaluate("loads===1 && stops===0")
    assert hp.is_enabled("#btnClearQueue") and not hp.text_content("#playlistStatus")
    print("PASS reconnect otomatis tanpa reload player, kontrol aktif dan pesan offline hilang")
    hp.click("#btnDisconnect")
    hp.wait_for_timeout(400)
    snap(hp, "web-hp-putus")
    server.stdin.write("expire\n")
    server.stdin.flush()
    hp.wait_for_timeout(400)
    hp.click("#btnReconnect")
    hp.wait_for_selector("#btnDisconnect")
    assert hp.evaluate("stateTV.queue.length===2 && stateTV.current.videoId==='A'")
    assert tv.evaluate("loads===1 && stops===0")
    print("PASS token sesudah rotasi (waktu server +65 detik), antrean dan lagu bertahan")
    tv.evaluate("window.hints=[];playerTest.emit(3)")
    tv.wait_for_function("hints.includes('large')")
    assert tv.evaluate("hints.join()==='hd720,large' && loads===1")
    tv.evaluate("playerTest.emit(1)")
    tv.wait_for_selector("#playerScreen.overlay-hidden")
    snap(tv, "web-tv-layar-penuh")
    tv.evaluate("playerTest.emit(0)")
    hp.wait_for_function("stateTV.current.videoId==='B'")
    assert tv.evaluate("hints.at(-1)==='hd1080'")
    print("PASS sinyal kualitas 1080→720→480 dalam buffering kontinu, tanpa reload, 1080 lagu baru")
    tv.set_viewport_size({"width":1920,"height":1080})
    tv.evaluate("playerTest.emit(0)")
    hp.wait_for_function("stateTV.current.videoId==='C'")
    snap(tv, "web-tv-1080")
    tv.evaluate("playerTest.emit(0)")
    tv.wait_for_selector("#idleScreen")
    snap(tv, "web-tv-akhir")
    for w,h in [(320,568),(412,915)]:
        hp.set_viewport_size({"width":w,"height":h})
        for name in ["Favorit","Download","Playlist","Cari"]:
            hp.click("#tabBtn"+name)
            snap(hp, "web-hp-"+str(w)+"-"+name.lower())
    hp.click("#tabBtnFavorit")
    hp.locator("#histList .result-title").first.click()
    assert tv.evaluate("batches===2 && loads===3")
    hp.click("#tabBtnPlaylist")
    assert hp.locator("#queueList .queue-item").count()==1
    print("PASS A→B→C→idle, riwayat ke Pilihan, viewport 320/360/412/720p/1080p")
    ctx.route("**/version.json?*", lambda r:r.fulfill(json=dict(
        code=999, version="Simulasi", remote="https://example.invalid/", tv="https://example.invalid/")))
    for page, name in [(hp,"hp"),(tv,"tv")]:
        page.evaluate("checkForUpdate(true)")
        page.wait_for_selector("#updateModal")
        snap(page, "web-"+name+"-update")
        page.click("#btnUpdateLater")
    assert not errors, errors
    print("PASS modal pembaruan simulasi, tanpa error JavaScript")
    hp.click("#tabBtnCari")
    hp.locator("#results .result-add").first.click()
    hp.click("#tabBtnPlaylist")
    hp.click("#btnPlayPlaylist")
    hp.wait_for_function("stateTV.current && stateTV.queue.length===1")
    tv.evaluate("playerTest.events.onError({target:playerTest})")
    tv.wait_for_selector("#videoFailure")
    hp.wait_for_function("stateTV.videoFailed && stateTV.queue.length===1")
    assert hp.inner_text("#queueLabel")=="Pemutaran tertunda"
    snap(tv,"web-tv-gagal")
    snap(hp,"web-hp-gagal")
    before_failure = hp.evaluate("[stateTV.current,stateTV.queue]")
    tv.reload()
    tv.wait_for_function("window.ready")
    tv.wait_for_timeout(3800)
    assert tv.is_visible("#videoFailure"), "TV kosong, status gagal hilang setelah reload"
    assert tv.evaluate("loads===0")
    assert hp.evaluate("[stateTV.current,stateTV.queue]") == before_failure
    snap(tv, "web-tv-gagal-pulih")
    print("PASS reload saat gagal tetap menampilkan Coba lagi dengan antrean utuh")
    tv.click("#retryVideo")
    hp.wait_for_function("!stateTV.videoFailed && stateTV.playing")
    before = hp.evaluate("[stateTV.current,stateTV.queue]")
    tv.reload()
    tv.wait_for_function("window.ready && window.playerTest && loads===1")
    hp.wait_for_function("stateTV.playing")
    assert tv.evaluate("JSON.parse(sessionStorage.playback).queue.length===1")
    assert hp.evaluate("[stateTV.current,stateTV.queue]") == before
    tv.keyboard.press("ArrowRight")
    tv.wait_for_selector("#tvOverlayTop")
    tv.click("#btnLocalPlayer")
    tv.keyboard.press("Escape")
    assert not tv.is_visible("#localModal")
    assert not errors,errors
    print("PASS kesalahan player menahan antrean, coba lagi, reload TV, Escape menutup modal")
    guide = ctx.new_page()
    guide.set_viewport_size({"width":360,"height":640})
    guide.on("pageerror", lambda error: errors.append(str(error)))
    guide.goto(base + "?mode=phone")
    guide.wait_for_selector("#splash",state="detached")
    for step in range(1,4):
        guide.wait_for_selector("#onboardModal")
        snap(guide,"web-hp-panduan-"+str(step))
        guide.click("#btnOnboardNext")
    assert not guide.is_visible("#onboardModal")
    assert not errors,errors
    print("PASS panduan browser tiga langkah dan pembatalan pengosongan antrean TV")
    ctx.close()


if __name__ == "__main__":
    with sync_playwright() as p:
        chrome = p.chromium.launch(executable_path=shutil.which("chromium"))
        print("Chromium", chrome.version, "baseline" if BASELINE else "uji")
        args = ["apks/bok-tv.apk"] if BASELINE else []
        with subprocess.Popen(["java", "-cp", "build/tests:libs/*",
                               "com.khalief.karaoke.tv.BrowserServer", *args],
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as proc:
            try:
                run(chrome, proc)
            finally:
                proc.stdin.close()
                assert proc.wait(timeout=12) == 0
        chrome.close()
