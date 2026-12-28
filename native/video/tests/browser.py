"""Play a local VP9 sample in a disposable profile on an existing Wayland display."""
import argparse
import http.server
import json
import os
from pathlib import Path
import resource
import secrets
import signal
import subprocess
import tempfile
import threading
import time


PAGE = b"""<!doctype html><style>*{margin:0}video{width:100vw;height:100vh}</style>
<video muted preload="auto" src="movie"></video><script>
const v = document.querySelector("video");
const options = new URLSearchParams(location.search);
const plays = Number(options.get("plays"));
const timings = options.has("timings");
let samples;
let first, firstPresented, lastPresented, mismatch, callback, started = false, frames = 0, play = 1;
function nativeSize() {
  return Math.round(innerWidth * devicePixelRatio) === v.videoWidth &&
         Math.round(innerHeight * devicePixelRatio) === v.videoHeight;
}
function checkViewport() {
  if (!mismatch && !nativeSize())
    mismatch = {viewport:[innerWidth,innerHeight],
                deviceScale:devicePixelRatio,source:[v.videoWidth,v.videoHeight]};
}
function startWhenReady() {
  if (started || !v.videoWidth || (options.has("native") && !nativeSize())) return;
  started = true;
  mismatch = null;
  if (timings) samples = [];
  // A paused preload can produce a callback before the output is configured.
  callback = v.requestVideoFrameCallback(next);
  v.play().catch(error => report({play,error:String(error)}));
}
v.addEventListener("loadedmetadata", startWhenReady);
addEventListener("resize", () => {
  if (started) checkViewport();
  startWhenReady();
});
function report(data) {
  fetch("report", {method:"POST",body:JSON.stringify(data)});
}
v.addEventListener("error", () => report({play, error:v.error.message, code:v.error.code}));
function next(now, frame) {
  if (!frames++) {
    first = now;
    firstPresented = frame.presentedFrames;
    checkViewport();
    report({play,start:first});
  }
  lastPresented = frame.presentedFrames;
  if (timings) {
    samples.push({now, media:frame.mediaTime, dropped:v.getVideoPlaybackQuality().droppedVideoFrames});
  }
  callback = v.requestVideoFrameCallback(next);
}
function cadence(finalDropped) {
  // Sample, don't drive the refresh clock with a separate animation loop.
  const intervals = samples.slice(1).map((s, i) => s.now - samples[i].now).sort((a,b) => a-b);
  const percentile = p => intervals[Math.floor(p * (intervals.length - 1))];
  const quarters = [1,2,3].map(i =>
    samples.find(s => s.media >= i * v.duration / 4)?.dropped ?? null);
  return {firstMedia:samples[0].media, lastMedia:samples[samples.length-1].media,
          callbackMs:{median:percentile(.5),p95:percentile(.95),max:percentile(1)},
          cumulativeDrops:[samples[0].dropped,...quarters,finalDropped]};
}
v.onended = () => {
  v.cancelVideoFrameCallback(callback);
  let q = v.getVideoPlaybackQuality();
  checkViewport();
  const stats = {play,duration:v.duration, elapsed:performance.now()-first, callbacks:frames,
    viewport:[innerWidth,innerHeight],deviceScale:devicePixelRatio,mismatch,
    total:q.totalVideoFrames,dropped:q.droppedVideoFrames,width:v.videoWidth,height:v.videoHeight};
  if (frames && Number.isFinite(firstPresented) && lastPresented >= firstPresented)
    stats.presentedSpan = lastPresented - firstPresented + 1;
  if (timings && frames) stats.cadence = cadence(q.droppedVideoFrames);
  if (options.has("pixels")) {
    const canvas = document.createElement("canvas");
    canvas.width = 32;
    canvas.height = 18;
    let ctx = canvas.getContext("2d");
    ctx.drawImage(v,0,0,32,18);
    let data = ctx.getImageData(0,0,32,18).data;
    let colors = new Set();
    for (let i = 0; i < data.length; i += 4)
      colors.add((data[i] >> 6)*16+(data[i+1] >> 6)*4+(data[i+2] >> 6));
    stats.colors = colors.size;
  }
  report(stats);
  if (play++ < plays) {
    frames = 0;
    started = false;
    v.load();
  }
};
</script>"""


class Player(http.server.BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        if self.path.partition("?")[0] == self.server.prefix:
            body, kind = PAGE, "text/html"
        elif self.path == self.server.prefix + "movie":
            body, kind = self.server.movie, "video/webm"
        else:
            return self.send_error(404)
        self.send_response(200)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
        self.close_connection = True

    def do_POST(self):
        if self.path != self.server.prefix + "report":
            return self.send_error(404)
        size = int(self.headers["Content-Length"])
        if not 0 < size < 2048:
            return self.send_error(400)
        result = json.loads(self.rfile.read(size))
        self.send_response(204)
        self.end_headers()
        print(json.dumps(result), flush=True)
        if "error" in result:
            self.server.error = result
            self.server.finished.set()
        elif "duration" in result:
            with self.server.lock:
                self.server.results[result["play"]] = result
                if len(self.server.results) == self.server.plays:
                    self.server.finished.set()


def check_sandbox(browser, session):
    """Check the guest's own filters, not the Android or Shroot outer policy."""
    def status(path):
        return dict(line.split(":", 1) for line in (path / "status").read_text().splitlines())

    baseline = int(status(Path("/proc/self"))["Seccomp_filters"])
    roles = ({"tab": [], "rdd": []} if browser == "firefox"
             else {"renderer": [], "gpu-process": []})
    for path in Path("/proc").iterdir():
        if not path.name.isdecimal():
            continue
        try:
            if os.getsid(int(path.name)) != session:
                continue
        except (PermissionError, ProcessLookupError):
            continue  # Android can list PIDs outside the executor's authority.
        try:
            info = status(path)
            # Forked workers can replace argv with a single process title.
            if browser == "firefox":
                name = info["Name"].strip()
                if name == "RDD Process":
                    role = "rdd"
                elif name.startswith(("Isolated Web", "Web Content")):
                    role = "tab"
                else:
                    continue
            else:
                argv = (path / "cmdline").read_bytes().replace(b"\0", b" ").decode(errors="replace").split()
                role = next((arg.split("=", 1)[1] for arg in argv if arg.startswith("--type=")), None)
            if role not in roles:
                continue
        except (FileNotFoundError, ProcessLookupError):
            continue  # a short-lived process exited during the snapshot
        count = int(info["Seccomp_filters"])
        if int(info["Seccomp"]) != 2 or count <= baseline:
            raise RuntimeError(f"{role}: no additional seccomp filter (inherited {baseline}, found {count})")
        roles[role].append(count)
    print(json.dumps(dict(inheritedFilters=baseline, processFilters=roles)), flush=True)
    if not all(roles.values()):
        raise RuntimeError("did not observe all sandboxed process roles")


def play(args, home, server):
    env = dict(os.environ, HOME=home, XDG_RUNTIME_DIR=home, XDG_CACHE_HOME=home,
               XDG_CONFIG_HOME=home, XDG_DATA_HOME=home, TMPDIR=home)
    url = f"http://127.0.0.1:{server.server_port}{server.prefix}?plays={args.plays}"
    if args.pixels:
        url += "&pixels"
    if args.native_size:
        url += "&native"
    if args.timings:
        url += "&timings"
    cmd = [args.browser]
    if args.browser == "firefox" and (args.kiosk or args.hardware or args.software):
        prefs = {
            "browser.shell.checkDefaultBrowser": False,
            "browser.startup.homepage_override.mstone": "ignore",
            # The second-start session hint shrinks the kiosk viewport.
            "browser.startup.couldRestoreSession.count": -1,
            "browser.aboutwelcome.enabled": False,
            "browser.sessionstore.resume_from_crash": False,
        }
        if args.hardware or args.software:
            prefs["media.hardware-video-decoding.enabled"] = args.hardware
            prefs["media.hardware-video-decoding.force-enabled"] = args.hardware
            prefs["gfx.webrender.all"] = True
        Path(home, "user.js").write_text("".join(
            f'user_pref("{key}", {json.dumps(value)});\n' for key, value in prefs.items()))
        cmd += ["--no-remote", "--profile", home]
    elif args.browser == "chromium":
        # Isolate the profile without changing the package's platform or decoder defaults.
        env.pop("CHROME_USER_DATA_DIR", None)
        env.pop("CHROME_CONFIG_HOME", None)
        if args.kiosk:
            cmd += ["--no-first-run", "--no-default-browser-check"]
        if args.hardware or args.software:
            cmd += ["--use-gl=angle", "--use-angle=gles"]
        if args.hardware:
            cmd += ["--enable-features=AcceleratedVideoDecodeLinuxGL,AcceleratedVideoDecodeLinuxZeroCopyGL"]
            if node := env.get("SHROOT_RENDER_NODE"):
                cmd += ["--hardware-video-device-path=" + node]
        elif args.software:
            cmd += ["--disable-accelerated-video-decode"]
        cmd.extend(args.chromium_arg)
        if args.verbose:
            cmd += ["--enable-logging=stderr", "--vmodule=vaapi*=3,*video_decoder*=3,gbm*=2"]
    if args.kiosk:
        cmd.append("--kiosk")
    cmd.append(url)
    before = resource.getrusage(resource.RUSAGE_CHILDREN)
    start = time.monotonic()
    proc = subprocess.Popen(cmd, env=env, start_new_session=True)

    def watch_exit():
        proc.wait()
        server.finished.set()

    try:
        threading.Thread(target=watch_exit, daemon=True).start()
        if not server.finished.wait(40 * args.plays):
            raise TimeoutError(f"No playback result, browser status {proc.poll()}")
        if server.error is not None:
            raise RuntimeError(server.error)
        if len(server.results) != args.plays:
            raise RuntimeError(f"browser exited before playback completed: {proc.returncode}")
        if args.check_sandbox:
            check_sandbox(args.browser, proc.pid)
        for i in range(1, args.plays + 1):
            result = server.results[i]
            if result["callbacks"] < 2:
                raise RuntimeError(f"no playback in pass {i}")
            if args.native_size and result["mismatch"]:
                raise RuntimeError(f"viewport did not match the source throughout pass {i}")
            if args.pixels and result["colors"] < 4:
                raise RuntimeError(f"expected a multicolor test pattern in pass {i}")
    finally:
        if proc.poll() is None:
            os.killpg(proc.pid, signal.SIGTERM)
            try:
                proc.wait(5)
            except subprocess.TimeoutExpired:
                os.killpg(proc.pid, signal.SIGKILL)
                proc.wait()
        usage = resource.getrusage(resource.RUSAGE_CHILDREN)
        cpu = usage.ru_utime + usage.ru_stime - before.ru_utime - before.ru_stime
        print(f"wall={time.monotonic()-start:.3f} child_cpu={cpu:.3f}", flush=True)


def launch(args, home, movie):
    with http.server.ThreadingHTTPServer(("127.0.0.1", 0), Player) as server:
        server.finished = threading.Event()
        server.plays = args.plays
        server.lock = threading.Lock()
        server.results = {}
        server.error = None
        server.prefix = "/" + secrets.token_hex(12) + "/"
        server.movie = movie
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            play(args, home, server)
        finally:
            server.shutdown()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("browser", choices=("firefox", "chromium"))
    parser.add_argument("movie", type=Path)
    decode = parser.add_mutually_exclusive_group()
    decode.add_argument("--hardware", action="store_true")
    decode.add_argument("--software", action="store_true")
    parser.add_argument("--check-sandbox", action="store_true",
                        help="require additional guest seccomp filters in content and decoder processes")
    parser.add_argument("--chromium-arg", action="append", default=[], metavar="ARG",
                        help="append one Chromium argument for a diagnostic run")
    parser.add_argument("--kiosk", action="store_true")
    parser.add_argument("--native-size", action="store_true",
                        help="require a viewport matching the video dimensions in device pixels")
    parser.add_argument("--verbose", action="store_true")
    parser.add_argument("--timings", action="store_true",
                        help="sample video callbacks and cumulative drops across playback")
    parser.add_argument("--pixels", action="store_true")
    parser.add_argument("--plays", type=int, default=1, help="plays in one browser instance")
    parser.add_argument("--launches", type=int, default=1,
                        help="restart the browser with the same disposable profile")
    args = parser.parse_args()
    if args.plays < 1 or args.launches < 1:
        parser.error("expected at least one launch and one play")
    if args.browser != "chromium" and args.chromium_arg:
        parser.error("--chromium-arg is only valid for Chromium")
    movie = args.movie.read_bytes()
    with tempfile.TemporaryDirectory() as home:
        for i in range(args.launches):
            if args.launches > 1:
                print(json.dumps(dict(launch=i + 1)), flush=True)
            launch(args, home, movie)
