"""Native application adapter: delegation, argv boundaries and FD lifetime."""
import json
import os
from pathlib import Path
import select
import signal
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time
import unittest


class ShrootAdapter(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix='command-shroot-')
        cls.root = Path(cls.tmp.name)
        cls.bridge = cls.root / 'bridge'
        source = Path(__file__).resolve().parents[2] / 'native/command-client'
        subprocess.run([os.environ.get('CC', 'cc'), '-std=c17', '-Wall', '-Wextra', '-Werror',
                        *(str(source / name) for name in ('bridge.c', 'shroot.c', 'wire.c')),
                        '-o', str(cls.bridge)], check=True, timeout=30)
        cls.capture = cls.root / 'capture'
        cls.capture.write_text('#!' + sys.executable + '\n'
            'import json, os, sys\n'
            'args = sys.argv[1:]\n'
            'fd = int(args[args.index("--owner-fd") + 1]) if "--owner-fd" in args else None\n'
            'print(json.dumps(dict(args=args, owner=bool(fd is not None and os.fstat(fd)), '
            'endpoint=os.environ.get("MAGICDESK_COMMAND_ENDPOINT"))))\n')
        cls.capture.chmod(0o700)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def run_adapter(self, args, endpoint=None, binary=None, render=None):
        env = dict(os.environ, MAGICDESK_COMMAND_BUILD='fixture',
                   MAGICDESK_X11_AUTHORITY='/run/fixture/authority')
        env.pop('MAGICDESK_COMMAND_ENDPOINT', None)
        env.pop('MAGICDESK_COMMAND_RENDER', None)
        if render:
            env['MAGICDESK_COMMAND_RENDER'] = render
        if endpoint:
            env['MAGICDESK_COMMAND_ENDPOINT'] = endpoint
        return subprocess.run([str(self.bridge), '--shroot', str(self.root),
                               str(binary or self.capture), *args], env=env,
                              capture_output=True, text=True, timeout=15)

    def delegated(self, args, binary=None):
        return self.with_lease(lambda endpoint: self.run_adapter(args, endpoint, binary))

    def handshake(self, client, operation, storage):
        client.settimeout(10)
        def read(size):
            value = b''
            while len(value) < size:
                part = client.recv(size - len(value))
                if not part:
                    raise AssertionError('short handshake')
                value += part
            return value
        def number():
            return struct.unpack('!I', read(4))[0]
        self.assertEqual(number(), 0x8d444301)
        self.assertEqual(number(), operation)
        self.assertEqual(read(number()), b'M' * 43)
        self.assertEqual(read(number()), b'fixture')
        if operation == 4:
            self.assertEqual(number(), os.getuid())
            self.assertEqual(read(number()), b'/store with spaces')
            client.sendall(struct.pack('!I', 0))
            return
        if operation == 3:
            self.assertEqual(number(), os.getuid())
            client.sendall(struct.pack('!I', len(storage)) + storage)
        else:
            client.sendall(struct.pack('!II', 0, 43) + b'D' * 43)
        self.assertEqual(client.recv(1), b'', 'channel outlived launch')

    def with_lease(self, invoke, storage=None, lease=True):
        errors = []
        operations = ([3] if storage is not None else []) + ([1] if lease else [])
        with socket.socket() as server:
            server.bind(('127.0.0.1', 0)); server.listen(); server.settimeout(10)
            def serve():
                try:
                    for operation in operations:
                        with server.accept()[0] as client:
                            self.handshake(client, operation, storage)
                except BaseException as error:
                    errors.append(error)
            thread = threading.Thread(target=serve)
            thread.start()
            try:
                result = invoke(f'{server.getsockname()[1]}:' + 'M' * 43)
            finally:
                thread.join(12)
            self.assertFalse(thread.is_alive())
            if errors:
                raise errors[0]
            return result

    def test_store_reservation_survives_exec_until_cli_exit(self):
        with socket.socket() as server:
            server.bind(('127.0.0.1', 0))
            server.listen()
            server.settimeout(10)
            env = dict(os.environ, MAGICDESK_COMMAND_BUILD='fixture',
                       MAGICDESK_COMMAND_ENDPOINT=f'{server.getsockname()[1]}:' + 'M' * 43)
            child = 'import sys; print(sys.argv[1], flush=True); input(); sys.exit(37)'
            with subprocess.Popen([str(self.bridge), '--store-access', '/store with spaces',
                                   sys.executable, '-c', child, 'original name'], env=env,
                                  stdin=subprocess.PIPE, stdout=subprocess.PIPE) as cli:
                try:
                    with server.accept()[0] as client:
                        self.handshake(client, 4, None)
                        self.assertTrue(select.select([cli.stdout], [], [], 10)[0], 'CLI did not start')
                        self.assertEqual(cli.stdout.readline(), b'original name\n')
                        self.assertFalse(select.select([client], [], [], 0)[0], 'exec dropped reservation')
                        cli.communicate(b'done\n', timeout=10)
                        self.assertEqual(cli.returncode, 37)
                        self.assertEqual(client.recv(1), b'')
                finally:
                    if cli.poll() is None:
                        cli.kill()

    def test_repeated_cancellation_does_not_extend_the_host_child_grace(self):
        def run(endpoint):
            env = dict(os.environ, MAGICDESK_COMMAND_ENDPOINT=endpoint, MAGICDESK_COMMAND_BUILD='fixture')
            child = ('import signal; signal.signal(signal.SIGTERM, signal.SIG_IGN); '
                     'print("ready", flush=True); signal.pause()')
            with subprocess.Popen([str(self.bridge), '--', sys.executable, '-c', child],
                                  env=env, stdout=subprocess.PIPE) as wrapper:
                try:
                    self.assertTrue(select.select([wrapper.stdout], [], [], 10)[0], 'child did not start')
                    self.assertEqual(wrapper.stdout.readline(), b'ready\n')
                    deadline = time.monotonic() + 6
                    while time.monotonic() < deadline:
                        wrapper.send_signal(signal.SIGTERM)
                        try:
                            self.assertEqual(wrapper.wait(0.15), 128 + signal.SIGKILL)
                            return
                        except subprocess.TimeoutExpired:
                            pass
                    self.fail('repeated signals renewed the cancellation grace')
                finally:
                    if wrapper.poll() is None:
                        wrapper.kill()
        self.with_lease(run)

    def test_delegated_image_and_raw_launch(self):
        for prefix in (['exec', '/store'], ['login', '/store'], ['run', '/store'], ['--store', '/store'],
                       ['--library', 'library with spaces', '--parent-pid', '42', '--runtime', '/runtime', 'exec', 'work']):
            with self.subTest(prefix=prefix):
                result = self.delegated(prefix + ['--env', 'PATH=/custom', '--magicdesk', '--', '/bin/sh'])
                self.assertEqual(result.returncode, 0, result.stderr)
                value = json.loads(result.stdout)
                args = value['args']
                self.assertTrue(value['owner'])
                self.assertNotIn('--magicdesk', args)
                self.assertEqual(args[:len(prefix)], prefix)
                self.assertEqual(args[-2:], ['--', '/bin/sh'])
                self.assertIn('PATH=/custom', args)
                self.assertIn('MAGICDESK_COMMAND_ENDPOINT=' + value['endpoint'], args)
                self.assertTrue(value['endpoint'].endswith('D' * 43))
                self.assertEqual(args[args.index('--path-prefix') + 1], '/run/magicdesk')
                self.assertEqual(args[args.index('--bind-ro-create') + 1:][:2], [str(self.root), '/run/magicdesk'])

    def test_storage_is_resolved_for_each_launch_before_delegation(self):
        source = self.root / "shared storage '"
        source.mkdir()
        for flag, delegate in [('--bind-ro-create', False), ('--bind-create', True)]:
            args = ['exec', '/store', '--magicdesk-phone-storage', flag, '/sdcard']
            if delegate:
                args.append('--magicdesk')
            args.extend(['--', '/bin/echo', '--magicdesk-phone-storage'])
            result = self.with_lease(lambda endpoint: self.run_adapter(args, endpoint),
                                     storage=os.fsencode(source), lease=delegate)
            self.assertEqual(result.returncode, 0, result.stderr)
            value = json.loads(result.stdout)
            self.assertEqual(value['owner'], delegate)
            self.assertEqual(value['args'][2:5], [flag, str(source), '/sdcard'])
            self.assertEqual(value['args'][-3:], args[-3:])
        for bad in (b'', b'relative', b'/invalid\x00extra', os.fsencode(source / 'absent')):
            result = self.with_lease(lambda endpoint: self.run_adapter(args, endpoint),
                                     storage=bad, lease=False)
            self.assertEqual(result.returncode, 125)
            self.assertIn('/sdcard', result.stderr)
            self.assertEqual(result.stdout, '')
        self.assertEqual(self.run_adapter(args).returncode, 125)

    def test_storage_adapter_rejects_malformed_and_duplicate_options(self):
        marker = ['--magicdesk-phone-storage', '--bind-create', '/sdcard']
        for options in (marker[:1], marker[:2], marker * 2, [marker[0], '--env', '/sdcard'],
                        [marker[0], marker[1], '/other']):
            self.assertEqual(self.run_adapter(['login', '/store', *options]).returncode, 2)

    def test_render_provider_is_an_optional_launch_default(self):
        guest = ['--', '/bin/echo', '--render-provider', 'argument']
        for action in ('run', 'login', 'exec'):
            for prefix, options, render, expected in (
                    ([], [], None, []),
                    ([], [], 'auto', ['--render-provider', 'auto']),
                    ([], ['--render-provider', 'explicit'], 'auto', ['--render-provider', 'explicit']),
                    (['--runtime', '/other'], [], 'auto', [])):
                args = [*prefix, action, 'work', *options, *guest]
                result = self.run_adapter(args, render=render)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(json.loads(result.stdout)['args'],
                                 [*prefix, action, 'work', *expected, '--env',
                                  'MAGICDESK_X11_AUTHORITY=/run/fixture/authority', *guest])

    def test_guest_argument_is_not_an_integration_option(self):
        result = self.run_adapter(['--store', '/store', '--', '/bin/echo', '--magicdesk'])
        self.assertEqual(result.returncode, 0, result.stderr)
        value = json.loads(result.stdout)
        self.assertFalse(value['owner'])
        self.assertIsNone(value['endpoint'])
        self.assertEqual(value['args'][-3:], ['--', '/bin/echo', '--magicdesk'])
        self.assertIn('MAGICDESK_X11_AUTHORITY=/run/fixture/authority', value['args'])

    def test_first_program_ends_launch_options(self):
        for action in ('run', 'exec', 'login'):
            for separator in ([], ['--']):
                guest = [*separator, './a program', '--help', '--magicdesk', '--network', 'none',
                         '--env', 'MAGICDESK_COMMAND_ENDPOINT=literal', '--', '']
                result = self.run_adapter([action, 'work', '--magicdesk-default-network', 'bridge',
                                           '--cwd', '/', *guest])
                self.assertEqual(result.returncode, 0, result.stderr)
                value = json.loads(result.stdout)
                self.assertFalse(value['owner'])
                self.assertEqual(value['args'], [action, 'work', '--cwd', '/', '--network', 'bridge',
                                                '--env', 'MAGICDESK_X11_AUTHORITY=/run/fixture/authority', *guest])

    def test_explicit_network_only_overrides_defaults_in_option_position(self):
        defaults = ['--magicdesk-default-publish', '127.0.0.1:8080:80/tcp', '--magicdesk-default-network', 'bridge']
        for mode in ([], ['--network', 'host'], ['--network', 'none']):
            opts = ['--env', '--network', '--bind-ro', '/source', '/target']
            guest = ['--', '/bin/echo', '--network', '--magicdesk-default-network']
            result = self.run_adapter(['login', '/store', *defaults, *opts, *mode, *guest])
            self.assertEqual(result.returncode, 0, result.stderr)
            args = json.loads(result.stdout)['args']
            self.assertEqual(args[-len(guest):], guest)
            expected = mode or ['--network', 'bridge', '-p', defaults[1]]
            self.assertEqual(args[2:2+len(opts)+len(expected)], opts + expected)

    def test_boot_network_fallback_preserves_stored_and_explicit_policy(self):
        for options, expected in (([], 'bridge'), (['--magicdesk-default-network', 'none'], 'none'),
                                  (['--network', 'host'], 'host')):
            args = ['exec', '/store', '--magicdesk-fallback-network', 'bridge', *options, '--', '/bin/sh']
            result = self.run_adapter(args)
            self.assertEqual(result.returncode, 0, result.stderr)
            native = json.loads(result.stdout)['args']
            self.assertEqual(native.count('--network'), 1)
            self.assertEqual(native[native.index('--network') + 1], expected)

    def test_failures_do_not_retain_lease(self):
        result = self.delegated(['--store', '/store', '--magicdesk', '--', '/bin/sh'], self.root / 'absent')
        self.assertEqual(result.returncode, 125, result.stderr)
        for args in (['--magicdesk', '--magicdesk'], ['--env'],
                     ['--exit-with-command', '--env', 'MAGICDESK_COMMAND_ENDPOINT=forged'],
                     ['--env', 'MAGICDESK_COMMAND_ENDPOINT=forged']):
            self.assertEqual(self.run_adapter(args).returncode, 2)


if __name__ == '__main__':
    unittest.main()
