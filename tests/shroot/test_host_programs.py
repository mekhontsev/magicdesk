#!/usr/bin/env python3
"""Qualify the installed console's program selection without a distribution."""
import argparse
from pathlib import Path
import shlex
import uuid

import _bootstrap
from fixture_cleanup import ReportedCleanup
from magicdesk_executor import mcp_connection
from shell_workspace import console_workspace


def exercise(client, transport, binary, backend, cleanup):
    report = cleanup.report
    with console_workspace(client, cleanup, 'host-exec', backend=backend,
                           can_remove=lambda: not report.get('running')) as (session, directory):
        def check(command, expected=0):
            report['running'] = command
            result = client.call('console.execute', dict(sessionId=session, command=command))
            del report['running']
            report['checks'].append(dict(command=command, **result))
            if result['exitCode'] != expected:
                raise AssertionError((backend, command, expected, result))
            return result['output'].strip()

        program = directory + '/probe'
        transport.upload(client, binary, program, console_session_id=session)
        check(shlex.join(['chmod', '700', program]))
        direct = shlex.join(['shroot', 'exec', '--host=direct', program, 'exit42'])
        check(direct, 42)
        check(f'(cd {shlex.quote(directory)} && ./probe fork-exec exit42)', 42)
        check('MAGICDESK_HOST=full ' + shlex.quote(program) + ' fork-exec exit42', 42)
        archive, restored = directory + '/archive.tar.zst', directory + '/restored'
        source = directory + '/native'
        check(shlex.join(['mkdir', source]))
        check(shlex.join(['cp', '-p', program, source + '/probe']))
        check(shlex.join(['shroot', 'backup', '--host', source, archive]))
        check(shlex.join(['shroot', 'restore', '--host', archive, restored]))
        check(shlex.join([restored + '/probe', 'fork-exec', 'exit42']), 42)
        for mode in ('--host', '--host=full'):
            launch = 'shroot exec ' + mode + ' '
            check(launch + shlex.quote(program) + ' fork-exec exit42', 42)
            check(launch + '"$SHELL" -c ' + shlex.quote(
                'test -z "${MAGICDESK_EXEC_ROOT+x}" && ' + shlex.quote(program) + ' fork-exec exit42'), 42)
        if backend == 'app':
            check(shlex.join([program, 'tree-native-exec', directory]))
            check(shlex.join([program, 'native-follow']), 42)

        alias = directory + '/with spaces'
        check(shlex.join(['ln', '-s', program, alias]))
        for command, name in [('probe', 'probe'), (shlex.quote(alias), alias),
                              ("exec -a 'other name' probe", 'other name')]:
            args = shlex.join(['native-check', name, '--help', '', "spaces ' ; $(false)"])
            result = check(f'PATH={shlex.quote(directory)}:$PATH NATIVE_CHECK=host "$SHELL" -c '
                           + shlex.quote(command + ' ' + args), 42)
            if result.split()[-1] != str(report['workspaceUid']):
                raise AssertionError((backend, result))

        # An unavailable loader must not affect system, packaged or Shell programs.
        missing = 'MAGICDESK_GUEST_LIBRARIES=' + shlex.quote(directory) + ' '
        check(missing + '/system/bin/id -u')
        check(missing + 'curl --version')
        check(missing + shlex.quote(program) + ' exit42', 126 if backend == 'app' else 42)
        check(shlex.join(['chmod', '600', program]))
        check(direct, 126)
        check(shlex.quote(program) + ' exit42', 126)
        report['passed'] = True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('binary', type=Path, help='Shroot ARM64 client-guest test executable')
    parser.add_argument('--backend', choices=['app', 'shell'], action='append')
    args = parser.parse_args()
    binary = args.binary.resolve(strict=True)
    with mcp_connection(keep_awake=True) as (client, transport):
        for backend in args.backend or ['app', 'shell']:
            tag = uuid.uuid4().hex
            receipt = _bootstrap.integration_build() / f'host-exec-{backend}-{tag}.json'
            cleanup = ReportedCleanup(dict(id=tag, backend=backend, app=client.call('get_state')['app'],
                                           passed=False, checks=[]))
            try:
                exercise(client, transport, binary, backend, cleanup)
            finally:
                print('Report:', receipt, flush=True)
                cleanup.write(receipt)


if __name__ == '__main__':
    main()
