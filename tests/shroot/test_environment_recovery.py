#!/usr/bin/env python3
"""Interrupt a real restore in a private library, verify owner loss, prune and retry."""
import argparse
from pathlib import PurePosixPath
import shlex
import subprocess
import time

import _bootstrap
from fixture_cleanup import ReportedCleanup
from graphical_fixture import await_observation
from magicdesk_executor import connect
from shell_workspace import shell_directory


def restore_pid(output, library, archive):
    arguments = 'library ' + library + ' restore ' + archive + ' interrupted'
    matches = []
    for line in output.splitlines():
        fields = line.split(None, 2)
        if (len(fields) == 3 and fields[0].isdecimal()
                and PurePosixPath(fields[1]).name == 'libshroot_guest_image.so'
                and (fields[2] == arguments or fields[2].endswith(' ' + arguments))):
            matches.append(int(fields[0]))
    if len(matches) > 1:
        raise RuntimeError(f'Ambiguous restore owner in the private library: {matches}')
    return matches[0] if matches else None


class Recovery:
    """Console, wake lease and command receipts belong to one running MagicDesk instance."""
    def __init__(self, client, cleanup, borrowed_lease=None):
        self.client, self.cleanup = client, cleanup
        self.borrowed_lease = borrowed_lease
        self.console = self.lease = self.operation = None
        self.uncertain = False

    def attach(self):
        args = {'durationMillis': 1800000}
        if self.borrowed_lease:
            args['leaseId'] = self.borrowed_lease
        self.lease = self.client.call('device.keep_awake', args)['leaseId']
        self.console = self.client.call('console.open', {'backend': 'shell'})['sessionId']

    def release(self):
        if self.console:
            with self.cleanup.step('close recovery console'):
                self.client.call('console.close', {'sessionId': self.console})
        if self.lease and not self.borrowed_lease:
            with self.cleanup.step('release recovery wake lease'):
                self.client.call('device.release_awake', {'leaseId': self.lease})

    def execute(self, command):
        reply = self.client.call('console.execute', {'sessionId': self.console, 'command': command})
        if reply['exitCode'] or reply.get('truncated'):
            raise RuntimeError(reply)
        return reply['output']

    def start(self, library, *arguments):
        self.uncertain = True
        value = self.client.call('guest.start', {'backend': 'shell', 'library': library, 'arguments': list(arguments)})
        self.operation = value['operationId']
        self.uncertain = False
        return value

    def finish(self, value, expected='completed'):
        deadline = time.monotonic() + 180
        while True:
            if value['operationId'] != self.operation:
                raise RuntimeError('Wrong guest operation receipt')
            if value['state'] in ('cancelled', 'failed', 'completed'):
                break
            if value['state'] != 'running':
                raise RuntimeError(f'Unknown guest operation state: {value}')
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError(value)
            # EVENT_WAIT: command output/exit revision; a timeout never cancels or restarts the job.
            value = self.client.call('guest.status', {'operationId': self.operation,
                'afterRevision': value['revision'], 'timeoutMillis': min(10000, max(1, int(remaining * 1000)))})
        self.operation = None
        if expected is not None and value['state'] != expected:
            raise RuntimeError(value)
        return value

    def cancel(self, expected):
        return self.finish(self.client.call('guest.cancel', {'operationId': self.operation}), expected)

    def helper(self, library, archive):
        # Inspect only; never signal a PID sampled from ps. Require the native library argv,
        # not a shell or another program with the operation mentioned in its command line.
        output = self.execute("set -o pipefail; ps -u 2000 -w -o PID,ARGS | "
                              "awk '$2 ~ /(^|\\/)libshroot_guest_image[.]so$/ { print }'")
        return restore_pid(output, library, archive)

    def restart(self, before, resolved, transport):
        self.uncertain = True
        try:
            self.execute(shlex.join(['am', 'force-stop', before['package']]))
        except (transport.ToolError, OSError):
            pass  # The old service can disappear before delivering its reply. Never replay the stop.
        subprocess.run(['am', 'start', '-n', resolved], check=True, timeout=20)
        after = self.client.call('get_state', retry=True)
        if after['app']['instanceId'] == before['instanceId'] or after['shell']['uid'] != 2000:
            raise RuntimeError('MagicDesk Shell did not restart in a new instance')
        # Old IDs are not capabilities in the new process. Keep the directory until
        # the held operation's native helper is independently observed gone.
        self.console = self.lease = self.operation = None
        self.attach()
        return after['app']


def exercise(client, transport, archive, kill_app, cleanup, borrowed_lease=None):
    before = client.call('get_state')
    if before['shell']['uid'] != 2000:
        raise RuntimeError('This qualification requires the Shell executor at UID 2000')
    if kill_app and (borrowed_lease or before['workspaces'] or before['graphics'] or before['homeLease']
            or before['runtime']['selfTestRunning'] or before['runtime']['terminalSessions']
            or client.call('console.list')['sessions']):
        raise RuntimeError('Full process-death qualification requires an idle MagicDesk')
    baseline = client.call('guest.list', {'backend': 'shell'})['environments']
    report = cleanup.report
    report.update(before=before['app'], archive=archive, interruption='app' if kill_app else 'operation')
    run = Recovery(client, cleanup, borrowed_lease)
    try:
        run.attach()
        run.execute(shlex.join(['test', '-f', archive]))
        if kill_app:
            resolved = run.execute(shlex.join(['cmd', 'package', 'resolve-activity', '--brief',
                '-a', 'android.intent.action.MAIN', '-c', 'android.intent.category.LAUNCHER',
                '-p', before['app']['package']])).strip().splitlines()[-1]
            if not resolved.startswith(before['app']['package'] + '/'):
                raise RuntimeError('Cannot resolve MagicDesk launcher')
        library = None
        def can_remove():
            return not run.uncertain and run.operation is None and (
                library is None or run.helper(library, archive) is None)
        with shell_directory(run.execute, cleanup, 'recovery', can_remove=can_remove) as root:
            library = report['library'] = root + '/library'
            selection = {'backend': 'shell', 'library': library}
            def guest(*args):
                return run.finish(run.start(library, *args))

            try:
                restore = run.start(library, 'restore', archive, '--name', 'interrupted')
                def writer():
                    stage = run.execute('for d in ' + shlex.quote(library + '/instances')
                        + '/.md-image-*; do if test -d "$d"; then printf "%s\\n" "$d"; fi; done').strip()
                    if stage:
                        pid = run.helper(library, archive)
                        if pid is not None:
                            return pid
                    status = client.call('guest.status', {'operationId': restore['operationId']})
                    if status['state'] != 'running':
                        raise RuntimeError(f'Restore ended before interruption; use a larger backup: {status}')
                report['helperPid'] = await_observation(writer, bool, 'No live unpublished restore')
                if kill_app:
                    report['after'] = run.restart(before['app'], resolved, transport)
                else:
                    report['cancel'] = run.cancel('cancelled')
                await_observation(lambda: run.helper(library, archive), lambda pid: pid is None,
                                  'Restore helper outlived the operation owner')
                run.uncertain = False
                if client.call('guest.list', selection)['environments']:
                    raise RuntimeError('Interrupted restore already published an environment')
                guest('prune')
                report['retry'] = guest('restore', archive, '--name', 'interrupted')
                result = guest('exec', 'interrupted', '--', '/bin/sh', '-c', 'test -r /etc/os-release && echo RECOVERED')
                if 'RECOVERED' not in result['output'].splitlines():
                    raise RuntimeError(result)
                guest('remove', 'interrupted')
                guest('prune')
                if client.call('guest.list', {'backend': 'shell'})['environments'] != baseline:
                    raise RuntimeError('Default catalog changed during private recovery')
            finally:
                if run.operation and not run.uncertain:
                    with cleanup.step('cancel outstanding recovery operation'):
                        run.cancel(None)
                if run.operation or run.uncertain:
                    report.update(outstandingOperation=run.operation, outcomeUnconfirmed=True)
            report['passed'] = True
    finally:
        run.release()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--archive', required=True, help='Absolute Shell path to an existing Linux backup; read only')
    parser.add_argument('--lease', help='Renew the specified screen lease without releasing it (cancel mode only)')
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--kill-app', action='store_true', help='Force-stop MagicDesk; requires an idle phone')
    mode.add_argument('--cancel', action='store_true', help='Cancel only the exact restore; leave MagicDesk running')
    args = parser.parse_args()
    if not PurePosixPath(args.archive).is_absolute() or any(c in args.archive for c in '\r\n\0'):
        parser.error('--archive must be an absolute single-line path')
    client, transport = connect(timeout=180)
    receipt = _bootstrap.integration_build() / 'environment-recovery.json'
    cleanup = ReportedCleanup({'passed': False})
    try:
        exercise(client, transport, args.archive, args.kill_app, cleanup, args.lease)
    finally:
        cleanup.write(receipt)
    print('PASS interrupted restore, helper exit, prune, retry and private cleanup:', receipt, flush=True)


if __name__ == '__main__':
    main()
