#!/usr/bin/env python3
"""Stock Chromium video/input checks, not an isolation certificate.

Uses an owned profile, a local video or live page and the shared fixture executor. Optional
retained-desktop mode exercises stock Flatpak without disabling its GPU.
Root only observes host CPU counters; the browser retains its selected identity.
"""
import _bootstrap
import argparse
import base64
from collections import OrderedDict, deque
from contextlib import contextmanager
import hashlib
import http.server
import json
import os
from pathlib import Path
import re
import shlex
import statistics
import subprocess
import sys
import threading
import time
from urllib.parse import urlsplit

from benchmark_cpu import observe_cpu
from fixture_executor import FixtureExecutor
from installed_desktop import controller_command, wait_controller
from test_oci_services import Server, Suite, port


PAGE = b'''<!doctype html><title>Shroot video and input</title>
<style>body{background:white;color:black;font:24px sans-serif}video{width:960px}
input{font:24px sans-serif;width:600px}</style>
<video id="video" src="/video.webm" muted autoplay loop></video><br>
<input id="input" autofocus><span id="echo"></span>
<script>
const video=document.getElementById('video'), input=document.getElementById('input');
window.framesSeen=0; window.inputTimes=[];
function frame(){window.framesSeen++;video.requestVideoFrameCallback(frame)}
video.requestVideoFrameCallback(frame);
input.addEventListener('input',()=>{const start=performance.now();
 document.getElementById('echo').textContent=input.value;
 requestAnimationFrame(()=>window.inputTimes.push(performance.now()-start));});
window.shrootSnapshot=()=>{const q=video.getVideoPlaybackQuality();return {probeId:String(performance.timeOrigin),
 frames:q.totalVideoFrames,dropped:q.droppedVideoFrames,presented:window.framesSeen,
 width:video.videoWidth,height:video.videoHeight,paused:video.paused,muted:video.muted,volume:video.volume,
 ready:video.readyState,error:video.error?.message||'',inputs:input.value.length,
 inputTimes:[...window.inputTimes],time:video.currentTime}};
</script>'''

# Live pages retain their player and sandbox. The small fixture input measures
# renderer responsiveness without depending on a site's search-box markup.
LIVE_PROBE = '''if(window===window.top)window.shrootPrepareVideo=()=>{
 const video=document.querySelector('video');
 if(!video||!document.body)return;
 if(video===window.shrootVideo&&window.shrootInput?.isConnected)return;
 window.shrootInput?.remove();
 const generation=window.shrootProbeGeneration=(window.shrootProbeGeneration||0)+1;
 const probeId=performance.timeOrigin+':'+generation;
 const input=document.createElement('input');input.id='shroot-benchmark-input';
 input.style.cssText='position:fixed;bottom:0;left:0;width:160px;z-index:2147483647';
 document.body.append(input);window.shrootInput=input;window.shrootVideo=video;
 let frames=0;const times=[];
 function frame(){if(generation===window.shrootProbeGeneration&&video.isConnected){frames++;video.requestVideoFrameCallback(frame)}}
 video.requestVideoFrameCallback(frame);
 input.addEventListener('input',()=>{const t=performance.now();
  requestAnimationFrame(()=>times.push(performance.now()-t))});
 window.shrootSnapshot=()=>{if(!video.isConnected||!input.isConnected)return null;
  const q=video.getVideoPlaybackQuality();return {probeId,
  frames:q.totalVideoFrames,dropped:q.droppedVideoFrames,presented:frames,
  width:video.videoWidth,height:video.videoHeight,paused:video.paused,muted:video.muted,volume:video.volume,
  ready:video.readyState,error:video.error?.message||'',inputs:input.value.length,
  inputTimes:[...times],time:video.currentTime,source:video.currentSrc,
  title:document.title,advertisement:!!document.querySelector('.ad-showing')}};
}'''

# Reject the DevTools promise if sampling throws after the frame arrives.
SNAPSHOT = 'window.shrootSnapshot?.() ?? null'
FRAME_SNAPSHOT = 'new Promise(resolve=>requestAnimationFrame(resolve)).then(()=>(' + SNAPSHOT + '))'


def require_same_video(first, current):
    if not current:
        raise AssertionError('Video probe unavailable during measurement (document or player replaced)')
    for key in ('probeId', 'source'):
        if first.get(key) != current.get(key):
            raise AssertionError(f'Video {key} changed during measurement: {first.get(key)} -> {current.get(key)}')
    return current


class ProtocolError(AssertionError):
    def __init__(self, error):
        super().__init__(error)
        self.document_replaced = error.get('code') in (-32000, -32001) and error.get('message') in (
            'Inspected target navigated or closed', 'Execution context was destroyed.',
            'Cannot find context with specified id')


class Protocol:
    def __init__(self, url):
        import websocket
        self.socket = websocket.create_connection(url, suppress_origin=True, timeout=30)
        self.serial = 0
        self.events = deque(maxlen=256)
        self.requests = OrderedDict()

    def observe(self, reply):
        method, params = reply.get('method', ''), reply.get('params', {})
        if method.startswith('Media.'):
            self.events.append(reply)
        elif method == 'Network.requestWillBeSent':
            key = (reply.get('sessionId'), params['requestId'])
            url = urlsplit(params['request']['url'])
            self.requests[key] = url._replace(query='', fragment='').geturl()
            self.requests.move_to_end(key)
            if len(self.requests) > 512:
                self.requests.popitem(last=False)
        elif method in ('Network.loadingFailed', 'Network.loadingFinished'):
            url = self.requests.pop((reply.get('sessionId'), params['requestId']), None)
            if method == 'Network.loadingFailed':
                self.events.append(dict(reply, params=dict(params, url=url)))
        elif method == 'Network.responseReceived' and params['response']['status'] >= 400:
            response = params['response']
            url = urlsplit(response['url'])
            self.events.append(dict(method=method, params=dict(requestId=params['requestId'],
                status=response['status'], url=url._replace(query='', fragment='').geturl())))

    def call(self, method, params=None, session=None):
        self.serial += 1
        request = dict(id=self.serial, method=method, params=params or {})
        if session:
            request['sessionId'] = session
        self.socket.send(json.dumps(request))
        # EVENT_WAIT: exact DevTools reply; socket expiry fails the operation.
        deadline = time.monotonic() + 30
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError('DevTools reply: ' + method)
            self.socket.settimeout(remaining)
            reply = json.loads(self.socket.recv())
            self.observe(reply)
            if reply.get('id') == self.serial:
                if 'error' in reply:
                    raise ProtocolError(reply['error'])
                return reply.get('result', {})

    def evaluate(self, expression, session, *, user_gesture=False):
        reply = self.call('Runtime.evaluate', dict(expression=expression,
                          returnByValue=True, awaitPromise=True, userGesture=user_gesture), session)
        assert 'exceptionDetails' not in reply, reply
        return reply['result'].get('value')

    def close(self):
        self.socket.close()


def wait_video(protocol, session):
    deadline = time.monotonic() + 30
    last = None
    while time.monotonic() < deadline:
        try:
            last = protocol.evaluate('''(()=>{
window.shrootPrepareVideo?.();
const input=window.shrootInput||document.getElementById('input');
const video=window.shrootVideo||document.getElementById('video');
if(!input?.isConnected||!video?.isConnected)return null;
const state=window.shrootSnapshot?.();if(!state)return null;
if(state.presented>=30&&!state.paused&&state.ready>=3)input.focus();
return state;
})()''', session)
            if last:
                assert not last['error'], last
                if (last['presented'] >= 30 and not last['paused'] and last['ready'] >= 3
                        and not last.get('advertisement')):
                    return last
                if last['paused']:
                    protocol.evaluate('(window.shrootVideo||document.getElementById("video"))?.play();true',
                                      session, user_gesture=True)
        except ProtocolError as error:
            if not error.document_replaced:
                raise
        # Bounded state wait: frames in the current document. Navigation never
        # extends this deadline or counts the previous document as ready.
        threading.Event().wait(.05)
    raise TimeoutError('Video did not start: ' + repr(last))


def save_page(protocol, session, output, ident):
    screenshot = protocol.call('Page.captureScreenshot', dict(format='png'), session)
    path = output / ('video-' + ident + '.png')
    path.write_bytes(base64.b64decode(screenshot['data'], validate=True))
    return str(path)


def host(command):
    return subprocess.check_output(['su', '-c', command], text=True, timeout=15)


def session_processes(pid, listing):
    children, names = {}, {}
    for line in listing.splitlines()[1:]:  # Android ps header
        number, parent, name = line.split(None, 2)
        number = int(number)
        children.setdefault(int(parent), []).append(number)
        names[number] = name
    if pid not in names:
        raise RuntimeError('Supervisor exited before session profiling')
    owned, pending = {}, [pid]
    while pending:
        parent = pending.pop()
        if parent not in owned:
            owned[parent] = names[parent]
            pending.extend(children.get(parent, ()))
    return owned


def runtime_cpu(pid):
    rows = host(f'IFS= read -r row < /proc/{pid}/stat || exit 1; printf "%s\\n" "$row"; '
                f'for f in /proc/{pid}/task/*/stat; do '
                'if { IFS= read -r row < "$f"; } 2>/dev/null; then printf "%s\\n" "$row"; fi; done')
    group, _, tasks = rows.partition('\n')
    return thread_snapshot(group, pid)[pid], thread_snapshot(tasks, pid)


def thread_snapshot(rows, pid):
    result = {}
    for row in rows.splitlines():
        tid = int(row.split()[0])
        fields = row[row.rfind(')')+2:].split()
        result[tid] = dict(ticks=int(fields[11])+int(fields[12]), start=int(fields[19]), cpu=int(fields[36]))
    assert pid in result, 'Supervisor exited during observation'
    return result


def thread_cost(pid, before, after, elapsed):
    group_before, before = before
    group_after, after = after
    ticks = os.sysconf('SC_CLK_TCK')
    delta = {str(tid): (row['ticks']-before[tid]['ticks'])/ticks for tid,row in after.items()
             if tid in before and row['start'] == before[tid]['start']}
    assert str(pid) in delta and all(value >= 0 for value in delta.values()), delta
    assert group_after['start'] == group_before['start'] == before[pid]['start'], 'Supervisor changed during observation'
    group_ticks = group_after['ticks'] - group_before['ticks']
    assert group_ticks >= 0, group_ticks
    return dict(threadCpuSeconds=delta, supervisorPercent=100*delta[str(pid)]/elapsed,
                processPercent=100*group_ticks/ticks/elapsed)


def workload_launch(suite, store, key, value):
    records = [json.loads(line) for line in suite.command(
        suite.image_command('launches', store), quiet=True).splitlines() if line]
    owned = [record for record in records if record.get(key) == value]
    assert len(owned) == 1, records
    return owned[0]


def instrumentation(args, state=None):
    result = {name: getattr(args, name) if state is None else state.get(name)
              for name in ('statistics', 'diagnostics')}
    if state is not None:
        for name, active in result.items():
            if getattr(args, name) and active is not True:
                raise ValueError('--' + name + ' requires that option in the retained desktop session')
    return result


def measurement_modes(requested, state):
    if state is None:
        return requested or ['base', 'lazy']
    active = state.get('entryMode')
    if active not in ('base', 'lazy'):
        raise ValueError('The retained desktop has no recorded Base/Lazy launch mode')
    if requested and requested != [active]:
        raise ValueError(f'The retained desktop was started in {active} mode; start another desktop to compare modes')
    return [active]


@contextmanager
def host_measurement(command, target, seconds):
    with Path(str(target) + '.log').open('w') as log:
        process = subprocess.Popen(['su', '-c', shlex.join(command)], stdout=log, stderr=subprocess.STDOUT)
        try:
            yield
        finally:
            try:
                result = process.wait(timeout=seconds + 20)
            except subprocess.TimeoutExpired:
                process.terminate()
                process.wait(timeout=10)
                raise
            assert result == 0, 'Profiler failed: ' + str(target) + '.log'


@contextmanager
def sample_profile(args, row, pid, ident, seconds):
    if args.session_stops:
        target = (args.output / ('stops-' + ident)).resolve()
        processes = session_processes(pid, host('/system/bin/ps -A -o PID,PPID,CMD'))
        row['stopProcesses'], row['stopProfile'] = processes, str(target) + '.data'
        # -p includes all current threads; default inheritance covers new descendants.
        command = ['/system/bin/simpleperf', 'record', '-p', ','.join(map(str, sorted(processes))),
                   '--clockid', 'monotonic', '-e', 'sched:sched_switch', '--tp-filter', 'prev_state == 8',
                   '--call-graph', 'dwarf,8', '--no-unwind', '--size-limit', '20M',
                   '--duration', str(seconds), '--exit-with-parent', '-o', row['stopProfile']]
        with host_measurement(command, target, seconds):
            yield
        log = Path(str(target) + '.log').read_text()
        duration = re.search(r'Recorded for ([\d.]+) seconds', log)
        counts = re.search(r'Samples recorded: ([\d,]+)\. Samples lost: ([\d,]+)', log)
        if duration:
            row['stopProfileSeconds'] = float(duration[1])
        if counts:
            row['stopSamples'], row['stopSamplesLost'] = (int(s.replace(',', '')) for s in counts.groups())
        return
    if args.wait_profile:
        target = (args.output / ('wait-' + ident)).resolve()
        row['waitProfile'] = str(target) + '.data'
        # The ARM64 libc syscall stub has no frame. Its live LR identifies
        # the exact wait path even when an FP stack skips the caller.
        # Bound the trace itself: Android can record every tracepoint hit.
        command = ['/system/bin/simpleperf', 'record', '-t', str(pid), '--no-inherit',
                   '-e', 'raw_syscalls:sys_exit', '--tp-filter', 'id == 260',
                   '--call-graph', 'dwarf,64', '--no-unwind', '--size-limit', '16M',
                   '--duration', str(seconds), '--exit-with-parent',
                   '-o', row['waitProfile']]
        with host_measurement(command, target, seconds):
            yield
        return
    if args.wait_timeline:
        target = (args.output / ('wait-' + ident)).resolve()
        row['waitTimelineCsv'] = str(target) + '.csv'
        # ARM64 wait4 is syscall 260; only a positive return delivers a child status.
        command = ['/system/bin/simpleperf', 'stat', '-t', str(pid), '--no-inherit',
                   '--csv', '--interval', '500', '-e', 'task-clock,context-switches',
                   '-e', 'raw_syscalls:sys_exit', '--tp-filter', 'id == 260 && ret > 0',
                   '--duration', str(seconds), '-o', row['waitTimelineCsv']]
        with host_measurement(command, target, seconds):
            yield
        return
    if not args.profile:
        yield
        return
    target = (args.output / ('profile-' + ident)).resolve()
    command = ['/system/bin/simpleperf', 'record', '-p', str(pid), '--no-inherit',
               '-e', 'cpu-clock', '-f', '499', '--call-graph', 'fp',
               '--duration', str(seconds), '--exit-with-parent', '-o', str(target) + '.data']
    row['samplingProfile'] = str(target) + '.data'
    with host_measurement(command, target, seconds):
        yield
    for suffix, options in (('.txt', ['--sort', 'tid,dso,symbol']),
                            ('-supervisor.txt', ['--tids', str(pid), '--children', '--sort', 'symbol'])):
        with Path(str(target) + suffix).open('w') as report:
            subprocess.run(['su', '-c', shlex.join(['/system/bin/simpleperf', 'report',
                '-i', row['samplingProfile'], *options])],
                stdout=report, stderr=subprocess.STDOUT, timeout=30, check=True)


class DesktopBrowser:
    def __init__(self, suite, state, command, seconds):
        self.suite, self.state = suite, state
        self.ident = suite.report['id']
        self.log = []
        self.deadline = time.monotonic() + seconds + 130
        self.result = None
        controller_command(state, shlex.join(['timeout', '-k', '5', str(seconds + 120), *command]),
                           ident=self.ident)

    def read(self, suffix):
        path = self.state['directory'] + '/' + self.ident + suffix
        return self.suite.command(['/system/bin/sh', '-c',
            'if test -f "$1"; then cat "$1"; fi', 'fixture', path], quiet=True)

    def ready(self, text, timeout=90):
        deadline = min(self.deadline, time.monotonic() + timeout)
        while True:
            self.log = [self.read('.log')]
            if text in self.log[0]:
                return
            result = self.read('.exit')
            if result:
                self.log = [self.read('.log')]
                raise AssertionError('Browser exited with ' + result.strip() + ': ' + self.log[0])
            assert time.monotonic() < deadline, self.log[0]
            # Bounded state wait: exact browser endpoint, not a warmup delay.
            threading.Event().wait(.1)

    def completed(self, expected=0, timeout=30):
        deadline = min(self.deadline, time.monotonic() + timeout)
        while self.result is None:
            value = self.read('.exit')
            if value:
                self.result = int(value)
                break
            assert time.monotonic() < deadline, 'Owned desktop browser did not exit'
            # EVENT_WAIT: controller's completion receipt for this command.
            threading.Event().wait(.1)
        self.log = [self.read('.log')]
        if expected is not None:
            assert self.result == expected, self.log[0]

    def close(self):
        self.completed(expected=None, timeout=max(1, self.deadline-time.monotonic()))
        self.suite.report['servers'].append(dict(commandId=self.ident, log=''.join(self.log),
                                                result=self.result))


def display_clocks(client):
    snapshot = client.call('list_displays')
    return dict(generatedAtMillis=snapshot.get('generatedAtMillis'), error=snapshot.get('catalogError'),
                displays=[{key: display.get(key) for key in ('id', 'state', 'mode')}
                          for display in snapshot.get('displays', [])])


def run(args, server_url, mode, index, state, row=None):
    suite = Suite(args.output, None if state else args.build, executor=args.executor, session=state)
    profile = ('/home/' + state['user'] + '/.var/app/' + args.flatpak + '/cache/' if state
               else '/tmp/') + 'md-video-' + suite.report['id']
    worker = protocol = session = None
    if row is None:
        row = {}
    row.update(mode=mode, round=index, executor=suite.executor.mode, passed=False, profile=profile,
               browserArguments=args.browser_arg, **instrumentation(args, state))
    suite.report['browserVideo'] = row
    launch_started = time.monotonic()
    try:
        # Port zero enables Chromium's AutomationControlled mode. Observe the
        # ordinary browser instead; readiness still requires its own endpoint.
        options = ['--no-first-run', '--user-data-dir=' + profile,
                   '--remote-debugging-address=127.0.0.1', '--remote-debugging-port=' + str(port()),
                   '--window-size=1280,900', *args.browser_arg, 'about:blank']
        if state:
            wait_controller(state, user=True)
            launch = workload_launch(suite, args.store, 'label', state['id'])
            if args.idle_seconds:
                pid = launch['pid']
                idle = row['idle'] = {}
                with sample_profile(args, idle, pid, suite.report['id'] + '-idle', args.idle_seconds), observe_cpu(host) as cpu:
                    before = runtime_cpu(pid)
                    start = time.monotonic()
                    threading.Event().wait(args.idle_seconds)  # measurement interval
                    after = runtime_cpu(pid)
                    elapsed = time.monotonic()-start
                idle.update(seconds=elapsed, cpu=cpu, **thread_cost(pid, before, after, elapsed))
                launch_started = time.monotonic()
            worker = DesktopBrowser(suite, state, ['flatpak', 'run', args.flatpak, *options], args.seconds)
        else:
            suite.command(suite.guest(args.store, '--user', '0:0') + ['--', '/bin/mkdir', '-m', '0777', profile], quiet=True)
            launch = suite.guest(args.store, '--user', '2000:2000', '--env',
                'SHROOT_MACHINE_ENTRY=' + str(int(mode == 'lazy')), '--deadline-seconds', str(args.seconds+150))
            if args.statistics:
                launch += ['--statistics']
            if args.diagnostics:
                launch += ['--diagnostics']
            launch += ['--', args.chromium, '--headless', '--disable-gpu', *options]
            worker = Server(suite, launch, timeout=args.seconds+170)
        worker.ready('DevTools listening on ', timeout=90)
        row['browserReadySeconds'] = time.monotonic()-launch_started
        endpoint = re.search(r'DevTools listening on (ws://\S+)', ''.join(worker.log))[1]
        protocol = Protocol(endpoint)
        row['version'] = protocol.call('Browser.getVersion')
        row['graphics'] = protocol.call('SystemInfo.getInfo')
        row['initialTargets'] = protocol.call('Target.getTargets')['targetInfos']
        target = protocol.call('Target.createTarget', dict(url='about:blank'))['targetId']
        row['target'] = target
        session = protocol.call('Target.attachToTarget', dict(targetId=target, flatten=True))['sessionId']
        protocol.call('Page.enable', session=session)
        row['automationControlled'] = protocol.evaluate('navigator.webdriver', session)
        if getattr(args, 'url', None):
            protocol.call('Network.enable', session=session)
            protocol.call('Media.enable', session=session)
            protocol.call('Page.addScriptToEvaluateOnNewDocument', dict(source=LIVE_PROBE), session)
        if not state:
            launch = workload_launch(suite, args.store, 'program', args.chromium)
        pid = launch['pid']
        row['launch'] = launch
        row['hostDisplaysBefore'] = display_clocks(suite.client)
        navigated = time.monotonic()
        row['url'] = server_url
        protocol.call('Page.navigate', dict(url=server_url), session)
        protocol.call('Page.bringToFront', session=session)
        ready = wait_video(protocol, session)
        row['videoReadySeconds'] = time.monotonic()-navigated
        with sample_profile(args, row, pid, suite.report['id'], args.seconds), observe_cpu(host) as cpu:
            before = runtime_cpu(pid)
            first = require_same_video(ready, protocol.evaluate(SNAPSHOT, session))
            start = time.monotonic()
            latencies = []
            timeline = []
            row.update(before=first, timeline=timeline, inputRoundTripMs=latencies, cpu=cpu)
            for count in range(args.seconds):
                # Measurement pacing only, never a readiness assertion.
                threading.Event().wait(max(0, start+count-time.monotonic()))
                sent = time.monotonic()
                protocol.call('Input.insertText', dict(text='x'), session)
                value = require_same_video(first, protocol.evaluate(FRAME_SNAPSHOT, session))
                assert value['inputs'] == count+1, value
                latencies.append((time.monotonic()-sent)*1000)
                timeline.append(dict(seconds=sent-start, inputRoundTripMs=latencies[-1],
                                     video={key:item for key,item in value.items() if key != 'inputTimes'}))
            threading.Event().wait(max(0, start+args.seconds-time.monotonic()))
            last = require_same_video(first, protocol.evaluate(SNAPSHOT, session))
            elapsed = time.monotonic()-start
            after = runtime_cpu(pid)
        row['hostDisplaysAfter'] = display_clocks(suite.client)
        row.update(seconds=elapsed, before=first, after=last, cpu=cpu, **thread_cost(pid, before, after, elapsed),
                   frames=last['frames']-first['frames'], dropped=last['dropped']-first['dropped'],
                   inputRoundTripMs=latencies, inputMedianMs=statistics.median(latencies), timeline=timeline)
        assert not last['paused'] and not last['error'] and last['ready'] >= 3, last
        assert not any(value.get('advertisement') for value in
                       [first, last, *(item['video'] for item in timeline)]), 'Advertisement during measurement'
        assert last['presented']-first['presented'] > elapsed*10, (first,last,elapsed)
        row['screenshot'] = save_page(protocol, session, args.output, suite.report['id'])
        protocol.call('Browser.close')
        worker.completed(timeout=30)
        output = ''.join(worker.log)
        counters = [json.loads(value) for value in re.findall(r'^SVC_RUNTIME_STATS (.+)$', output, re.MULTILINE)]
        row['entryCounters'] = counters
        if args.statistics and mode == 'lazy' and not state:
            assert any(value['filteredCompleted'] for value in counters), 'No post-filter acceleration'
        if mode == 'base':
            assert not any(value['completed'] for value in counters), counters
        row['passed'] = suite.report['passed'] = True
        return row
    except Exception as error:
        row['error'] = repr(error)
        if protocol and session:
            try:
                row['failedPage'] = protocol.evaluate('({url:location.href,title:document.title,'
                    'visibility:document.visibilityState,focused:document.hasFocus(),'
                    'video:(()=>{try{return window.shrootSnapshot?.()??null}catch(e){return {snapshotError:String(e)}}})(),'
                    'playerError:String(document.getElementById("movie_player")?.getVideoStats?.()?.debug_error||"").slice(0,3000),'
                    'text:document.body?.innerText.slice(0,3000)})', session)
                row['screenshot'] = save_page(protocol, session, args.output, suite.report['id'])
            except Exception as observation_error:
                row['observationError'] = repr(observation_error)
        raise
    finally:
        try:
            try:
                if protocol:
                    row['browserEvents'] = list(protocol.events)
                    if state and worker and worker.result is None:
                        try:
                            protocol.call('Browser.close')
                        except Exception:
                            pass
                    protocol.close()
            finally:
                if worker:
                    worker.close()
                if state:
                    result = controller_command(state, shlex.join(['rm', '-rf', '--', profile]), wait=True)
                    assert result['exitCode'] == 0, result
                else:
                    suite.command(suite.guest(args.store, '--user', '0:0') + ['--', '/bin/rm', '-rf', '--', profile], quiet=True)
        except Exception as error:
            row['passed'] = suite.report['passed'] = False
            row['cleanupError'] = repr(error)
            raise
        finally:
            suite.finish()


@contextmanager
def video_page(url, video):
    if url:
        yield url
        return

    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            body, mime = (video, 'video/webm') if self.path == '/video.webm' else (PAGE, 'text/html')
            self.send_response(200)
            self.send_header('Content-Type', mime)
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *args):
            pass

    with http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler) as server:
        thread = threading.Thread(target=server.serve_forever)
        thread.start()
        try:
            yield f'http://127.0.0.1:{server.server_port}/'
        finally:
            server.shutdown()
            thread.join(10)
            assert not thread.is_alive()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--build', type=Path)
    parser.add_argument('--store')
    parser.add_argument('--desktop-session', type=Path, help='Retained installed_desktop session.json; uses its runtime')
    parser.add_argument('--flatpak', default='org.chromium.Chromium')
    parser.add_argument('--browser-arg', action='append', default=[],
                        help='Explicit diagnostic browser option, retained in the report')
    media = parser.add_mutually_exclusive_group(required=True)
    media.add_argument('--video', type=Path)
    media.add_argument('--url', help='Live HTTP(S) video page; retains advertisements and network effects')
    parser.add_argument('--chromium', default='/usr/lib/chromium/chromium')
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--seconds', type=int, default=45)
    parser.add_argument('--idle-seconds', type=int, default=0,
                        help='Sample the retained desktop before browser launch (0 disables)')
    parser.add_argument('--rounds', type=int, default=2)
    parser.add_argument('--statistics', action='store_true', help='Instrumented admission proof, not timing baseline')
    parser.add_argument('--diagnostics', action='store_true', help='Detailed runtime transitions, not timing baseline')
    observation = parser.add_mutually_exclusive_group()
    observation.add_argument('--session-stops', action='store_true',
                             help='Attribute traced stops throughout the selected Shroot process tree')
    observation.add_argument('--profile', action='store_true', help='Profile the selected intervals with simpleperf, not a timing baseline')
    observation.add_argument('--wait-profile', action='store_true',
                             help='Capture a bounded slice of supervisor wait4 results and ARM64 caller addresses')
    observation.add_argument('--wait-timeline', action='store_true',
                             help='Count supervisor CPU time, context switches and delivered child statuses together')
    parser.add_argument('--modes', nargs='+', choices=('base', 'lazy'),
                        help='Default: both for new runtimes; the recorded launch mode for a retained desktop')
    FixtureExecutor.add_argument(parser)
    # Suite inherits a retained session's identity; only an explicit CLI choice constrains it.
    parser.set_defaults(executor=None)
    args = parser.parse_args()
    if not 0 <= args.idle_seconds <= 120 or (args.idle_seconds and not args.desktop_session):
        parser.error('--idle-seconds requires a retained desktop and a duration of 0 to 120 seconds')
    state = None
    if args.desktop_session:
        if args.build or args.store:
            parser.error('A retained session supplies its own build and store')
        state = json.loads(args.desktop_session.read_text())
        assert not state.get('closed') and not state.get('headless'), 'A running GUI session is required'
        args.store = state['environment']['store']
    elif not args.build or not args.store:
        parser.error('Headless mode requires --build and --store')
    try:
        args.modes = measurement_modes(args.modes, state)
        runtime = instrumentation(args, state)
    except ValueError as error:
        parser.error(str(error))
    assert 10 <= args.seconds <= 120 and 1 <= args.rounds <= 5
    if args.url and not args.url.startswith(('https://', 'http://')):
        parser.error('--url requires HTTP(S)')
    video = args.video.read_bytes() if args.video else b''
    args.output.mkdir(parents=True, exist_ok=True)
    report = dict(videoSha256=hashlib.sha256(video).hexdigest() if args.video else None,
                  url=args.url, executor=args.executor,
                  **runtime, profile=args.profile, waitTimeline=args.wait_timeline, waitProfile=args.wait_profile,
                  sessionStops=args.session_stops,
                  samples=[], passed=False)
    try:
        with video_page(args.url, video) as url:
            for index in range(args.rounds):
                for mode in (args.modes if index%2 == 0 else reversed(args.modes)):
                    row = dict(mode=mode, round=index, passed=False)
                    report['samples'].append(row)
                    try:
                        run(args, url, mode, index, state, row)
                    except Exception as error:
                        row.setdefault('error', repr(error))
                        raise
                    report['executor'] = row['executor']
                    brief = {k:v for k,v in row.items() if k not in
                             ('idle','cpu','before','after','entryCounters','inputRoundTripMs','timeline','graphics','stopProcesses')}
                    if 'idle' in row:
                        brief['idle'] = {k: row['idle'][k] for k in ('seconds','supervisorPercent','processPercent')}
                    print('VIDEO_RESULT', json.dumps(brief), flush=True)
        report['passed'] = True
    finally:
        (args.output/'summary.json').write_text(json.dumps(report, indent=2)+'\n')


if __name__ == '__main__':
    main()
