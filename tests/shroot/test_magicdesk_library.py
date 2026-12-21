#!/usr/bin/env python3
"""Qualify the APK catalog adapter using the shared native client fixture."""
import _bootstrap
import argparse
from contextlib import contextmanager
from fixture_cleanup import ReportedCleanup
from pathlib import Path
import shlex
from mcp_client import wait_guest
from client_fixture import archive_fixture
from magicdesk_executor import mcp_connection
from shell_workspace import console_workspace


@contextmanager
def catalog_workspace(client, cleanup, backend):
    active = set()
    report = cleanup.report

    def idle():
        if report.get('startUnconfirmed'):
            raise RuntimeError('No operation receipt for the last start; workspace retained')
        return not active

    with console_workspace(client, cleanup, 'catalog', can_remove=idle, backend=backend) as (console, root):
        try:
            yield console, root, active
        finally:
            for identity in sorted(active):
                with cleanup.step('cancel ' + identity):
                    value = client.call('guest.cancel', dict(operationId=identity))
                    wait_guest(client, value, 90)
                    active.remove(identity)
            report['remainingOperations'] = sorted(active)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('build', type=Path)
    parser.add_argument('--executor', choices=('shell', 'app'), required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--remote', type=Path, help='Paired MagicDesk remote MCP profile')
    parser.add_argument('--keep-awake', action='store_true', help='Hold an already unlocked phone during the test')
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    archive = args.output / 'rootfs.tar.gz'
    archive_fixture(args.build, archive)
    report = dict(executor=args.executor, operations=[], passed=False)
    cleanup = ReportedCleanup(report)
    try:
        with mcp_connection(args.remote, keep_awake=args.keep_awake) as (client, transport):
            state = client.call('get_state', retry=True)
            report.update(app=state['app'], device=state['device'])
            with catalog_workspace(client, cleanup, args.executor) as (console, root, active):
                exercise(client, transport, console, root, active, archive, report)
                report['passed'] = True
    finally:
        cleanup.write(args.output / 'result.json')
    print('PASS catalog: install, metadata, exit status, backup/restore, cancellation and exact stop')


def exercise(client, transport, console, root, active, archive, report):
    library = root + '/library'
    selection = dict(backend=report['executor'], library=library)

    def command(*words):
        result = client.call('console.execute', dict(sessionId=console, command=shlex.join(words)))
        assert result['exitCode'] == 0, result
        return result['output']

    def start(*arguments):
        print('RUN ' + ' '.join(arguments), flush=True)
        report['startUnconfirmed'] = True
        value = client.call('guest.start', dict(selection, arguments=list(arguments)))
        active.add(value['operationId'])
        report['startUnconfirmed'] = False
        assert value['executorUid'] == report['workspaceUid'], value
        return value

    def finish(value, code=0):
        value = wait_guest(client, value, 90)
        active.remove(value['operationId'])
        report['operations'].append(value)
        assert value['exitCode'] == code, value
        return value

    def call(*arguments, code=0):
        return finish(start(*arguments), code)

    def catalog():
        return client.call('guest.list', selection)['environments']

    label = command('cat', '/proc/self/attr/current').rstrip('\0\n')
    if report['executor'] == 'shell':
        assert label == 'u:r:shell:s0', label
    else:
        assert 'untrusted_app' in label, label
    remote = root + '/rootfs.tar.gz'
    transport.upload(client, archive, remote, console_session_id=console)
    try:
        catalog()
    except transport.ToolError as failure:
        assert library in str(failure) and 'errno=2' in str(failure), failure
    else:
        raise AssertionError('A missing explicitly selected library must not list as empty')
    command('test', '!', '-e', library)
    call('install', remote, '--rootfs', '--name', 'first')
    first, = catalog()
    call('exec', 'first', '--', '/bin/client-guest', 'resolver', '192.0.2.53')
    call('exec', 'first', '--env', "LIBSHROOT_TEST=retained ' value", '--',
         '/bin/client-guest', "spaces ' ; $(false)")
    call('exec', 'first', '--', '/bin/client-guest', 'exit42', code=42)
    call('dns', 'first', '192.0.2.1', '--replace')
    backup = root + '/backup.tar.zst'
    call('backup', 'first', backup)
    call('restore', backup, '--name', 'restored')
    restored = next(v for v in catalog() if v['name'] == 'restored')
    assert restored['id'] != first['id'] and restored['store'] != first['store']
    # Android DNS policy writes a comment before the nameserver lines.
    exported = root + '/restored-etc'
    command('shroot', 'export-tree', restored['store'], '/etc', exported)
    resolver = command('cat', exported + '/resolv.conf')
    assert [line for line in resolver.splitlines() if not line.startswith('#')] == ['nameserver 192.0.2.1'], resolver
    call('exec', 'restored', '--', '/bin/client-guest', 'exit42', code=42)

    def hold():
        return wait_guest(client, start('exec', 'first', '--', '/bin/client-guest', 'hold'), 90,
                          until=lambda v: v['state'] == 'running' and v['output'] == 'ready\n')

    def launches():
        return [v['launchId'] for v in client.call('guest.launches', dict(selection, name='first'))['launches']]

    one = hold()
    first_id, = launches()
    two = hold()
    both = launches()
    assert len(both) == 2 and first_id in both, both
    second_id, = set(both) - {first_id}
    cancelled = wait_guest(client, client.call('guest.cancel', dict(operationId=one['operationId'])), 90)
    active.remove(cancelled['operationId'])
    report['operations'].append(cancelled)
    assert launches() == [second_id]
    client.call('guest.stop', dict(selection, name='first', launchId=second_id))
    stopped = wait_guest(client, two, 90)
    active.remove(stopped['operationId'])
    report['operations'].append(stopped)
    assert launches() == []
    assert next(v for v in catalog() if v['name'] == 'first') == first
    call('remove', 'first')
    call('remove', 'restored')
    call('prune')
    assert catalog() == []


if __name__ == '__main__':
    main()
