#!/usr/bin/env python3
"""Bounded shell command in MagicDesk's real Zygote identity, never in run-as."""
import _bootstrap
import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import shlex
import time
import urllib.error
import uuid
from mcp_client import DISCONNECTED
from fixture_executor import deadline_seconds
from magicdesk_executor import connect, PACKAGE, PRIVATE_DIRECTORY
from app_files import AppFiles


class LiveLog:
    """Publish complete lines while the service owns the final log."""
    def __init__(self, on_line):
        self.on_line = on_line
        self.offset = 0
        self.digest = hashlib.sha256()
        self.pending = b''

    def _deliver(self, data):
        lines = (self.pending + data).split(b'\n')
        self.pending = lines.pop()
        for line in lines:
            self.on_line(line.decode(errors='replace') + '\n')

    def observe(self, files, directory):
        path = shlex.quote(directory + '/shell.log')
        # A partial UTF-8 character or a line longer than a console reply
        # must not move the next offset past bytes we have not observed.
        try:
            result = files.command(f'if test -f {path}; then tail -c +{self.offset + 1} {path} | '
                                   'head -c 8192 | base64; fi')
        except DISCONNECTED:
            # Repeat the same byte range on the next observation.
            return
        chunk = base64.b64decode(''.join(result['output'].split()), validate=True)
        self.offset += len(chunk)
        self.digest.update(chunk)
        self._deliver(chunk)

    def finish(self, data):
        if len(data) < self.offset or hashlib.sha256(data[:self.offset]).digest() != self.digest.digest():
            raise ValueError('Live fixture output disagrees with final log')
        self._deliver(data[self.offset:])
        if self.pending:
            self.on_line(self.pending.decode(errors='replace'))


def collect_log(files, source, target, tail):
    # The service embeds a text tail, not necessarily the entire byte stream.
    # Reuse it only when the finalized file independently confirms every byte.
    if files.client.remote is not None and isinstance(tail, str):
        data = tail.encode()
        digest = files.command(shlex.join(['sha256sum', source]))['output'].split()
        if digest and digest[0] == hashlib.sha256(data).hexdigest():
            with target.open('xb') as stream:
                stream.write(data)
            return
    files.transfer(source, target)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    target = parser.add_mutually_exclusive_group()
    target.add_argument('--config', type=Path)
    target.add_argument('--remote', type=Path, help='Paired MagicDesk MCP profile')
    parser.add_argument('--server', default='magicdesk')
    parser.add_argument('--apk', type=Path)
    parser.add_argument('--output', type=Path, default=Path('build/guest-fixtures'))
    action = parser.add_mutually_exclusive_group(required=True)
    action.add_argument('--command')
    action.add_argument('--observe-run', help='Retrieve an exact existing run; never replay it')
    parser.add_argument('--deadline-seconds', type=deadline_seconds, default=60)
    parser.add_argument('--run-id', help='Caller-owned launch ID for targeted cancellation')
    parser.add_argument('--console-id', help='Borrow the fixture owner\'s transport console')
    args = parser.parse_args()
    if args.run_id and args.observe_run:
        parser.error('--run-id applies only to a new command')
    identity = args.observe_run or args.run_id or uuid.uuid4().hex
    if not re.fullmatch(r'[A-Za-z0-9_-]{1,64}', identity):
        parser.error('Invalid run ID')
    if args.observe_run and args.apk:
        parser.error('Observing a run must not replace its APK')
    client, transport = (connect(remote=args.remote, server=args.server) if args.remote
                         else connect(args.config, args.server))
    with client:
        args.output.mkdir(parents=True, exist_ok=True)
        if args.apk:
            transport.update(client, args.apk)
        session = args.console_id or client.call('console.open')['sessionId']
        try:
            files = AppFiles(client)
            try:
                home = files.command('printf %s "${MAGICDESK_ROOT:?}"')['output']
                run(client, session, files, home, identity, args.output, args.command, args.deadline_seconds,
                    observe=args.observe_run is not None, announce=lambda text: print(text, flush=True))
            finally:
                files.close()
        finally:
            if not args.console_id:
                client.call('console.close', dict(sessionId=session))


def run(client, session, files, home, identity, directory, command, timeout, *,
        observe=False, announce=lambda text: None, on_line=None):
    """Launch once and collect the exact service receipt over the owner's connection."""
    before = client.call('get_state', retry=True)
    remote = home + '/' + PRIVATE_DIRECTORY + '/runs/' + identity
    live = LiveLog(on_line) if on_line is not None else None
    directory.mkdir(parents=True, exist_ok=True)

    def download(relative, target):
        files.transfer(remote + '/' + relative, target)

    if not observe:
        argv = ['am', 'start-foreground-service', '-n', PACKAGE + '/.GuestFixtureService',
                '--es', 'operation', 'shell', '--es', 'runId', identity,
                '--ei', 'deadlineSeconds', str(timeout), '--es', 'command', command]
        # The inherited CLI channel is never stored in artifacts or output.
        try:
            started = client.call('console.execute', dict(sessionId=session,
                command=shlex.join(argv) + ' --es endpoint "$MAGICDESK_COMMAND_ENDPOINT" >/dev/null'))
        except urllib.error.HTTPError:
            raise
        except DISCONNECTED:
            # The service may already own the command. Only its exact receipt can resolve this.
            announce('Launch reply lost; observing app-owned shell runId=' + identity)
        else:
            if started['exitCode'] or 'Error' in started['output']:
                raise RuntimeError('Could not start the app-owned shell: ' + started['output'])
            announce('Started app-owned shell runId=' + identity)
    else:
        announce('Observing existing runId=' + identity)
    deadline = time.monotonic() + timeout + 180
    delay = 0.1
    while time.monotonic() < deadline:
        # Bounded observation of the atomic receipt, not a settling delay.
        try:
            observed = files.command(shlex.join(['cat', remote + '/result.json']), check=False)
        except DISCONNECTED:
            # This read is repeatable; the service launch above is not.
            observed = None
        if observed is not None and not observed['exitCode']:
            try:
                report = json.loads(observed['output'])
            except json.JSONDecodeError:
                snapshot = directory / (identity + '-observed.json')
                download('result.json', snapshot)
                report = json.loads(snapshot.read_text())
            assert report['runId'] == identity, 'Report identity mismatch'
            if report['finished']:
                (directory / (identity + '.json')).write_text(json.dumps(report, indent=2))
                for record in report['commands']:
                    assert record['name'] == 'shell', record['name']
                    collect_log(files, remote + '/shell.log', directory / (identity + '-shell.log'),
                                record.get('output'))
                    announce('shell exit=' + str(record.get('exitCode')))
                assert report['uid'] >= 10000 and 'untrusted_app' in report.get('selinux', ''), 'Wrong Android identity'
                assert report['buildId'] == before['app']['buildId'], 'Fixture APK mismatch'
                after = client.call('get_state', retry=True)
                assert after['app']['instanceId'] == before['app']['instanceId'], 'Main process restarted'
                announce('uid=' + str(report['uid']) + ' targetSdk=' + str(report['targetSdk'])
                      + ' selinux=' + report['selinux'].rstrip('\0'))
                announce('PASS main MagicDesk process retained during observation')
                if any(r.get('completed') is False for r in report['commands']):
                    raise TimeoutError('App command did not complete: ' + identity)
                if not report['success']:
                    raise RuntimeError(report.get('error', 'Fixture transport failed'))
                if live:
                    live.finish((directory / (identity + '-shell.log')).read_bytes())
                return report
            if live:
                live.observe(files, remote)
        time.sleep(delay)
        delay = min(1, delay * 1.5)
    raise TimeoutError('Unconfirmed fixture run: ' + identity + '; not replayed')


if __name__ == '__main__':
    main()
