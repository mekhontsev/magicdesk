"""Mountpoint rollback is based on the successful mkdir, not on finding a store."""
import importlib
from pathlib import Path
import sys
import subprocess
import tempfile
import unittest
from unittest.mock import Mock, patch

import _bootstrap


class GraphicalFixtureCleanupTest(unittest.TestCase):
    def test_recipe_cleanup_never_stops_guest_started_by_another_client(self):
        import test_recipe_graphics as driver
        import json
        with tempfile.TemporaryDirectory() as root:
            suite = Mock(runner='/runner', image='/image', base='/scratch',
                         entry_options=[], report={'id': 'our-run', 'cases': []})
            suite.image_command.side_effect = lambda *args: ['/image', *args]
            suite.stdout.return_value = '[Desktop Entry]\nX-MagicDesk-Graphics=x11\nExec=mousepad %F\n'
            client = suite.client
            started = False
            events = []
            def command(argv, **kwargs):
                line = argv[-1] if argv[:2] == ['/system/bin/sh', '-c'] else ' '.join(argv)
                if 'launches' in line and started:
                    return json.dumps(dict(label='unrelated', launchId='peer'))
                if '/image stop' in line:
                    events.append(line)
                if 'cat' in line and '.exit' in line: return '143\n'
                return ''
            suite.command.side_effect = command
            def call(method, args=None):
                nonlocal started
                if method == 'get_state':
                    return dict(readiness=dict(interactive=True, deviceLocked=False), homeLease={}, workspaces=[])
                if method == 'device.keep_awake': return dict(leaseId='borrowed')
                if method == 'create_display': return dict(id=8, uniqueId='ours')
                if method == 'graphics.start': return dict(sessionId='graphics')
                if method == 'graphics.execute':
                    started = True
                    raise ValueError('lost launch acknowledgement')
                if method == 'graphics.list': return dict(sessions=[dict(sessionId='graphics')])
                if method == 'wait_for_state':
                    return dict(matched=True, session=dict(executorUid=2000, serverUid=12345))
                events.append(method)
                return {}
            client.call.side_effect = call
            wrappers = []
            suite.upload.side_effect = lambda path, target: wrappers.append(path.read_text()) if target.endswith('/shroot') else None
            with patch.object(sys, 'argv', ['test', 'build', 'store', '--output', root, '--lease', 'borrowed',
                                           '--entry', 'mousepad-x11']), patch.object(driver, 'Suite', return_value=suite), \
                    patch.object(driver, 'compile_recipe'), patch.object(driver.subprocess, 'check_output', return_value='recipe'), \
                    patch.object(driver.time, 'monotonic', side_effect=range(0, 10000, 10)):
                self.assertEqual(1, driver.main())
            self.assertIn('SHROOT_GUEST_LABEL=our-run', wrappers[0])
            self.assertEqual(['graphics.stop', 'remove_display'], events)
            self.assertIn('lost launch acknowledgement', suite.report['cases'][0]['error'])
            suite.finish.assert_called_once()

    def test_lost_start_and_guest_stop_failure_do_not_strand_independent_resources(self):
        from installed_desktop import start_owned_session, stop_owned_resources
        state = dict(id='isolated', runner='shroot', environment=dict(store='/guest'),
                     display=dict(id=8, uniqueId='ours'), awakeLease='own-lease')
        client = Mock()
        client.call.side_effect = OSError('lost start acknowledgement')
        with self.assertRaises(OSError):
            start_owned_session(client, state, dict(name='Weston'))
        def call(tool, args=None):
            if tool == 'graphics.list':
                return dict(sessions=[dict(name='Weston isolated', sessionId='wanted'),
                                      dict(name='Weston concurrent', sessionId='other')])
            if tool == 'list_displays': return dict(displays=[state['display']])
            if tool == 'wait_for_state': return dict(matched=True)
            if tool == 'get_state': return dict(automationAwake=dict(leaseId='own-lease'))
        client.call.side_effect = call
        shell = Mock(side_effect=OSError('registry unavailable'))
        with self.assertRaisesRegex(RuntimeError, 'registry unavailable'):
            stop_owned_resources(client, shell, state)
        shell.assert_called_once_with('shroot launches /guest')
        client.call.assert_any_call('graphics.stop', dict(sessionId='wanted'))
        client.call.assert_any_call('remove_display', dict(displayId=8, uniqueId='ours'))
        client.call.assert_any_call('device.release_awake', dict(leaseId='own-lease'))
        self.assertEqual(1, len(state['resourceCleanupErrors']))
        self.assertEqual('wanted', state['sessionId'])

    def test_unconfirmed_session_does_not_claim_recycled_display_or_replacement_lease(self):
        from installed_desktop import stop_owned_resources
        state = dict(id='run', runner='shroot', environment=dict(store='/guest'),
                     graphicsLaunchName='KWin run', display=dict(id=8, uniqueId='ours'), awakeLease='old')
        client = Mock()
        replies = {'graphics.list': dict(sessions=[]), 'list_displays': dict(displays=[dict(id=8, uniqueId='new')]),
                   'get_state': dict(automationAwake=dict(leaseId='new'))}
        client.call.side_effect = lambda tool: replies[tool]
        with self.assertRaisesRegex(RuntimeError, 'Unconfirmed graphics launch'):
            stop_owned_resources(client, lambda _: '', state)
        self.assertEqual(['graphics.list', 'list_displays', 'get_state'], [c.args[0] for c in client.call.call_args_list])

    def test_render_policy_lease_handles_absence_collision_and_dangling_links(self):
        from test_render import SAVE_POLICY, RESTORE_POLICY
        with tempfile.TemporaryDirectory() as tmp:
            policy = Path(tmp, 'render-node')
            save = ['sh', '-ec', SAVE_POLICY, 'save', str(policy)]
            restore = ['sh', '-ec', RESTORE_POLICY, 'restore', str(policy)]
            for original in ('absent', 'file', 'dangling'):
                with self.subTest(original=original):
                    if original == 'file':
                        policy.write_text('old')
                    elif original == 'dangling':
                        policy.symlink_to('unavailable')
                    subprocess.run(save, check=True)
                    self.assertFalse(policy.is_symlink() or policy.exists())
                    policy.write_text('fixture policy')
                    self.assertNotEqual(0, subprocess.run(save, capture_output=True).returncode)
                    self.assertEqual('fixture policy', policy.read_text())
                    subprocess.run(restore, check=True)
                    if original == 'dangling':
                        self.assertEqual(Path('unavailable'), policy.readlink())
                        self.assertFalse(Path(tmp, 'unavailable').exists())
                    elif original == 'file':
                        self.assertEqual('old', policy.read_text())
                    else:
                        self.assertFalse(policy.exists() or policy.is_symlink())
                    policy.unlink(missing_ok=True)

    def test_kwin_rebuild_cannot_export_or_admit_previous_adaptation(self):
        import test_kwin_binary_module as driver
        retained = '/scratch/oci-services-' + 'b' * 32
        for busy, reuse in ((False, True), (True, True), (False, False)):
            with self.subTest(busy=busy, reuse=reuse), tempfile.TemporaryDirectory() as tmp:
                with patch.object(driver, 'Path', side_effect=lambda value: Path(tmp) / value):
                    suite = Mock(base='/scratch/fresh', runner='shroot', report={'id':'current'})
                    (Path(tmp) / 'build/kwin-binary-module/steamos').mkdir(parents=True)
                    suite.installed_environment.return_value = {'launches':['busy'] if busy else [], 'store':'store'}
                    calls = []
                    work = retained if reuse else suite.base
                    def command(argv, **kw):
                        self.assertNotIn(['rm', '-rf', suite.base], calls, 'executor cwd already removed')
                        calls.append(argv)
                        return ''
                    suite.command.side_effect = command
                    with patch.object(driver, 'Suite', return_value=suite), patch.object(driver, 'retained_directory',
                            return_value=retained), patch.object(sys, 'argv', ['test','--directory',retained] if reuse else ['test']), \
                            patch.object(driver.subprocess, 'check_output',
                                return_value='--- a/src/backends/wayland/wayland_backend.cpp'):
                        if busy:
                            with self.assertRaisesRegex(AssertionError, 'running'): driver.main()
                        else:
                            driver.main()
                    downloads = [call.args[0] for call in suite.download.call_args_list]
                    if busy:
                        self.assertFalse(downloads)
                        self.assertFalse(any(retained in arg for row in calls for arg in row))
                    else:
                        self.assertEqual([work + '/module-result.json'], downloads)
                        self.assertTrue(any(row[:2] == ['rm','-f'] and work + '/adapt-result.json' in row
                                            and work + '/module-result.json' in row for row in calls))
                    suite.finish.assert_called_once()

    def test_retained_kwin_workspace_must_be_a_marked_sibling_for_this_executor(self):
        from kwin_workspace import retained_directory
        for parent in ('/data/local/tmp/magicdesk/cache/tmp', '/data/user/0/pkg/cache/tmp'):
            suite = Mock(base=parent + '/oci-services-' + 'a' * 32)
            valid = parent + '/oci-services-' + 'b' * 32
            for invalid in (suite.base, '/elsewhere/' + Path(valid).name, valid + '/sub', valid + '/',
                            parent + '/oci-services-not-a-run', parent + '/other-' + 'b' * 32):
                with self.assertRaises(ValueError):
                    retained_directory(suite, invalid, 'adapt-result.json')
            suite.command.assert_not_called()
            self.assertEqual(valid, retained_directory(suite, valid, 'adapt-result.json'))
            self.assertEqual([valid, valid + '/adapt-result.json'], suite.command.call_args.args[0][-2:])
            suite.command.side_effect = OSError('missing marker')
            with self.assertRaisesRegex(OSError, 'missing marker'):
                retained_directory(suite, valid, 'adapt-result.json')

    def test_preflight_failure_does_not_try_to_compare_a_missing_home_snapshot(self):
        for name, argv in (("test_kwin_binary_desktop", ["--directory", "/private/oci-services-" + "a" * 32]),
                           ("test_weston_child_desktop", ["--name", "guest"])):
            with self.subTest(driver=name):
                driver = importlib.import_module(name)
                suite = Mock(base="/private/work", report={"id": "run42", "consoleId": 7})
                suite.installed_environment.side_effect = OSError("store unavailable")
                def call(what, *args):
                    self.assertEqual("console.execute", what, "no HOME snapshot was acquired")
                    return {"exitCode": 0, "output": ""}
                suite.client.call.side_effect = call
                with patch.object(sys, "argv", [name, *argv]), patch.object(driver, "Suite", return_value=suite), \
                        patch.object(Path, "write_text"):
                    with self.assertRaisesRegex(OSError, "store unavailable"):
                        driver.main()
                suite.finish.assert_called_once()

    def test_remove_only_own_target_and_finish_on_failure(self):
        class Failure(Exception):
            pass

        for name, argv in (("test_render", ["build", "store"]),
                           ("test_weston_child_guard", ["--name", "guest"]),
                           ("test_weston_child_desktop", ["--name", "guest"])):
            driver = importlib.import_module(name)
            for collision in (True, False):
                with self.subTest(driver=name, collision=collision):
                    suite = Mock(base="/private/work", runner="runner", report={"id": "run42"})
                    suite.kernel_profile.options = []
                    suite.installed_environment.return_value = {"store": "store", "launches": []}
                    suite.client.call.side_effect = lambda what, *args: (
                        {"homeLease": None} if what == "get_state" else {"exitCode": 0, "output": ""})
                    created, removed = [], []

                    retired = False
                    def command(args, **kwargs):
                        nonlocal retired
                        self.assertFalse(retired, 'command in removed executor cwd')
                        if args == ['rm', '-rf', suite.base]:
                            retired = True
                        if "/bin/mkdir" in args:
                            self.assertTrue(args[-1].endswith("-run42"))
                            self.assertNotIn("-p", args)
                            if collision:
                                raise Failure("already exists")
                            created.append(args[-1])
                        if "--bind" in args:
                            raise Failure("guest command")
                        if "/bin/rmdir" in args:
                            removed.append(args[-1])
                        return ""

                    suite.command.side_effect = command
                    with patch.object(sys, "argv", [name, *argv]), patch.object(driver, "Suite", return_value=suite), \
                            patch.object(driver, "stop_owned_resources", create=True):
                        with self.assertRaisesRegex(Failure, "already exists" if collision else "guest command"):
                            driver.main()
                    self.assertEqual(created, removed)
                    self.assertEqual(len(removed), 0 if collision else 1)
                    suite.finish.assert_called_once()
