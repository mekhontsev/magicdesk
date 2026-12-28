"""Mark a 240-frame clip and count its pictures on one offscreen MagicDesk output."""
import argparse
import base64
import json
from pathlib import Path
import subprocess
import sys
import time


def numbers(source, pixels=None):
    # Decode captured strips in one batch, outside the timed playback.
    filters = "format=gray,scale=12:1:flags=neighbor"
    if pixels is None:
        filters = "crop=384:2:0:24," + filters
    samples = subprocess.check_output([
        "ffmpeg", "-v", "error", *source, "-vf", filters,
        "-fps_mode", "passthrough", "-f", "rawvideo", "-"], input=pixels)
    for at in range(0, len(samples), 12):
        strip = samples[at:at + 12]
        bits = [value > 192 for value in strip]
        if (bits[:2] != [True, False] or bits[-2:] != [False, True]
                or any(63 <= value <= 192 for value in strip)):
            yield None  # e.g. the initial blank window
            continue
        value = sum(bit << i for i, bit in enumerate(bits[2:10]))
        yield value if 1 <= value <= 240 else None


def mark(source, target):
    # Sentinels distinguish the counter from black/white page backgrounds.
    boxes = ["drawbox=x=0:y=0:w=384:h=48:color=black:t=fill"]
    for i in (0, *range(2, 10), 11):
        rule = f":enable='bitand(n+1,{1 << (i - 2)})'" if 2 <= i < 10 else ""
        boxes.append(f"drawbox=x={32*i}:y=0:w=32:h=48:color=white:t=fill{rule}")
    subprocess.run([
        "ffmpeg", "-nostdin", "-v", "error", "-i", source, "-vf", ",".join(boxes),
        "-c:v", "libvpx-vp9", "-b:v", "0", "-crf", "26", "-deadline", "realtime",
        "-cpu-used", "7", "-row-mt", "1", "-threads", "5", "-tile-columns", "2",
        "-lag-in-frames", "0", "-an", "-frames:v", "240", "-f", "webm", target], check=True)
    if list(numbers(["-i", target])) != list(range(1, 241)):
        raise RuntimeError("encoded counter did not round-trip")


def capture(client, session, operation):
    from mcp_client import ToolError

    def status(wait=0):
        result = client.call("get_operation", {"operationId": operation, "timeoutMillis": wait})
        if result["operation"] != "graphics.execute" or result["sessionId"] != session:
            raise RuntimeError("operation does not belong to the selected graphics session")
        return result

    if status()["completed"]:
        raise RuntimeError("playback command already finished")
    ready = client.call("wait_for_state", dict(condition="graphics_output_ready",
                                                sessionId=session, timeoutMillis=15000))
    if not ready["matched"]:
        raise RuntimeError("no offscreen output")
    args = dict(graphicsSessionId=session, region=dict(left=0, top=24, right=384, bottom=25))
    strips = bytearray()
    records = []
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        try:
            result = client.call_result("capture_screenshot", args)
        except ToolError:
            # Closing the browser retires the output before the launcher returns.
            if not status(5000)["completed"]:
                raise
            break
        frame = result["structuredContent"]["data"]
        if frame.get("timedOut"):
            if status()["completed"]:
                break
            continue
        args.update(windowId=frame["windowId"], ifChangedSince=frame["frameHash"], timeoutMillis=1000)
        image, = (item for item in result["content"] if item["type"] == "image")
        strips.extend(base64.b64decode(image["data"], validate=True))
        records.append((frame["frameSequence"], frame["frameUptimeMillis"]))
    else:
        raise TimeoutError("observation ended before playback; check the operation separately")
    if status()["exitCode"] != 0:
        raise RuntimeError("playback command failed")
    return zip(records, numbers(["-f", "image2pipe", "-c:v", "png", "-i", "-"], strips), strict=True)


def report(frames, plays):
    runs = []
    for (sequence, timestamp), number in frames:
        if number is None:
            continue
        if not runs or (number < 40 and runs[-1][-1][0] > 200):
            runs.append([])
        runs[-1].append((number, sequence, timestamp))
    for i, run in enumerate(runs, 1):
        observed = {n for n, _, _ in run}
        quarters = [len(observed.intersection(range(n, n + 60))) for n in range(1, 241, 60)]
        # Equal strips suppress replies. A sequence gap can hide another
        # picture, but can also be a repaint of the same one.
        print(json.dumps(dict(play=i, distinct=len(observed), distinctByQuarter=quarters,
                              first=run[0][0], last=run[-1][0],
                              spanMillis=run[-1][2] - run[0][2],
                              sequenceGaps=run[-1][1] - run[0][1] + 1 - len(run),
                              backward=sum(b[0] < a[0] for a, b in zip(run, run[1:])))))
    if len(runs) != plays or any(len({n for n, _, _ in run}) < 2 for run in runs):
        raise RuntimeError(f"expected {plays} marked playbacks")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    make = commands.add_parser("mark")
    make.add_argument("source")
    make.add_argument("target")
    watch = commands.add_parser("watch")
    watch.add_argument("session")
    watch.add_argument("operation")
    watch.add_argument("--plays", type=int, default=1)
    args = parser.parse_args()
    if args.command == "mark":
        mark(args.source, args.target)
    else:
        sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "scripts"))
        from mcp_client import Client
        with Client.configured() as client:
            report(capture(client, args.session, args.operation), args.plays)
