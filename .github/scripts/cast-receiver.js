// Plays an HLS stream the way a Cast receiver does: Shaka Player (mux.js turning TS into MP4) in Chrome, from a
// page on another origin, so CORS, codecs and the playlist must all suit a real TV.
// Usage: MODULES=<node_modules with playwright-core, shaka-player, mux.js> node cast-receiver.js <m3u8 url>
// Prints METRIC karaoke_cast_first_frame_s=<s> and exits 0 once 20 s played, else prints why and exits 1; also how
// long and how often the picture stood still on the way (a real TV showed its spinner mid-track, ilia 2026-12-01).
const http = require("http");
const path = require("path");
const fs = require("fs");
const modules = process.env.MODULES;
const { chromium } = require(path.join(modules, "playwright-core"));
const files = {
  "/shaka.js": path.join(modules, "shaka-player/dist/shaka-player.compiled.js"),
  "/mux.js": path.join(modules, "mux.js/dist/mux.min.js"),
};
const page = `<video id="v" muted autoplay></video><script src="/mux.js"></script><script src="/shaka.js"></script>
<script>
const v = document.getElementById("v");
const player = new shaka.Player();
window.failure = null;
player.addEventListener("error", (e) => { window.failure = "shaka error " + e.detail.code + " " + JSON.stringify(e.detail.data).slice(0, 300); });
player.attach(v).then(() => player.load(new URLSearchParams(location.search).get("src")))
  .catch((e) => { window.failure = "load failed " + e.code + " " + JSON.stringify(e.data).slice(0, 300); });
</script>`;

const server = http.createServer((req, res) => {
  const file = files[req.url];
  if (file) return res.end(fs.readFileSync(file));
  res.setHeader("Content-Type", "text/html");
  res.end(page);
});

server.listen(0, "127.0.0.1", async () => {
  const browser = await chromium.launch({ channel: "chrome" });
  let code = 1;
  try {
    const tab = await browser.newPage();
    tab.on("console", (m) => m.type() === "error" && console.log("receiver console: " + m.text()));
    const started = Date.now();
    let first = null; // the first frame: when and at which stream time (a live stream starts near its end)
    let last = null; // the previous sample, to see the picture stand still
    let stallMs = 0;
    let stalls = 0;
    await tab.goto(`http://127.0.0.1:${server.address().port}/?src=${encodeURIComponent(process.argv[2])}`);
    for (let i = 0; i < 600; i++) {
      const s = await tab.evaluate(() => ({ failure, t: v.currentTime, w: v.videoWidth, h: v.videoHeight }));
      if (s.failure) { console.log("Cast receiver: " + s.failure); break; }
      if (!first && s.w > 0 && s.t > 0) first = { at: Date.now(), t: s.t };
      if (first && last) {
        const stuck = s.t === last.t;
        if (stuck) stallMs += Date.now() - last.at;
        if (stuck && !last.stuck) stalls++;
      }
      if (first) last = { at: Date.now(), t: s.t, stuck: last && s.t === last.t };
      if (first && s.t - first.t >= 20) {
        console.log(`Cast receiver: played ${(s.t - first.t).toFixed(1)} s of ${s.w}x${s.h}`);
        console.log(`METRIC karaoke_cast_first_frame_s=${((first.at - started) / 1000).toFixed(1)}`);
        console.log(`METRIC karaoke_cast_stall_s=${(stallMs / 1000).toFixed(1)}`);
        console.log(`METRIC karaoke_cast_stalls=${stalls}`);
        code = 0;
        break;
      }
      await tab.waitForTimeout(200);
    }
    if (code) console.log(`Cast receiver: the stream did not play 20 s within two minutes; stood still ${(stallMs / 1000).toFixed(1)} s in ${stalls} stalls`);
  } finally {
    await browser.close();
    server.close();
  }
  process.exit(code);
});
