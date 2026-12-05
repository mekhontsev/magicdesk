#!/usr/bin/env python3
"""MIT-SHM through the production routed admission, without Desktop or a host window."""
import _bootstrap
import argparse
from pathlib import Path
import shlex
import subprocess
import tempfile
from test_oci_services import Suite
from graphical_recipe import compile_recipe, recipe_command
from graphical_fixture import FixtureCleanup


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('build', type=Path)
    parser.add_argument('store')
    parser.add_argument('--installed', action='store_true', help='Use the installed APK runtime and shell launcher')
    args = parser.parse_args()
    suite = Suite(args.build, None if args.installed else args.build)
    client = suite.client
    target_created = False
    target = '/tmp/md-mitshm-' + suite.report['id']
    prefix = [suite.runner, '--store', args.store, '--user', '0:0']
    cleanup = FixtureCleanup(suite.report)
    name = 'MIT-SHM ' + suite.report['id']
    try:
        before = client.call('get_state')
        suite.command(prefix + ['--', '/bin/mkdir', target])
        target_created = True
        suite.command(suite.image_command('export-tree', args.store, '/usr/share/X11/xkb', suite.base + '/xkb'))
        suite.upload((_bootstrap.SHROOT_TESTS / 'mitshm_guest.py'), suite.base + '/test.py')
        suite.upload(args.build / 'md-await-exit', suite.base + '/await')
        with tempfile.TemporaryDirectory() as directory:
            wrapper = Path(directory) / 'shroot'
            wrapper.write_text('#!/system/bin/sh\nexec ' + shlex.join([suite.runner,
                '--deadline-seconds', '90', '--bind-ro', suite.base, target]) + ' "$@"\n')
            suite.upload(wrapper, suite.base + '/shroot')
        suite.chmod('700', suite.base + '/shroot', suite.base + '/await')
        classes = args.build / 'recipe-classes'
        suite.report['connectionSourceHashes'] = compile_recipe(classes)
        session = cleanup.start_session(client, dict(protocol='x11', backend='shell', connection='routed',
            name=name, keyboardDirectory=suite.base + '/xkb'))
        suite.report['sessionId'] = session
        ready = client.call('wait_for_state', dict(condition='graphics_ready', sessionId=session, timeoutMillis=30000))
        assert ready['matched'] and ready['session']['executorUid'] == 2000
        assert ready['session']['serverUid'] not in (0, 2000)
        for mode in ('resources', 'plain'):
            log = suite.base + '/' + suite.report['id'] + '-' + mode + '.log'
            receipt = log + '.exit'
            case = dict(name=mode, logPath=log, passed=False)
            suite.report['cases'].append(case)
            # The plain case exercises ordinary X11 admission without the preface.
            # Its modern FD operations do not use the virtual SysV broker.
            program = 'exec unshare -i python3 ' + shlex.quote(target + '/test.py')
            if mode == 'plain':
                program += ' --fd-only'
            recipe = subprocess.check_output(['java', '-cp', str(classes),
                'io.github.mekhontsev.magicdesk.GraphicalRecipe', 'routed', 'x11', args.store,
                '/', program, '0:0'], text=True, timeout=20)
            if mode == 'plain':
                recipe = recipe.replace('--socket-resource-', '--socket-')
            launch = '{ ' + recipe_command(recipe, suite.base)
            launch += '; result=$?; printf "%s\\n" "$result" > ' + shlex.quote(receipt) + '; } > ' + shlex.quote(log) + ' 2>&1'
            client.call('graphics.execute', dict(sessionId=session, command=launch))
            suite.command([suite.base + '/await', receipt], timeout=110)
            output = case['log'] = suite.command(['cat', log])
            lines = set(output.splitlines())
            assert 'PASS MIT-SHM: AttachFd and CreateSegment' in lines, output
            if mode == 'resources':
                assert 'PASS MIT-SHM: swapped replay and abrupt client teardown' in lines, output
                assert 'PASS MIT-SHM: real pixels, private IPC namespace, readonly rejection, invalid IDs, RMID and pixmap lifetime' in lines, output
            case['passed'] = True
        after = client.call('get_state')
        assert before['homeLease'] == after['homeLease'] and before['workspaces'] == after['workspaces']
        suite.report['passed'] = True
    finally:
        for case in suite.report['cases']:
            if 'log' not in case:
                with cleanup.step('collect ' + case['name'] + ' log'):
                    case['log'] = suite.command(['cat', case['logPath']])
        cleanup.stop_sessions(client)
        if target_created:
            with cleanup.step('remove owned guest directory'):
                suite.command(prefix + ['--', '/bin/rmdir', target])
        cleanup.finish(suite.finish)


if __name__ == '__main__':
    main()
