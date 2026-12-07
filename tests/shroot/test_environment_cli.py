#!/usr/bin/env python3
"""Installed named-environment CLI, actual UID 2000, no Termux execution or Desktop."""
import _bootstrap
import argparse
import errno
from fixture_cleanup import ReportedCleanup
from magicdesk_executor import connect
from shell_workspace import console_workspace
import json
from pathlib import Path
import shlex
import threading
import http.server
import uuid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--apk', type=Path)
    parser.add_argument('--images', nargs='+', default=['alpine:3.23', 'debian:trixie-slim'])
    parser.add_argument('--dns', default='system', help='Explicit fixture DNS policy, never changes Android DNS')
    args = parser.parse_args()
    build = _bootstrap.integration_build()
    client, transport = connect(timeout=600, request_timeout=600)
    tag = uuid.uuid4().hex
    report = {'id': tag, 'checks': [], 'passed': False}
    cleanup = ReportedCleanup(report)
    lease = None
    try:
        if args.apk:
            report['update'] = transport.update(client, args.apk, 'guest-manager-' + tag)
        state = client.call('get_state')
        assert state['shell']['uid'] == 2000
        assert not state['workspaces'] and not state['graphics']
        report['app'], report['device'] = state['app'], state['device']
        lease = client.call('device.keep_awake', {'durationMillis': 1800000})['leaseId']
        report['leaseId'] = lease
        with console_workspace(client, cleanup, 'environment-cli',
                               can_remove=lambda: not (report.get('commandUnconfirmed')
                                                       or report.get('holdUnconfirmed'))) as (console, directory):
            exercise(client, args, cleanup, console, directory, lease)
            report['passed'] = True
    finally:
        if lease:
            with cleanup.step('release awake lease'):
                client.call('device.release_awake', {'leaseId': lease})
        path = build / ('environment-cli-' + tag + '.json')
        cleanup.write(path)
        print(str(path), flush=True)


def exercise(client, args, cleanup, console, directory, lease):
    report = cleanup.report
    def command(argv, success=True):
        text = shlex.join(['timeout', '480', *map(str, argv)])
        report['commandUnconfirmed'] = True
        result = client.call('console.execute', {'sessionId': console, 'command': text})
        report['commandUnconfirmed'] = False
        report['checks'].append({'command': text, **result})
        print(result['output'], end='', flush=True)
        assert (result['exitCode'] == 0) == success, result
        return result['output']

    def guest(*argv, success=True):
        return command(['env', 'SHROOT_LIBRARY=' + directory + '/library',
                        'shroot', *argv], success=success)

    command(['mkdir', '-p', directory + '/rw', directory + '/ro'])
    guest('--help')
    resolver = [] if args.dns == 'preserve' else [
        '--replace-resolver', command(['magicdesk', 'linux', 'dns', '--print', args.dns])]
    names = []
    for index, image in enumerate(args.images):
        client.call('device.keep_awake', {'durationMillis': 1800000, 'leaseId': lease})
        name = 'linux-' + str(index)
        guest('install', image, '--name', name, *resolver)
        names.append(name)
        output = guest('exec', name, '--', '/bin/sh', '-c',
                       'set -eu\ntest "$(id -u)" = 0\nmkdir -p /mnt /media\n'
                       'printf private >/tmp/manager-value\ncat /etc/os-release\n')
        assert 'ID=' in output
        guest('exec', name, '--bind', directory + '/rw', '/mnt', '--bind-ro', directory + '/ro', '/media',
              '--', '/bin/sh', '-c', 'set -eu\nprintf attached >/mnt/value\n'
              'if printf forbidden >/media/value; then exit 90; fi\nprintf "PASS binds\\n"')
        assert command(['cat', directory + '/rw/value']) == 'attached'
        guest('login', name, '--', '/bin/sh', '-c', 'test "$(cat /tmp/manager-value)" = private')
        guest('run', name, '--', '/bin/sh', '-c', 'test "$(cat /tmp/manager-value)" = private')
        inspected = json.loads(guest('inspect', guest('path', name).strip()))
        assert inspected['kind'] == 'instance' and inspected['guestUsers'] == 1
    guest('install', args.images[0], '--name', 'independent', *resolver)
    names.append('independent')
    guest('exec', 'independent', '--', '/bin/sh', '-c', 'test ! -e /tmp/manager-value')
    guest('install', args.images[0], '--name', 'independent', *resolver, success=False)
    assert {entry['name'] for entry in json.loads(guest('list'))} == set(names)
    verify_busy(client, cleanup, directory, names[0], guest)
    guest('backup', names[0], directory + '/backup.tar.zst')
    guest('restore', directory + '/backup.tar.zst', '--name', 'restored')
    restored = json.loads(guest('inspect', guest('path', 'restored').strip()))
    assert not restored['sources']
    for name in names:
        guest('remove', name)
    guest('prune')
    guest('exec', 'restored', '--', '/bin/sh', '-c', 'test "$(cat /tmp/manager-value)" = private')
    guest('remove', 'restored')
    guest('prune')
    assert json.loads(guest('list')) == []


def verify_busy(client, cleanup, directory, name, guest):
    observed, release = threading.Event(), threading.Event()
    matched = False
    rendezvous = '/hold/' + uuid.uuid4().hex
    class Hold(http.server.BaseHTTPRequestHandler):
        timeout = 10
        def do_GET(self):
            nonlocal matched
            if self.path != rendezvous:
                self.send_error(404)
                return
            matched = True
            observed.set()
            # EVENT_WAIT: release after verifying the busy store, or fail the request.
            if not release.wait(90):
                self.send_error(504)
                return
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b'released\n')
        def log_message(self, *unused):
            pass

    held = []
    with http.server.HTTPServer(('127.0.0.1', 0), Hold) as server:
        holding = client.call('console.open', {'backend': 'shell'})['sessionId']
        def hold():
            try:
                text = shlex.join(['timeout', '120', 'env', 'SHROOT_LIBRARY=' + directory + '/library',
                                   'shroot', 'exec', name, '--', 'wget', '-qO-',
                                   'http://127.0.0.1:' + str(server.server_port) + rendezvous])
                held.append(client.call('console.execute', {'sessionId': holding, 'command': text}))
            except Exception as error:
                held.append(error)
            finally:
                observed.set()
        serving = threading.Thread(target=server.serve_forever)
        worker = threading.Thread(target=hold)
        try:
            serving.start()
            worker.start()
            # EVENT_WAIT: request arrival proves ownership; an early guest exit fails immediately.
            assert observed.wait(90) and matched, held
            for operation in (('remove', name), ('backup', name, directory + '/busy.tar.zst')):
                output = guest(*operation, success=False)
                assert f'(errno={errno.EBUSY})' in output, output
        finally:
            release.set()
            if worker.ident is not None:
                with cleanup.step('finish held guest'):
                    worker.join(150)
                    if worker.is_alive(): raise TimeoutError('Held guest did not finish')
            if serving.ident is not None:
                with cleanup.step('stop rendezvous server'):
                    server.shutdown()
                    serving.join()
            with cleanup.step('close holding console'):
                client.call('console.close', {'sessionId': holding})
            cleanup.report['holdUnconfirmed'] = (worker.ident is not None
                and (worker.is_alive() or not held or not isinstance(held[0], dict)))
    assert held and isinstance(held[0], dict) and held[0]['exitCode'] == 0, held
    cleanup.report['busyStore'] = held[0]


if __name__ == '__main__':
    main()
