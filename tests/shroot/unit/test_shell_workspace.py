"""Run-local directories must never be mistaken for borrowed stores or reports."""
import json
from pathlib import Path
import shlex
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch
from urllib.error import HTTPError
from urllib.request import urlopen

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from fixture_cleanup import ReportedCleanup
from shell_workspace import console_workspace, shell_directory, shell_workspace
from test_magicdesk_library import catalog_workspace
import test_environment_cli as cli


class Client:
    def __init__(self, root):
        self.root = root
        self.uid = 2000
        self.closed = False
        self.commands = []
        self.fail = None

    def call(self, name, options):
        if name == 'console.open':
            assert options == {'backend': 'shell'}
            return {'sessionId': 'fixture'}
        assert options['sessionId'] == 'fixture'
        if name == 'console.close':
            self.closed = True
            return {}
        assert name == 'console.execute'
        cmd = shlex.split(options['command'])
        self.commands.append(cmd)
        code, output = 0, ''
        if cmd[0] == 'id':
            output = f'{self.uid}\n{self.root}\n'
        elif cmd[0] == 'mkdir':
            path = Path(cmd[-1])
            if path.exists(): code = 1
            else: path.mkdir(mode=0o700)
        elif cmd[0] == 'rm':
            if self.fail: raise self.fail
            Path(cmd[-1]).rmdir()
        else:
            raise AssertionError(cmd)
        return {'exitCode': code, 'output': output}


class ShellWorkspaceTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.client = Client(self.root)
        self.receipt = self.root / 'result.json'
        self.report = {}

    def workspace(self):
        return shell_workspace(self.client, self.report, 'case', self.receipt)

    def test_success_and_failure_remove_only_owned_root(self):
        sentinel = self.root / 'borrowed'
        sentinel.mkdir()
        for fail in (False, True):
            with self.subTest(fail=fail):
                self.set_expected_failure(fail)
                saved = json.loads(self.receipt.read_text())
                self.assertTrue(saved['workspaceRemoved'] and saved['consoleClosed'])
                self.assertFalse(Path(saved['directory']).exists())
                self.assertTrue(sentinel.is_dir())
                if fail: self.assertEqual(saved['failure'], 'workload')

    def set_expected_failure(self, fail):
        from contextlib import nullcontext
        with self.assertRaisesRegex(ValueError, 'workload') if fail else nullcontext():
            with self.workspace() as (session, directory):
                self.assertEqual('fixture', session)
                self.assertEqual(self.root, Path(directory).parent)
                if fail: raise ValueError('workload')

    def test_collision_is_not_ownership(self):
        marker = '0' * 32
        old = self.root / ('md-case-' + marker)
        old.mkdir()
        with patch('shell_workspace.uuid.uuid4') as uuid:
            uuid.return_value.hex = marker
            with self.assertRaises(RuntimeError), self.workspace():
                self.fail('collision admitted')
        self.assertTrue(self.client.closed and old.is_dir())
        self.assertNotIn('rm', [cmd[0] for cmd in self.client.commands])

    def test_invalid_identity_or_directory_makes_no_changes(self):
        for uid, path in [(0, '/tmp'), (2000, '/'), (2000, '/tmp/../borrowed'), (2000, 'relative')]:
            with self.subTest(uid=uid, path=path):
                self.client.uid, self.client.root = uid, path
                with self.assertRaises(RuntimeError), self.workspace():
                    self.fail('invalid executor admitted')
                self.assertTrue(self.client.closed)
                self.assertEqual({'id'}, {cmd[0] for cmd in self.client.commands})

    def test_cleanup_failure_still_closes_console_persists_evidence_and_preserves_primary(self):
        self.client.fail = OSError('unlink refused')
        with self.assertRaisesRegex(ValueError, 'primary') as raised:
            with self.workspace():
                raise ValueError('primary')
        self.assertIn('unlink refused', str(raised.exception.__notes__))
        saved = json.loads(self.receipt.read_text())
        self.assertTrue(saved['consoleClosed'])
        self.assertFalse(saved['workspaceRemoved'] or saved['passed'])

    def test_reusable_workspace_transfers_only_after_success(self):
        def execute(text):
            result = self.client.call('console.execute', dict(sessionId='fixture', command=text))
            if result['exitCode']: raise RuntimeError(result)
            return result['output']
        with shell_directory(execute, ReportedCleanup({}), 'import', retain_on_success=True) as first:
            self.assertTrue(Path(first).is_dir())
        self.assertTrue(Path(first).is_dir())
        with self.assertRaises(OSError):
            with shell_directory(execute, ReportedCleanup({}), 'import', retain_on_success=True) as second:
                raise OSError('incomplete import')
        self.assertFalse(Path(second).exists())
        self.assertTrue(Path(first).is_dir())

    def test_unavailable_owner_retains_workspace_without_hiding_primary(self):
        cleanup = ReportedCleanup(self.report)
        owner = Mock(side_effect=OSError('owner query failed'))
        with self.assertRaisesRegex(ValueError, 'workload') as raised:
            try:
                with console_workspace(self.client, cleanup, 'case', can_remove=owner):
                    raise ValueError('workload')
            finally:
                cleanup.write(self.receipt)
        saved = json.loads(self.receipt.read_text())
        self.assertIn('owner query failed', str(raised.exception.__notes__))
        self.assertTrue(saved['workspaceRetained'] and saved['consoleClosed'])
        self.assertFalse(saved['workspaceRemoved'] or saved['passed'])
        self.assertTrue(Path(saved['directory']).is_dir())
        self.assertNotIn('rm', [cmd[0] for cmd in self.client.commands])


class CatalogCleanupTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.receipt = Path(tmp.name) / 'result.json'
        self.console = Client(Path(tmp.name))
        self.cancel = Mock()
        self.report = {'passed': True, 'workspaceRemoved': False}

    def finish(self, active):
        def dispatch(name, options):
            if name == 'guest.cancel':
                return self.cancel(options['operationId'])
            return self.console.call(name, options)
        cleanup = ReportedCleanup(self.report)
        try:
            with catalog_workspace(Mock(call=dispatch), cleanup, 'shell') as (_, root, owners):
                owners.update(active)
        finally:
            cleanup.write(self.receipt)

    def test_all_confirmed_can_release_workspace(self):
        self.cancel.return_value = {'state': 'cancelled'}
        self.finish({'first', 'second'})
        self.assertTrue(json.loads(self.receipt.read_text())['workspaceRemoved'])
        self.assertEqual(2, self.cancel.call_count)
        self.assertFalse(Path(self.report['directory']).exists())
        self.assertTrue(self.console.closed)

    def test_failed_cancel_does_not_skip_other_launch_or_delete_store(self):
        self.cancel.side_effect = [OSError('first unavailable'), {'state': 'completed'}]
        with self.assertRaisesRegex(RuntimeError, 'first unavailable'):
            self.finish({'first', 'second'})
        saved = json.loads(self.receipt.read_text())
        self.assertEqual(['first'], saved['remainingOperations'])
        self.assertFalse(saved['passed'] or saved['workspaceRemoved'])

        self.assertTrue(Path(saved['directory']).is_dir())
        self.assertTrue(self.console.closed)

    def test_unknown_start_is_not_proof_of_idle(self):
        self.report['startUnconfirmed'] = True
        with self.assertRaisesRegex(RuntimeError, 'No operation receipt'):
            self.finish(set())
        self.assertTrue(Path(self.report['directory']).is_dir())
        self.assertTrue(self.console.closed)
        self.assertFalse(json.loads(self.receipt.read_text())['passed'])

    def test_unlink_exit_failure_still_closes_transport(self):
        self.console.fail = OSError('unlink failed')
        with self.assertRaisesRegex(RuntimeError, 'unlink failed'):
            self.finish(set())
        self.assertTrue(self.console.closed)
        saved = json.loads(self.receipt.read_text())
        self.assertFalse(saved['passed'] or saved['workspaceRemoved'])

class EnvironmentCliTest(unittest.TestCase):
    def test_primary_failure_releases_lease_and_removes_only_confirmed_workspace(self):
        for unknown in (None, 'holdUnconfirmed', 'commandUnconfirmed'):
            with self.subTest(unknown=unknown), tempfile.TemporaryDirectory() as tmp:
                state = Client(Path(tmp))
                def call(name, args=None):
                    if name == 'get_state':
                        return dict(shell={'uid': 2000}, workspaces=[], graphics=[], app={}, device={})
                    return state.call(name, args)
                client = Mock(call=call)
                client.awake.return_value.close.side_effect = OSError('release failed')
                def exercise(client, args, cleanup, console, directory):
                    if unknown: cleanup.report[unknown] = True
                    raise ValueError('workload')
                with patch.object(sys, 'argv', ['driver']), patch.object(cli, 'exercise', exercise), \
                        patch.object(cli, 'connect', return_value=(client, None)), \
                        patch.object(cli._bootstrap, 'integration_build', return_value=Path(tmp)), \
                        self.assertRaisesRegex(ValueError, 'workload') as failure:
                    cli.main()
                client.awake.return_value.close.assert_called_once_with()
                report = json.loads(next(Path(tmp).glob('*.json')).read_text())
                self.assertTrue(report['consoleClosed'])
                self.assertEqual(unknown is not None, Path(report['directory']).exists())
                self.assertIn('release failed', str(failure.exception.__notes__))
                self.assertFalse(report['passed'])

    def test_busy_store_uses_exact_request_and_releases_after_failed_assertion(self):
        def call(name, args):
            if name == 'console.open': return dict(sessionId='held')
            if name == 'console.close': return {}
            url = shlex.split(args['command'])[-1]
            with self.assertRaises(HTTPError) as error:
                urlopen(url + '-foreign', timeout=5)
            self.assertEqual(404, error.exception.code)
            error.exception.close()
            with urlopen(url, timeout=5) as response:
                self.assertEqual(b'released\n', response.read())
            return dict(exitCode=0)
        for error, expected in ((ValueError('busy assertion'), ValueError), ('(errno=2)', AssertionError)):
            with self.subTest(error=error):
                client = Mock(call=Mock(side_effect=call))
                cleanup = ReportedCleanup({})
                guest = Mock(side_effect=error) if isinstance(error, Exception) else Mock(return_value=error)
                with self.assertRaises(expected):
                    cli.verify_busy(client, cleanup, '/owned', 'env', guest)
                self.assertFalse(cleanup.report['holdUnconfirmed'])
                self.assertEqual(('console.close', {'sessionId': 'held'}), client.call.call_args.args)

    def test_guest_exiting_before_rendezvous_is_not_a_busy_store(self):
        client = Mock()
        client.call.side_effect = [dict(sessionId='held'), dict(exitCode=7), {}]
        cleanup = ReportedCleanup({})
        guest = Mock()
        with self.assertRaisesRegex(AssertionError, 'exitCode'):
            cli.verify_busy(client, cleanup, '/owned', 'env', guest)
        guest.assert_not_called()
        self.assertFalse(cleanup.report['holdUnconfirmed'])
