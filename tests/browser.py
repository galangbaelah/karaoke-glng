"""Uji UI dari APK TV dengan HTTP/WS lokal. YouTube, pencarian dan bridge Android disimulasikan."""
import shutil
import subprocess
from playwright.sync_api import sync_playwright

INIT = """
window.micCalls = [];
window.stops = 0;
window.WebSocket = class extends WebSocket {
  constructor(...args) {
    super(...args);
    window.sock = this;
    this.addEventListener('message', e => {
      const data = JSON.parse(e.data);
      if (data.type === 'state') window.stateTV = data;
    });
  }
};
window.Android = {
  connectedPort: n => window.micPort = n,
  setMicOn: on => {
    micCalls.push(on);
    if (on) setTimeout(() => window.__micState('on'), 5);
  }
};
window.YT = {
  PlayerState: {ENDED: 0, PLAYING: 1, PAUSED: 2, BUFFERING: 3},
  Player: class {
    constructor(id, opts) {
      this.events = opts.events;
      setTimeout(() => this.events.onReady({target: this}), 20);
    }
    setVolume() {}
    playVideo() { this.events.onStateChange({target: this, data: 1}); }
    stopVideo() { window.stops++; }
    loadVideoById(v) { this.playVideo(); }
    getCurrentTime() { return 1; }
    getDuration() { return 90; }
  }
};
"""


def run(browser, server):
    port = int(server.stdout.readline())
    assert port == 18080
    base = f"http://127.0.0.1:{port}/"
    errors = []
    ctx = browser.new_context()
    ctx.set_default_timeout(7000)
    ctx.add_init_script(INIT)
    ctx.route("**/*", lambda r: r.continue_() if r.request.url.startswith(base) else r.abort())
    ctx.route("**/api/search?*", lambda r: r.fulfill(json=[
        dict(type="video", videoId=x, title=x) for x in "ABC"]))
    tv, hp = ctx.new_page(), ctx.new_page()
    for page in (tv, hp):
        page.on("pageerror", lambda e: errors.append(str(e)))
    hp.set_viewport_size(dict(width=360, height=760))
    hp.goto(base + "?mode=phone&code=123456")
    hp.wait_for_function("connMsg.textContent.includes('Menunggu pemutar')")
    assert hp.is_disabled('#btnMic') and not hp.is_visible('#btnDisconnect')
    print("PASS hello tanpa TV belum mengaktifkan kontrol mic")
    tv.goto(base + "?mode=tv")
    tv.click("#btnDonateClose")
    hp.wait_for_selector("#connDot.on")
    assert hp.evaluate("micPort === 18081 && sock.url.endsWith(':18081/')")
    assert tv.evaluate("sock.url.endsWith(':18081/')")
    print("PASS HTTP 18080 dan WS 18081 di TV, HP dan port tujuan mic")
    hp.fill("#searchInput", "tes")
    hp.click("#searchBtn")
    for i in range(3):
        hp.locator("#results .result-add").nth(i).click()
    hp.click("#tabBtnPlaylist")
    hp.wait_for_function("stateTV.queue.length === 3")
    hp.dblclick("#btnPlayPlaylist")
    sequence = "stateTV.current?.videoId === 'A' && stateTV.queue.map(v => v.videoId).join('') === 'BC'"
    hp.wait_for_function(sequence)
    hp.click("#btnMic")
    hp.wait_for_selector("#btnMic.on")
    hp.evaluate("sock.close()")
    hp.wait_for_selector("#connDot.off")
    hp.wait_for_selector("#connDot.on")
    assert hp.evaluate(sequence) and tv.evaluate("stops === 0")
    print("PASS klik ganda dan reconnect otomatis mempertahankan A, B, C tanpa stop")
    hp.click("#btnMic")
    hp.wait_for_selector("#btnMic.on")
    assert hp.evaluate("micCalls") == [True, False, True]
    print("PASS mic ON, OFF saat putus, ON sekali ketuk setelah reconnect")
    hp.locator("#liveQueueList button").first.click()
    hp.wait_for_function("stateTV.queue.length === 1 && stateTV.queue[0].videoId === 'C'")
    hp.click("#btnClearQueue")
    hp.wait_for_function("stateTV.queue.length === 0")
    assert hp.inner_text("#queueCount") == '3'
    print("PASS keluarkan B dan kosongkan TV, playlist HP masih tiga lagu")
    hp.click("#tabBtnCari")
    hp.click("#btnNext")
    hp.wait_for_function("stateTV.current === null")
    assert tv.evaluate("stops === 1") and tv.is_visible("#waitScreen")
    print("PASS Berikutnya tanpa antrean menghentikan pemutar dan kembali ke QR")
    hp.click("#tabBtnPlaylist")
    hp.click("#btnPlayPlaylist")
    hp.wait_for_function(sequence)
    hp.once("dialog", lambda d: d.accept())
    hp.click("#btnDeleteSaved")
    assert hp.inner_text("#queueCount") == '0' and hp.evaluate(sequence)
    print("PASS hapus playlist HP dengan konfirmasi, antrean TV utuh")
    hp.click("#btnDisconnect")
    tv.wait_for_function("qrCountdown.textContent.includes('Menunggu HP')")
    hp.click("#btnReconnect")
    hp.wait_for_selector("#connDot.on")
    assert hp.evaluate(sequence)
    print("PASS Putus dan Sambungkan lagi mempertahankan sesi")
    hp.click("#btnDisconnect")
    tv.wait_for_function("qrCountdown.textContent.includes('Menunggu HP')")
    server.stdin.write("expire\n")
    server.stdin.flush()
    tv.wait_for_function("stops === 2")
    hp.click("#btnReconnect")
    hp.wait_for_function("connMsg.textContent.includes('kedaluwarsa')")
    assert tv.is_visible("#waitScreen") and hp.is_disabled("#btnMic")
    print("PASS akhir masa tenggang dipercepat, TV berhenti dan kode lama ditolak")
    assert not errors, errors
    print("PASS tanpa pageerror Chromium")
    ctx.close()


if __name__ == "__main__":
    with sync_playwright() as p:
        chrome = p.chromium.launch(executable_path=shutil.which("chromium"))
        print("Chromium", chrome.version)
        with subprocess.Popen(["java", "-cp", "build/tests:libs/*",
                               "com.khalief.karaoke.tv.BrowserServer"],
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as proc:
            try:
                run(chrome, proc)
            finally:
                proc.stdin.close()
                assert proc.wait(timeout=8) == 0
        chrome.close()
