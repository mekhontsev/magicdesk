#!/usr/bin/env python3
"""Native diagnostic evidence must not inherit console preview truncation."""
import _bootstrap
import argparse
import json
from pathlib import Path
import re
import shlex
import shutil
import socket
import subprocess
import tempfile
import threading
import time
import unittest
from unittest import mock

from magicdesk_executor import MagicDeskExecutor
from app_files import AppFiles
from fixture_executor import FixtureExecutor, bounded_shell


class CapturedCommands(unittest.TestCase):
    def test_preexisting_workspace_is_never_admitted(self):
        client = mock.Mock()
        client.call.side_effect = [dict(app={}, device={}), dict(sessionId='transport'), {}]
        with tempfile.TemporaryDirectory() as tmp:
            tag = 'f' * 32
            home = Path(tmp)
            root = home / 'cache' / 'tmp' / ('catalog-' + tag)
            root.mkdir(parents=True)
            marker = root / 'borrowed'
            marker.touch()
            def launch(owner, command, timeout):
                if command.startswith('printf'):
                    return dict(exitCode=0, output='/data/fixture-home')
                value = subprocess.run(['sh', '-c', command.replace('/data/fixture-home', shlex.quote(tmp))],
                                       capture_output=True, text=True)
                return dict(exitCode=value.returncode, output=value.stderr)
            with mock.patch('magicdesk_executor.uuid.uuid4', return_value=mock.Mock(hex=tag)), \
                    mock.patch('app_files.AppFiles'), mock.patch.object(MagicDeskExecutor, '_app_command', launch):
                with self.assertRaisesRegex(RuntimeError, 'exitCode'):
                    MagicDeskExecutor(client, None, home, 'app', 'catalog')
            self.assertTrue(marker.is_file())
            self.assertEqual(('console.close', {'sessionId': 'transport'}), client.call.call_args.args)

    def test_invalid_workspace_prefix_opens_no_console(self):
        client = mock.Mock()
        client.call.return_value = dict(app={}, device={})
        with tempfile.TemporaryDirectory() as tmp, self.assertRaises(ValueError):
            MagicDeskExecutor(client, None, tmp, 'shell', '../outside')
        client.call.assert_called_once_with('get_state')

    def test_app_command_exit_is_data_but_driver_and_receipt_failures_are_not(self):
        for success, driver_code in ((True, 0), (True, 1), (False, 0), (False, 1)):
            with self.subTest(success=success, driver_code=driver_code), tempfile.TemporaryDirectory() as tmp:
                owner = self.executor(Path(tmp))
                owner.lock, owner.active, owner.receipts = threading.Lock(), set(), []
                owner.config, owner.server, owner.closed, owner.files = None, 'magicdesk', False, mock.Mock()
                def driver(argv, **kwargs):
                    out = Path(argv[argv.index('--output') + 1])
                    identity = argv[argv.index('--run-id') + 1]
                    out.mkdir()
                    report = dict(runId=identity, finished=True, success=success, uid=10050, selinux='u:r:untrusted_app:s0',
                                  nativeLibraryDir='/apk', commands=[dict(name='shell', completed=True, exitCode=7)])
                    (out / (identity + '.json')).write_text(json.dumps(report))
                    (out / (identity + '-shell.log')).write_text('guest output')
                    return subprocess.CompletedProcess(argv, driver_code, 'PASS main MagicDesk process retained', '')
                with mock.patch('magicdesk_executor.subprocess.run', side_effect=driver):
                    if success and driver_code == 0:
                        self.assertEqual(dict(exitCode=7, output='guest output'), owner._app_command('unused', 20))
                    else:
                        with self.assertRaises(RuntimeError):
                            owner._app_command('unused', 20)
                        owner.files.command.assert_not_called()

    def test_stream_start_failure_cancels_accept_without_waiting_for_a_peer(self):
        executor = self.executor(Path('/unused'))
        executor._shell_command = mock.Mock(side_effect=RuntimeError('launch failed'))
        started = time.monotonic()
        with self.assertRaisesRegex(RuntimeError, 'launch failed'):
            executor.execute('unused', 10, on_line=self.fail)
        self.assertLess(time.monotonic() - started, 5)
        executor._shell_command.assert_called_once()

    def test_stream_delivers_only_authenticated_lines(self):
        for authenticated in (False, True):
            with self.subTest(authenticated=authenticated):
                executor = self.executor(Path('/unused'))
                lines = []

                def send(command, timeout):
                    port = int(re.search(r'127\.0\.0\.1 (\d+)', command)[1])
                    with socket.create_connection(('127.0.0.1', port)) as connection:
                        token = re.search(r'printf %s ([0-9a-f]{64})', command) if authenticated else None
                        connection.sendall((token[1].encode() if token else b'0' * 64) + b'one\ntail')
                    return dict(exitCode=7, output='')

                executor._shell_command = send
                if authenticated:
                    self.assertEqual(7, executor.execute('unused', on_line=lines.append)['exitCode'])
                    self.assertEqual(['one\n', 'tail'], lines)
                else:
                    with self.assertRaisesRegex(IOError, 'peer'):
                        executor.execute('unused', on_line=lines.append)
                    self.assertEqual([], lines)

    def test_android_host_tools_remain_on_the_selected_device(self):
        executor = self.executor(Path('/unused'))
        for mode in ('shell', 'app'):
            executor.mode = mode
            self.assertEqual(executor.host_tool('time'), '/system/bin/time')
            self.assertEqual(executor.host_tool('taskset'), '/system/bin/taskset')
        executor.client.call.assert_not_called()

    def test_capture_survives_removing_the_workload_root(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / 'evidence'
            output.mkdir()
            root = Path(directory) / 'workload'
            root.mkdir()
            executor = self.executor(output)
            executor.root = executor.directory = str(root)

            def command(text, timeout=120):
                result = subprocess.run(['sh', '-c', text], capture_output=True, text=True, timeout=timeout)
                return dict(exitCode=result.returncode, output=result.stdout + result.stderr)

            executor._shell_command = command
            executor._transport_command = command
            executor.download = shutil.copyfile
            result = executor.execute('cd / && rm -rf -- ' + shlex.quote(str(root)) + '; printf cleaned', capture=True)
            self.assertEqual(result, dict(exitCode=0, output='cleaned'))
            self.assertFalse(root.exists())
            self.assertEqual(list(Path(directory).iterdir()), [output])

    def test_packaged_alias_checks_exact_elf_before_admission(self):
        import hashlib
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / 'md-sockets-test'
            source.write_bytes(b'\x7fELFfixture')
            executor = self.executor(Path(directory))
            executor.mode, executor.libraries = 'app', '/apk/lib'
            executor.executables = {}
            executor.files = AppFiles(executor.client, console='retained-app-console')
            executor.files.command = mock.Mock(return_value=dict(output=hashlib.sha256(source.read_bytes()).hexdigest() + '  file'))
            executor.files.transfer = mock.Mock()
            name = 'libshroot_guest_prepared_sockets_test.so'
            executor.upload(source, '/owned/driver', packaged_name=name)
            self.assertEqual(executor.native_path('/owned/driver'), '/apk/lib/' + name)
            executor.files.transfer.assert_not_called()
            source.write_bytes(b'\x7fELFchanged')
            with self.assertRaisesRegex(RuntimeError, 'exact build'):
                executor.upload(source, '/owned/other', packaged_name=name)
            self.assertNotIn('/owned/other', executor.executables)
            with self.assertRaises(ValueError):
                executor.upload(source, '/owned/other', packaged_name='../invalid')
            executor.files.close()
            executor.client.call.assert_not_called()

    def test_deadline_wrapper_keeps_the_executor_cancellation_owner(self):
        command = "sh -c 'printf ready; wait'"
        for mode in FixtureExecutor.choices:
            executor = mock.Mock(mode=mode)
            with self.subTest(mode=mode):
                expected = command if mode == 'local' else 'timeout -k 5 30 ' + command
                self.assertEqual(bounded_shell(executor, command, 30, kill_after=5), expected)
                with self.assertRaises(argparse.ArgumentTypeError):
                    bounded_shell(executor, command, 0)

    def executor(self, output):
        executor = object.__new__(MagicDeskExecutor)
        executor.mode, executor.root, executor.output = 'shell', '/owned fixture', output
        executor.console = 'console'
        executor.client = mock.Mock()
        executor.client.call.return_value = dict(exitCode=7, output='preview')
        executor._transport_command = mock.Mock()
        return executor

    def test_full_output_preserves_exit_status_and_runs_once(self):
        with tempfile.TemporaryDirectory() as directory:
            executor = self.executor(Path(directory))
            payload = b'begin\n' + b'x' * 500000 + b'\nPASS middle\n' + b'y' * 500000 + b'\nend\n'
            executor.download = mock.Mock(side_effect=lambda remote, local: local.write_bytes(payload))
            result = executor.execute('test --diagnostics', capture=True)
            self.assertEqual(result, dict(exitCode=7, output=payload.decode()))
            executor.client.call.assert_called_once()
            self.assertIn('test --diagnostics', executor.client.call.call_args.args[1]['command'])
            executor._transport_command.assert_called_once()
            self.assertEqual(next(Path(directory).glob('*.log')).read_bytes(), payload)

    def test_download_failure_cleans_remote_without_reexecution(self):
        executor = self.executor(Path('/unused'))
        executor.download = mock.Mock(side_effect=OSError('transfer failed'))
        with self.assertRaisesRegex(OSError, 'transfer failed'):
            executor.execute('test', capture=True)
        executor.client.call.assert_called_once()
        executor._transport_command.assert_called_once()

    def test_app_keeps_its_existing_full_log_transport(self):
        executor = self.executor(Path('/unused'))
        executor.mode = 'app'
        executor._app_command = mock.Mock(return_value=dict(exitCode=0, output='complete'))
        self.assertEqual(executor.execute('test', 45, capture=True)['output'], 'complete')
        executor._app_command.assert_called_once_with('test', 45)
        executor.client.call.assert_not_called()

    def test_shell_deadline_is_scoped_for_plain_and_captured_commands(self):
        for capture in (False, True):
            with self.subTest(capture=capture), tempfile.TemporaryDirectory() as directory:
                executor = self.executor(Path(directory))
                executor.client.timeout, executor.client.request_timeout = 270, 240
                executor.download = mock.Mock(side_effect=lambda remote, local: local.write_text('complete'))
                with mock.patch('magicdesk_executor.time.monotonic', return_value=100):
                    executor.execute('long workload', 1245, capture=capture)
                self.assertEqual(executor.client.call.call_args.kwargs,
                                 dict(deadline=1345, request_timeout=1245))
                self.assertEqual((executor.client.timeout, executor.client.request_timeout), (270, 240))
                executor.client.call.assert_called_once()

    def test_shell_transport_timeout_does_not_replay(self):
        executor = self.executor(Path('/unused'))
        executor.client.call.side_effect = TimeoutError('command outcome unknown')
        with self.assertRaises(TimeoutError):
            executor.execute('long workload', 1245)
        executor.client.call.assert_called_once()

    def test_invalid_shell_deadline_is_rejected_before_launch(self):
        for capture in (False, True):
            with self.subTest(capture=capture):
                executor = self.executor(Path('/unused'))
                with self.assertRaises(argparse.ArgumentTypeError):
                    executor.execute('true', 0, capture=capture)
                executor.client.call.assert_not_called()
                executor._transport_command.assert_not_called()

    def test_selected_connection_reaches_initial_app_launch(self):
        client = mock.Mock()
        client.call.side_effect = [dict(app={}, device={}), dict(sessionId='selected-console')]
        observed = []

        def launch(executor, command, timeout):
            observed.append((executor.config, executor.server, executor.console))
            return dict(exitCode=0, output='/data/user/0/package/files\n')

        with tempfile.TemporaryDirectory() as output, \
                mock.patch('magicdesk_executor.connect', return_value=(client, mock.Mock())) as connect, \
                mock.patch('app_files.AppFiles'), \
                mock.patch.object(MagicDeskExecutor, '_app_command', launch):
            executor = FixtureExecutor.connect(output, 'app', config=Path('/selected/config'), server='selected')
        connect.assert_called_once_with(Path('/selected/config'), 'selected')
        self.assertEqual(observed, [(Path('/selected/config'), 'selected', 'selected-console')] * 2)
        self.assertEqual(executor.mode, 'app')

    def test_close_releases_both_consoles_after_cancellation_failure(self):
        executor = self.executor(Path('/unused'))
        executor.closed = False
        executor.files = mock.Mock()
        executor.cancel = mock.Mock(side_effect=RuntimeError('cancellation failed'))
        with self.assertRaisesRegex(RuntimeError, 'cancellation failed'):
            executor.close()
        executor.files.close.assert_called_once()
        self.assertEqual(executor.client.call.call_args.args,
                         ('console.close', dict(sessionId='console')))
        self.assertTrue(executor.closed)
        executor.close()
        executor.cancel.assert_called_once()


if __name__ == '__main__':
    unittest.main()
