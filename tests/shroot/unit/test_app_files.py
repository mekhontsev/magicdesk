import _bootstrap
import hashlib
from pathlib import Path
import re
import secrets
import socket
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import Mock, patch

with patch.object(sys, 'path', [str(Path(__file__).resolve().parents[1]), *sys.path]):
    from app_files import AppFiles
    import mcp_client


class AppFileTransportTests(unittest.TestCase):
    def test_packaged_copy_lost_reply_requires_exact_bytes_without_replay(self):
        with tempfile.TemporaryDirectory() as directory:
            binary = Path(directory) / 'libshroot_guest_test.so'
            binary.write_bytes(b'\x7fELFfixture')
            digest = hashlib.sha256(binary.read_bytes()).hexdigest()
            original = dict(exitCode=0, output=digest + '  source')
            for receipt, expected in ((dict(exitCode=0, output=digest + '  target'), True),
                                      (dict(exitCode=0, output='0' * 64 + '  target'), False),
                                      (dict(exitCode=1, output='not found'), False)):
                with self.subTest(receipt=receipt):
                    client = Mock(remote=object())
                    files = AppFiles(client, console='app-console')
                    client.call.side_effect = [original, mcp_client.ConnectionLost('lost'), receipt]
                    if expected:
                        staged = files.upload(binary, '/app/target', '/apk')
                        self.assertEqual(staged['sha256'], digest)
                    else:
                        with self.assertRaises(mcp_client.ConnectionLost):
                            files.upload(binary, '/app/target', '/apk')
                    self.assertEqual([c.args for c in client.call.call_args_list], [
                        ('console.execute', dict(sessionId='app-console', command=command))
                        for command in ('sha256sum /apk/' + binary.name,
                                        'cp /apk/' + binary.name + ' /app/target',
                                        'sha256sum /app/target')])

    def transfer(self, payload, upload, corrupt=False):
        owner = AppFiles(Mock(remote=None), console='local')
        observed = bytearray()

        def command(value, check=True):
            self.assertTrue(check)
            if value.startswith('sha256sum '):
                return dict(exitCode=0, output=hashlib.sha256(payload).hexdigest() + ' file')
            token = re.search(r'printf %s ([0-9a-f]{64})', value)[1]
            port = int(re.search(r'127.0.0.1 (\d+)', value)[1])
            with socket.create_connection(('127.0.0.1', port), timeout=5) as connection:
                connection.sendall(token.encode())
                if upload:
                    while chunk := connection.recv(8192):
                        observed.extend(chunk)
                else:
                    connection.sendall(payload + (b'corrupt' if corrupt else b''))
                    connection.shutdown(socket.SHUT_WR)
            return dict(exitCode=0, output='')

        owner.command = command
        with tempfile.TemporaryDirectory() as directory:
            local = Path(directory) / 'bytes'
            if upload:
                local.write_bytes(payload)
            result = owner.transfer('/private/source with spaces', local, upload=upload)
            self.assertEqual(payload, bytes(observed) if upload else local.read_bytes())
            self.assertEqual(hashlib.sha256(payload).hexdigest(), result['sha256'])

    def test_bidirectional_empty_and_binary_streams(self):
        for payload in (b'', secrets.token_bytes(2 * 1024 * 1024 + 19)):
            for upload in (False, True):
                with self.subTest(size=len(payload), upload=upload):
                    self.transfer(payload, upload)

    def test_download_rejects_changed_bytes(self):
        with self.assertRaisesRegex(IOError, 'checksum mismatch'):
            self.transfer(b'original', False, corrupt=True)

    def test_command_failure_retires_waiting_transfer(self):
        owner = AppFiles(Mock(remote=None), console='local')
        owner.command = lambda _: (_ for _ in ()).throw(RuntimeError('command failed'))
        before = time.monotonic()
        with self.assertRaisesRegex(RuntimeError, 'command failed'):
            owner.transfer('/unused', '/unused')
        self.assertLess(time.monotonic() - before, 5)
        self.assertFalse(any(thread.name == 'fixture-channel' for thread in threading.enumerate()))

    def test_paired_transfers_remain_with_app_console(self):
        client = Mock(remote=object())
        files = AppFiles(client, console='app-console')
        with patch('app_files.mcp_client.upload') as send, patch('app_files.mcp_client.download') as receive:
            files.transfer('/app/input', 'input', upload=True)
            send.assert_called_once_with(client, 'input', '/app/input', console_session_id='app-console')
            files.transfer('/app/output', 'output')
            receive.assert_called_once_with(client, '/app/output', 'output', console_session_id='app-console')
        client.call.assert_not_called()


if __name__ == '__main__':
    unittest.main()
