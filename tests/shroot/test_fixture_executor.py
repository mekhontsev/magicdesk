#!/usr/bin/env python3
"""Native diagnostic evidence must not inherit console preview truncation."""
import _bootstrap
import argparse
import base64
import hashlib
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

import fixture_app
from magicdesk_executor import MagicDeskExecutor
from app_files import AppFiles
from fixture_executor import FixtureExecutor, bounded_shell


class CapturedCommands(unittest.TestCase):
    def test_lost_launch_reply_observes_only_the_original_service_run(self):
        state = dict(app=dict(buildId='apk', instanceId='process'))
        for receipt in ('job', 'other'):
            with self.subTest(receipt=receipt), tempfile.TemporaryDirectory() as directory:
                client, files = mock.Mock(), mock.Mock()
                client.call.side_effect = [state, BrokenPipeError(), state]
                report = dict(runId=receipt, finished=True, commands=[dict(name='shell', exitCode=1)],
                              buildId='apk', uid=10050, selinux='u:r:untrusted_app:s0', targetSdk=35, success=True)
                files.command.return_value = dict(exitCode=0, output=json.dumps(report))
                args = (client, 'owner', files, '/app', 'job', Path(directory), 'false', 60)
                if receipt == 'job':
                    self.assertEqual(fixture_app.run(*args), report)
                else:
                    with self.assertRaisesRegex(AssertionError, 'identity mismatch'):
                        fixture_app.run(*args)
                self.assertEqual([c.args[0] for c in client.call.call_args_list].count('console.execute'), 1)
                self.assertIn('/runs/job/result.json', files.command.call_args.args[0])

    def test_disconnected_receipt_read_does_not_relaunch_the_command(self):
        client = mock.Mock()
        client.call.return_value = dict(app=dict(buildId='apk', instanceId='process'), exitCode=0, output='')
        report = dict(runId='job', finished=True, commands=[dict(name='shell', exitCode=1)],
                      buildId='apk', uid=10050, selinux='u:r:untrusted_app:s0', targetSdk=35, success=True)
        files = mock.Mock()
        files.command.side_effect = [BrokenPipeError(), dict(exitCode=0, output=json.dumps(report))]
        with tempfile.TemporaryDirectory() as directory, mock.patch('fixture_app.time.sleep'):
            result = fixture_app.run(client, 'owner', files, '/app', 'job', Path(directory), 'false', 60)
        self.assertEqual(result, report)
        self.assertEqual([c.args[0] for c in client.call.call_args_list].count('console.execute'), 1)
        self.assertEqual(files.command.call_count, 2)
        self.assertEqual(files.command.call_args_list[0], files.command.call_args_list[1])

    def test_only_exact_complete_remote_log_reuses_receipt(self):
        for data, reuse in ((b'', True), (b'one\ntwo\n', True), (b'longer', False), (b'\xff', False)):
            with self.subTest(data=data), tempfile.TemporaryDirectory() as directory:
                files = mock.Mock()
                files.command.return_value = dict(output=hashlib.sha256(data).hexdigest() + '  /log')
                target = Path(directory) / 'output.log'
                tail = data.decode(errors='replace') if data != b'longer' else 'nger'
                fixture_app.collect_log(files, '/log', target, tail)
                if reuse:
                    files.transfer.assert_not_called()
                    self.assertEqual(target.read_bytes(), data)
                else:
                    files.transfer.assert_called_once_with('/log', target)

    def test_remote_cancel_does_not_reuse_the_receipt_stream(self):
        executor = MagicDeskExecutor.__new__(MagicDeskExecutor)
        executor.client = mock.MagicMock()
        executor.console = 'owner'
        executor.lock = threading.Lock()
        executor.active = {'exact-run'}
        stream = executor.client._peer.return_value
        peer = stream.__enter__.return_value
        peer.call.return_value = dict(exitCode=0, output='')
        executor.cancel()
        executor.client.call.assert_not_called()
        peer.call.assert_called_once()
        operation, args = peer.call.call_args.args
        self.assertEqual((operation, args['sessionId']), ('console.execute', 'owner'))
        self.assertEqual(shlex.split(args['command'])[-4:], ['cancel', '--es', 'runId', 'exact-run'])
        stream.__exit__.assert_called_once()
        executor.active.clear()
        executor.cancel()
        executor.client._peer.assert_called_once()

    def test_remote_live_log_is_byte_addressed_and_reconciled_at_exit(self):
        delivered = []
        files = mock.Mock()
        stream = fixture_app.LiveLog(delivered.append)
        data = 'start\nready \u03bb\nlast'.encode()
        files.command.side_effect = [dict(exitCode=0, output=base64.b64encode(part).decode())
                                     for part in (data[:13], data[13:15])]
        stream.observe(files, '/app/run')
        self.assertEqual(delivered, ['start\n'])
        with mock.patch.object(files, 'command', side_effect=BrokenPipeError):
            stream.observe(files, '/app/run')
        stream.observe(files, '/app/run')
        self.assertIn('+14', files.command.call_args.args[0])
        self.assertEqual(delivered, ['start\n', 'ready \u03bb\n'])
        with self.assertRaises(ValueError):
            stream.finish(b'X' + data[1:])
        stream.finish(data)
        self.assertEqual(delivered, ['start\n', 'ready \u03bb\n', 'last'])

    def test_remote_log_consumer_failure_is_not_a_lost_observation(self):
        files = mock.Mock()
        files.command.return_value = dict(output=base64.b64encode(b'ready\n').decode())
        stream = fixture_app.LiveLog(mock.Mock(side_effect=BrokenPipeError))
        with self.assertRaises(BrokenPipeError):
            stream.observe(files, '/app/run')

    def test_observed_service_timeout_preserves_receipt_and_exception(self):
        client, files = mock.Mock(), mock.Mock()
        client.call.return_value = dict(app=dict(buildId='build', instanceId='process'))
        report = dict(runId='timeout', finished=True, commands=[dict(name='shell', completed=False, exitCode=-1)],
                      buildId='build', uid=10050, selinux='u:r:untrusted_app:s0', targetSdk=35,
                      success=False, error='java.util.concurrent.TimeoutException')
        files.command.return_value = dict(exitCode=0, output=json.dumps(report))
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaisesRegex(TimeoutError, 'timeout'):
                fixture_app.run(client, 'console', files, '/private', 'timeout', Path(tmp), None, 30, observe=True)
            self.assertEqual(json.loads((Path(tmp) / 'timeout.json').read_text()), report)

    def test_executor_releases_transport_after_console_even_on_failure(self):
        for error in (None, OSError('disconnected')):
            with self.subTest(error=error), tempfile.TemporaryDirectory() as tmp:
                client = mock.MagicMock()
                client.call.side_effect = [dict(app={}, device={}), dict(sessionId='transport'),
                                           dict(output='2000\nu:r:shell:s0'), dict(exitCode=0), error]
                owner = MagicDeskExecutor(client, None, tmp, 'shell')
                client.__exit__.assert_not_called()
                if error:
                    with self.assertRaises(OSError):
                        owner.close()
                else:
                    owner.close()
                self.assertEqual(client.call.call_args.args[0], 'console.close')
                owner.close()
                client.__exit__.assert_called_once()
                with self.assertRaisesRegex(RuntimeError, 'closed'):
                    owner._app_command('must not launch', 30)

    def test_remote_observe_only_collects_the_requested_app_receipt(self):
        client = mock.MagicMock()
        client.call.return_value = dict(sessionId='owner', app=dict(buildId='build', instanceId='process'))
        report = dict(runId='observed', finished=True, commands=[dict(name='shell', exitCode=0)],
                      buildId='build', uid=10050, selinux='u:r:untrusted_app:s0', targetSdk=35, success=True)
        with tempfile.TemporaryDirectory() as directory, \
                mock.patch('fixture_app.connect', return_value=(client, mock.Mock())) as connect, \
                mock.patch('fixture_app.AppFiles') as files, mock.patch('builtins.print'), \
                mock.patch('sys.argv', ['fixture', '--remote', 'paired.json', '--observe-run', 'observed',
                                        '--output', directory]):
            files.return_value.command.side_effect = [dict(output='/private'), dict(exitCode=0, output=json.dumps(report))]
            fixture_app.main()
            connect.assert_called_once_with(remote=Path('paired.json'), server='magicdesk')
            self.assertEqual(json.loads((Path(directory) / 'observed.json').read_text()), report)
            self.assertNotIn('console.execute', [c.args[0] for c in client.call.call_args_list])
            files.return_value.transfer.assert_called_once_with(
                '/private/cache/guest-fixtures/runs/observed/shell.log', Path(directory) / 'observed-shell.log')

    def test_preexisting_workspace_is_never_admitted(self):
        client = mock.MagicMock()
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
            client.__exit__.assert_called_once()

    def test_invalid_workspace_prefix_opens_no_console(self):
        client = mock.MagicMock()
        client.call.return_value = dict(app={}, device={})
        with tempfile.TemporaryDirectory() as tmp, self.assertRaises(ValueError):
            MagicDeskExecutor(client, None, tmp, 'shell', '../outside')
        client.call.assert_called_once_with('get_state')
        client.__exit__.assert_called_once()

    def test_app_command_exit_is_data_but_driver_and_receipt_failures_are_not(self):
        for success, driver_code in ((True, 0), (True, 1), (False, 0), (False, 1)):
            with self.subTest(success=success, driver_code=driver_code), tempfile.TemporaryDirectory() as tmp:
                owner = self.executor(Path(tmp))
                owner.lock, owner.active, owner.receipts = threading.Lock(), set(), []
                owner._resources = mock.Mock()
                owner.config, owner.server, owner.closed, owner.files = None, 'magicdesk', False, mock.Mock()
                owner.receipt_home = '/data/fixture'
                def driver(client, console, files, home, identity, out, command, timeout, *, on_line=None):
                    self.assertIs(client, owner.client)
                    self.assertIs(files, owner.files)
                    self.assertEqual((home, console), (owner.receipt_home, owner.console))
                    out.mkdir()
                    report = dict(runId=identity, finished=True, success=success, uid=10050, selinux='u:r:untrusted_app:s0',
                                  nativeLibraryDir='/apk', commands=[dict(name='shell', completed=True, exitCode=7)])
                    (out / (identity + '.json')).write_text(json.dumps(report))
                    (out / (identity + '-shell.log')).write_text('guest output')
                    if driver_code:
                        raise RuntimeError('App restarted after receipt')
                    return report
                with mock.patch('fixture_app.run', side_effect=driver):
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

    def test_paired_app_replacement_is_scoped_to_the_requested_transfer(self):
        executor = self.executor(Path('/unused'))
        executor.mode, executor.libraries, executor.executables = 'app', None, {}
        executor.client.remote = object()
        executor.files = AppFiles(executor.client, console=executor.console)
        source = Path('network_exchange.py')
        target = '/owned/network_exchange.py'
        with mock.patch('app_files.mcp_client.upload', return_value={}) as send, \
                mock.patch('app_files.mcp_client.download') as receive:
            executor.upload(source, target, overwrite=True)
            executor.upload(source, target)
            executor.download(target, source, overwrite=True)
            self.assertEqual(send.call_args_list, [
                mock.call(executor.client, source, target, console_session_id=executor.console, overwrite=True),
                mock.call(executor.client, source, target, console_session_id=executor.console)])
            receive.assert_called_once_with(executor.client, target, source,
                                            console_session_id=executor.console, overwrite=True)
        executor.client.call.assert_not_called()

    def test_packaged_alias_checks_exact_elf_before_admission(self):
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / 'md-sockets-test'
            source.write_bytes(b'\x7fELFfixture')
            executor = self.executor(Path(directory))
            executor.mode, executor.libraries = 'app', '/apk/lib'
            executor.executables = {}
            executor.files = AppFiles(executor.client, console='retained-app-console')
            digest = hashlib.sha256(source.read_bytes()).hexdigest()
            executor.files.command = mock.Mock(return_value=dict(exitCode=0, output=digest + '  file'))
            executor.files.transfer = mock.Mock()
            name = 'libshroot_guest_prepared_sockets_test.so'
            executor.upload(source, '/owned/driver', packaged_name=name)
            self.assertEqual(executor.native_path('/owned/driver'), '/apk/lib/' + name)
            executor.files.transfer.assert_not_called()
            source.write_bytes(b'\x7fELFchanged')
            with self.assertRaisesRegex(RuntimeError, 'exact build.*shroot exec --host=direct'):
                executor.upload(source, '/owned/other', packaged_name=name)
            executor.files.transfer.assert_not_called()
            self.assertNotIn('/owned/other', executor.executables)
            with self.assertRaises(ValueError):
                executor.upload(source, '/owned/other', packaged_name='../invalid')
            executor.files.close()
            executor.client.call.assert_not_called()

    def test_guest_payload_can_differ_from_apk_without_becoming_a_host_program(self):
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / 'libshroot_guest_probe.so'
            source.write_bytes(b'\x7fELFfixture')
            executor = self.executor(Path(directory))
            executor.mode, executor.libraries = 'app', '/apk/lib'
            executor.executables = {}
            executor.files = AppFiles(executor.client, console='retained-app-console')
            digest = hashlib.sha256(source.read_bytes()).hexdigest()
            executor.files.command = mock.Mock(return_value=dict(exitCode=0, output=digest + '  file'))
            executor.files.transfer = mock.Mock(return_value=dict(path='/guest/test'))
            executor.upload(source, '/guest/test', guest_only=True)
            executor.files.transfer.assert_not_called()
            self.assertEqual(executor.native_path('/guest/test'), '/guest/test')
            source.write_bytes(b'\x7fELFchanged')
            executor.upload(source, '/guest/test', guest_only=True)
            executor.files.transfer.assert_called_once_with('/guest/test', source, upload=True)
            with self.assertRaisesRegex(RuntimeError, 'exact build'):
                executor.upload(source, '/host/test')
            self.assertFalse(executor.executables)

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
        executor.client = mock.Mock(remote=None)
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
        client = mock.MagicMock()
        client.call.side_effect = [dict(app={}, device={}), dict(sessionId='selected-console'), {}]
        observed = []

        def launch(executor, command, timeout):
            observed.append((executor.config, executor.server, executor.console))
            return dict(exitCode=0, output='/data/user/0/package/files\n')

        with tempfile.TemporaryDirectory() as output, \
                mock.patch('magicdesk_executor.connect', return_value=(client, mock.Mock())) as connect, \
                mock.patch('app_files.AppFiles'), \
                mock.patch.object(MagicDeskExecutor, '_app_command', launch):
            executor = FixtureExecutor.connect(output, 'app', config=Path('/selected/config'), server='selected')
            executor.close()
        connect.assert_called_once_with(Path('/selected/config'), 'selected')
        self.assertEqual(observed, [(Path('/selected/config'), 'selected', 'selected-console')] * 2)
        self.assertEqual(executor.mode, 'app')

    def test_close_releases_both_consoles_after_cancellation_failure(self):
        client = mock.MagicMock()
        client.call.side_effect = [dict(app={}, device={}), dict(sessionId='console'), {}]
        with tempfile.TemporaryDirectory() as tmp, mock.patch('app_files.AppFiles'), \
                mock.patch.object(MagicDeskExecutor, '_app_command',
                                  return_value=dict(exitCode=0, output='/data/fixture-home')):
            executor = MagicDeskExecutor(client, None, tmp, 'app')
        executor.cancel = mock.Mock(side_effect=RuntimeError('cancellation failed'))
        with self.assertRaisesRegex(RuntimeError, 'cancellation failed'):
            executor.close()
        executor.files.close.assert_called_once()
        self.assertEqual(executor.client.call.call_args.args,
                         ('console.close', dict(sessionId='console')))
        self.assertTrue(executor.closed)
        executor.close()
        executor.cancel.assert_called_once()
        client.__exit__.assert_called_once()


if __name__ == '__main__':
    unittest.main()
