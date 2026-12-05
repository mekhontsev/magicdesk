#!/usr/bin/env python3
"""Launch installer catalog entries without Desktop, on a private or selected display."""
import _bootstrap
import argparse
from magicdesk_executor import load_transport
from graphical_fixture import EntryPublication, FixtureCleanup, await_observation
import base64
import json
from pathlib import Path
import subprocess
import tempfile
import tomllib


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--names', nargs='+', required=True)
    parser.add_argument('--entry', help='Optional desktop-file basename filter')
    parser.add_argument('--lease', help='Retain an existing phone awake lease')
    parser.add_argument('--display', type=int, help='Use this connected non-phone display instead of creating one')
    args = parser.parse_args()
    build = Path(tempfile.mkdtemp(prefix='installer-graphics-', dir=_bootstrap.integration_build()))
    transport = load_transport()
    config = tomllib.loads((Path.home() / '.codex/config.toml').read_text())['mcp_servers']['magicdesk']
    client = transport.Client(config['url'], config['http_headers']['Authorization'].removeprefix('Bearer '), timeout=180)
    report = {'names': args.names, 'entryFilter': args.entry, 'checks': [], 'passed': False}
    cleanup = FixtureCleanup(report)
    display = lease = None
    owned_display = False
    sessions = []
    destination = build / 'report.json'

    def stop(session):
        if any(s['sessionId'] == session for s in client.call('graphics.list')['sessions']):
            try:
                client.call('graphics.stop', {'sessionId': session})
            except transport.ToolError:
                if any(s['sessionId'] == session for s in client.call('graphics.list')['sessions']):
                    raise
        wait('graphics_session_absent', sessionId=session)

    def wait(condition, **selection):
        # EVENT_WAIT: production observer state; timeout fails the selected launch.
        result = client.call('wait_for_state', {'condition': condition, 'timeoutMillis': 30000, **selection})
        assert result.get('matched'), result
        return result

    try:
        state = client.call('get_state')
        assert state['shell']['uid'] == 2000 and not state['workspaces'] and not state['graphics'], state
        report['app'] = state['app']
        if args.display is None:
            display = client.call('create_display', {'type': 'virtual', 'width': 1200, 'height': 800, 'densityDpi': 160})
            owned_display = True
        else:
            displays = client.call('list_displays')['displays']
            display = next((d for d in displays if d['id'] == args.display), None)
            assert display and not display['defaultDisplay'] and display['state'] == 2, displays
        report['display'] = display
        lease = client.call('device.keep_awake', {'durationMillis': 1800000,
                            **({'leaseId': args.lease} if args.lease else
                               {'displayId': display['id'] if owned_display else 0})})['leaseId']
        entries = []
        for name in args.names:
            catalog = client.call('list_desktop_entries', {'source': 'guest', 'query': '(' + name + ')', 'limit': 256})
            assert not catalog['truncated'], catalog
            selected = [e for e in catalog['entries'] if Path(e['desktopPath']).name.startswith('magicdesk-')
                        and (not args.entry or args.entry in Path(e['desktopPath']).name)]
            assert selected, catalog
            entries.extend(selected)
        for entry in entries:
            check = {'entry': entry, 'passed': False}
            publication = session = None
            try:
                publication = EntryPublication(client, entry['name'])
                client.call('launch_desktop_entry', {'source': 'guest', 'desktopPath': entry['desktopPath'],
                            'placement': 'display', 'displayId': display['id'], 'instance': 'new'})
                session = publication.wait()
                sessions.append(session)
                wait('graphics_ready', sessionId=session)
                if entry['graphics'] == {'protocol': 'x11', 'mode': 'desktop'}:
                    window = 0
                else:
                    window = next(w['windowId'] for w in wait('graphics_window_present', sessionId=session, parentWindowId=0)['session']['windows']
                                  if w['mapped'] and not w['parentWindowId'])
                hosts = wait('graphics_host_attached', sessionId=session, windowId=window, displayId=display['id'])['matchingHosts']
                assert len(hosts) == 1 and not hosts[0]['managed'], hosts
                assert hosts[0]['displayId'] == display['id'], hosts
                wait('app_ready', taskId=hosts[0]['taskId'], displayId=display['id'])

                def rendered():
                    snapshot = next(s for s in client.call('graphics.list')['sessions'] if s['sessionId'] == session)
                    assert not snapshot.get('error'), snapshot['error']
                    assert all(h['displayId'] == display['id'] for h in snapshot['hosts']), snapshot
                    if not any(h.get('content') and h['content']['width'] > 0 for h in snapshot['hosts']):
                        return None
                    capture = client.call_result('capture_screenshot', {'taskId': hosts[0]['taskId']})
                    data = base64.b64decode(next(c['data'] for c in capture['content'] if c['type'] == 'image'))
                    metrics = subprocess.run(['magick', 'png:-', '-crop', '1200x720+0+40',
                                              '-format', '%k ', '-write', 'info:', '-colorspace', 'HSL',
                                              '-channel', 'G', '-separate', '+channel', '-threshold', '2%',
                                              '-format', '%[fx:mean]', 'info:'],
                                             input=data, capture_output=True, check=True, timeout=20).stdout.split()
                    # Installer fixtures have colored icons/backgrounds; Android's
                    # grayscale starting placeholder must not count as client pixels.
                    return (data, snapshot) if int(metrics[0]) >= 32 and float(metrics[1]) > 0.0001 else None

                png, snapshot = await_observation(rendered, bool, 'client pixels')
                filename = 'installer-' + entry['name'].replace('/', '_') + '.png'
                (build / filename).write_bytes(png)
                check.update({'passed': True, 'snapshot': snapshot, 'capture': filename})
            except Exception as error:
                check['error'] = str(error)
                try:
                    check['graphics'] = client.call('graphics.list')
                except Exception as observation_error:
                    check['observationError'] = str(observation_error)
            finally:
                if session is None and publication is not None:
                    # A callback timeout does not cancel an accepted launcher.
                    # Retire only the session published for this exact entry.
                    with cleanup.step('recover pending session for ' + entry['name']):
                        pending = publication.current()
                        if pending is not None:
                            stop(pending)
                if session:
                    stop(session)
                    sessions.remove(session)
            report['checks'].append(check)
            destination.write_text(json.dumps(report, indent=2) + '\n')
            print(('PASS ' if check['passed'] else 'FAIL ') + entry['name'], flush=True)
        final = client.call('get_state')
        assert not final['workspaces'] and not final['homeLease'] and not final['graphics'], final
        report['passed'] = all(c['passed'] for c in report['checks'])
    finally:
        for session in sessions:
            with cleanup.step('stop ' + str(session)):
                stop(session)
        if lease and not args.lease:
            with cleanup.step('release awake lease'):
                client.call('device.release_awake', {'leaseId': lease})
        if display and owned_display:
            cleanup.display(client, display)
        cleanup.write(destination)
        print(destination, flush=True)
    return 0 if report['passed'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
