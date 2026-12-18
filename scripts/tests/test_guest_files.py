"""The real guest helper over an abstract Unix socket; no Android or root needed."""
import array
import json
import os
from pathlib import Path
import selectors
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import time
import unittest
import uuid


@unittest.skipUnless(hasattr(socket, "SCM_RIGHTS") and sys.platform.startswith(("linux", "android")), "Linux descriptor passing")
class GuestFilesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cc = shutil.which(os.environ.get("CC", "clang")) or shutil.which("cc")
        if not cc:
            raise unittest.SkipTest("C compiler required")
        cls.work = tempfile.TemporaryDirectory(prefix="magicdesk guest test ")
        cls.addClassCleanup(cls.work.cleanup)
        cls.helper = Path(cls.work.name) / "guest-files"
        source = Path(__file__).resolve().parents[2] / "native/magicdesk_guest_files.c"
        subprocess.run(['cmake', '-DINPUT=' + str(source.with_name('magicdesk_guest_session.sh')),
                        '-DOUTPUT=' + str(Path(cls.work.name) / 'magicdesk_guest_session.inc'),
                        '-P', str(source.with_name('embed-guest-session.cmake'))], check=True, timeout=20)
        subprocess.run([cc, "-std=c17", "-Wall", "-Wextra", "-Werror", '-I', cls.work.name,
                        str(source), "-o", str(cls.helper)], check=True, timeout=30)

    def launch(self, argv=None, extra_environment=None, *, name_bytes=0):
        endpoint = ("magicdesk-test-" + uuid.uuid4().hex).ljust(name_bytes, "x")
        listener = socket.socket(socket.AF_UNIX)
        listener.bind("\0" + endpoint)
        listener.listen(1)
        listener.settimeout(10)
        self.addCleanup(listener.close)
        token = uuid.uuid4().hex + uuid.uuid4().hex
        environment = dict(os.environ, MAGICDESK_GUEST_FILES_SOCKET=endpoint, MAGICDESK_GUEST_FILES_TOKEN=token)
        environment.update(extra_environment or {})
        if argv and argv[0] == "proot-distro":
            argv = argv[:2] + ["--env", "MAGICDESK_GUEST_FILES_SOCKET=" + endpoint,
                              "--env", "MAGICDESK_GUEST_FILES_TOKEN=" + token] + argv[2:]
        command = [str(self.helper), "--", sys.executable, "-c",
                   "import os; os.write(1, b'ready'); os.close(1); os.close(2); os.read(0, 1)"]
        process = subprocess.Popen(argv or command,
                                   env=environment, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        def cleanup():
            if process.poll() is None:
                process.terminate()
            try:
                process.communicate(timeout=5)
            except subprocess.TimeoutExpired:
                process.kill()
                process.communicate(timeout=5)
        self.addCleanup(cleanup)
        peer, _ = listener.accept()
        peer.settimeout(10)
        self.addCleanup(peer.close)
        supplied = b""
        while len(supplied) < 64:
            chunk = peer.recv(64 - len(supplied))
            self.assertTrue(chunk, "Helper disconnected during authorization")
            supplied += chunk
        self.assertEqual(token.encode(), supplied)
        return process, peer

    def documents(self, root, mode="rw"):
        proc, sock = self.launch([str(self.helper), "--documents", mode, str(root)])
        sock.sendall(b"\0")
        self.assertEqual(sock.recv(1), b"\0")
        self.assertEqual(sock.recv(25, socket.MSG_WAITALL)[-1], 1)
        return proc, sock

    @staticmethod
    def request(peer, op, *fields):
        frame = bytes([op])
        for arg in fields:
            raw = arg.encode()
            frame += struct.pack("!I", len(raw)) + raw
        peer.sendall(frame)

    def metadata(self, peer, op, *fields):
        self.request(peer, op, *fields)
        self.assertEqual(peer.recv(1), b"\0")
        return struct.unpack("!QQQB", peer.recv(25, socket.MSG_WAITALL))

    def test_published_tree_enforces_identity_and_read_only(self):
        import errno
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            work = root / "work"
            work.mkdir()
            (work / "doc").write_text("unchanged")
            (root / "link").symlink_to(work)
            os.mkfifo(root / "pipe")
            _, peer = self.documents(root, "ro")
            self.request(peer, 8, ".")
            self.assertEqual(peer.recv(6, socket.MSG_WAITALL), b"\0\x04work")
            entry = peer.recv(25, socket.MSG_WAITALL)
            self.assertEqual(peer.recv(2, socket.MSG_WAITALL), b"\0\0")
            directory = f"{struct.unpack('!Q', entry[:8])[0]:x}:work"
            path = directory + f"/{(work / 'doc').stat().st_ino:x}:doc"
            for op, args in [(10, (path,)), (14, (directory, "other")), (16, (path,)), (17, (path, "other"))]:
                self.request(peer, op, *args)
                self.assertEqual(peer.recv(1), bytes([errno.EROFS]))
            self.assertEqual((work / "doc").read_text(), "unchanged")
            self.request(peer, 7, directory.replace(":work", ":link"))
            self.assertEqual(peer.recv(1), bytes([errno.EACCES]))
            self.request(peer, 7, "0:..")
            self.assertEqual(peer.recv(1), bytes([errno.EINVAL]))
            work.rename(root / "old")
            work.mkdir()
            self.request(peer, 9, path)
            self.assertEqual(peer.recv(1), bytes([errno.ESTALE]))
            self.assertTrue(self.metadata(peer, 7, ".")[-1])

    def test_published_tree_mutations_and_real_descriptor(self):
        import errno
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp).resolve()
            proc, peer = self.documents(root)
            directory = f"{self.metadata(peer, 15, '.', 'dir')[0]:x}:dir"
            name = "notes: 1"
            doc = f"{self.metadata(peer, 14, '.', name)[0]:x}:{name}"
            self.request(peer, 14, ".", name)
            self.assertEqual(peer.recv(1), bytes([errno.EEXIST]))
            self.request(peer, 12, doc)
            status, control, _, _ = peer.recvmsg(1, socket.CMSG_SPACE(4))
            self.assertEqual(status, b"\0")
            with os.fdopen(array.array("i", control[0][2])[0], "r+b") as output:
                output.write(b"hello")
                output.flush()
                self.assertEqual(self.metadata(peer, 18, doc, directory)[1], 5)
                new = f"{self.metadata(peer, 17, directory + '/' + doc, 'next')[0]:x}:next"
                self.assertEqual((root / "dir/next").read_bytes(), b"hello")
                self.request(peer, 16, directory + "/" + new)
                self.assertEqual(peer.recv(1), b"\0")
                self.request(peer, 16, directory)
                self.assertEqual(peer.recv(1), b"\0")
                peer.close()
                self.assertEqual(proc.wait(5), 0)
                output.seek(0)
                self.assertEqual(output.read(), b"hello")
            self.assertEqual(list(root.iterdir()), [])

    def assert_command_ready(self, process):
        expected = {process.stdout: b"ready", process.stderr: b""}
        output = {stream: bytearray() for stream in expected}
        with selectors.DefaultSelector() as selector:
            for stream in output:
                selector.register(stream, selectors.EVENT_READ)
            deadline = time.monotonic() + 5
            # EVENT_WAIT: command readiness and pipe EOF; timeout detects retained writers.
            while selector.get_map():
                remaining = deadline - time.monotonic()
                self.assertGreater(remaining, 0, "Command output pipes did not close")
                events = selector.select(remaining)
                self.assertTrue(events, "Command output pipes did not close")
                for key, _ in events:
                    chunk = os.read(key.fd, 4096)
                    if chunk:
                        output[key.fileobj].extend(chunk)
                        self.assertTrue(expected[key.fileobj].startswith(output[key.fileobj]),
                                        f"Unexpected command output: {chunk!r}")
                    else:
                        selector.unregister(key.fileobj)
        self.assertEqual(expected, output)
        self.assertIsNone(process.poll(), "Command must remain alive while serving files")

    def receive(self, peer, path):
        data = path.encode()
        peer.sendall(struct.pack("!BI", 1, len(data)) + data)
        reply, control, flags, _ = peer.recvmsg(1, socket.CMSG_SPACE(4))
        self.assertEqual(1, len(reply), "File service disconnected before replying")
        self.assertFalse(flags & socket.MSG_CTRUNC)
        if reply != b"\0":
            self.assertFalse(control)
            return None
        self.assertEqual(1, len(control))
        level, kind, data = control[0]
        self.assertEqual((socket.SOL_SOCKET, socket.SCM_RIGHTS), (level, kind))
        descriptors = array.array("i", data)
        self.assertEqual(1, len(descriptors))
        with os.fdopen(descriptors[0], "rb") as source:
            return source.read()

    def test_command_pipes_close_while_worker_retains_file_service(self):
        process, peer = self.launch(name_bytes=107)
        peer.sendall(b"\0")
        self.assert_command_ready(process)
        source = Path(self.work.name) / "quotes ' and spaces.txt"
        source.write_bytes(b"guest payload")
        self.assertEqual(b"guest payload", self.receive(peer, str(source)))
        self.assertIsNone(self.receive(peer, str(source.parent)))
        self.assertIsNone(self.receive(peer, str(source) + "-missing"))
        self.assertEqual(b"guest payload", self.receive(peer, str(source)))
        peer.shutdown(socket.SHUT_WR)
        self.assertEqual(b"", peer.recv(1))
        self.assertIsNone(process.poll(), "Closing the file channel must not kill its command")
        process.communicate(timeout=5)
        self.assertEqual(0, process.returncode)

    def test_command_exit_closes_file_service(self):
        process, peer = self.launch()
        peer.sendall(b"\0")
        self.assert_command_ready(process)
        source = Path(self.work.name) / "owner-exit.txt"
        source.write_bytes(b"owned payload")
        self.assertEqual(b"owned payload", self.receive(peer, str(source)))
        process.communicate(timeout=5)
        self.assertEqual(0, process.returncode)
        # EVENT_WAIT: owner death closes the service socket; socket timeout fails cleanup.
        self.assertEqual(b"", peer.recv(1))

    def test_rejected_authorization_never_launches_command(self):
        process, peer = self.launch()
        peer.sendall(b"\1")
        output, _ = process.communicate(timeout=5)
        self.assertNotEqual(0, process.returncode)
        self.assertEqual(b"", output)

    def test_graphical_sessions_keep_literal_arguments_authority_and_worker_lifetime(self):
        for protocol in ('x11', 'x11-routed', 'wayland'):
            for files in (False, True):
                with self.subTest(protocol=protocol, files=files), tempfile.TemporaryDirectory(dir=self.work.name) as work:
                    root = Path(work)
                    runtime = root / "runtime ' space"
                    runtime.mkdir()
                    shell = shutil.which('sh')
                    # Assert the login-shell contract without sourcing the build host's profile.
                    (root / 'sh').write_text('#!' + shell + '\nset -eu\ntest "$1" = -lc\nshift\n'
                                            'export MD_PROFILE_LOADED=1\nexec ' + shell + ' -c "$@"\n')
                    (root / 'mktemp').write_text('#!' + shell + '\nprintf "%s\\n" "$MD_DIRECTORY"\n')
                    (root / 'dbus-run-session').write_text('#!' + shell + '\nset -eu\ntest "$MD_PROFILE_LOADED" = 1\n'
                                                          'test "$1" = --\nshift\nexec "$@"\n')
                    for name in ('sh', 'mktemp', 'dbus-run-session'):
                        (root / name).chmod(0o700)
                    environment = dict(os.environ, PATH=str(root) + ':' + os.environ['PATH'],
                                       MD_DIRECTORY=str(runtime), MAGICDESK_X11_AUTHORITY='Y29va2ll',
                                       XAUTHORITY="/original ' authority")
                    environment.pop('MAGICDESK_GUEST_FILES_SOCKET', None)
                    environment.pop('MAGICDESK_GUEST_FILES_TOKEN', None)
                    arguments = ["two words", "'quoted'", "$literal; `false`", "", "line\nbreak", "100%"]
                    program = ('import json, os, pathlib, sys; '
                               'assert "MAGICDESK_GUEST_FILES_TOKEN" not in os.environ; '
                               'assert "MAGICDESK_GUEST_FILES_SOCKET" not in os.environ; '
                               'print(json.dumps([sys.argv[1:], os.environ["XDG_RUNTIME_DIR"], '
                               'os.environ["XDG_SESSION_TYPE"], os.environ["XAUTHORITY"], '
                               '(pathlib.Path(os.environ["XAUTHORITY"]).read_text() '
                               'if os.environ["XAUTHORITY"].endswith("/Xauthority") else ""), '
                               'os.environ.get("MAGICDESK_X11_AUTHORITY")])); sys.exit(23)')
                    command = [str(self.helper), '--session', protocol, *(['--files'] if files else []),
                               '--', sys.executable, '-c', program, *arguments]
                    if files:
                        # Let launch() supply the session-owned credentials, not the ambient environment.
                        process, peer = self.launch(command, environment)
                        peer.sendall(b'\0')
                    else:
                        process = subprocess.Popen(command, env=environment, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
                    stdout, stderr = process.communicate(timeout=5)
                    self.assertEqual(23, process.returncode, stderr)
                    self.assertEqual(b'', stderr)
                    self.assertEqual([arguments, str(runtime), 'wayland' if protocol == 'wayland' else 'x11',
                                      str(runtime / 'Xauthority') if protocol == 'x11-routed' else "/original ' authority",
                                      'cookie' if protocol == 'x11-routed' else '',
                                      None if protocol == 'x11-routed' else 'Y29va2ll'], json.loads(stdout))
                    self.assertFalse(runtime.exists())
                    if files:
                        self.assertEqual(b'', peer.recv(1))

    def test_connected_terminal_owns_its_bus_and_transient_android_menu(self):
        for protocol in ('x11', 'wayland'):
            with self.subTest(protocol=protocol), tempfile.TemporaryDirectory(dir=self.work.name) as work:
                root = Path(work)
                shell = shutil.which('sh')
                runtime = root / 'runtime'
                runtime.mkdir()
                for name, body in {
                    'sh': 'test "$1" = -lc; shift; exec ' + shell + ' -c "$@"',
                    'mktemp': 'printf "%s\\n" "$MD_DIRECTORY"',
                    'dbus-run-session': 'exit 89',
                    'client': 'test "$1" = --menu; test "$2" = "$MD_DIRECTORY"; '
                              'mkdir -p "$2/android/bin"; ln -s "$0" "$2/android/bin/magicdesk-android"',
                }.items():
                    (root / name).write_text('#!' + shell + '\nset -eu\n' + body + '\n')
                    (root / name).chmod(0o700)
                environment = dict(os.environ, PATH=str(root) + ':' + os.environ['PATH'],
                                   MD_DIRECTORY=str(runtime), MAGICDESK_ANDROID=str(root / 'client'))
                command = [str(self.helper), '--session', protocol, '--', '--login', shell, '-c',
                           'set -eu; test "$(command -v magicdesk-android)" = "$MD_DIRECTORY/android/bin/magicdesk-android"; '
                           'test "$MAGICDESK_ANDROID_MENU" = "$MD_DIRECTORY/android"; '
                           'test "$XDG_SESSION_TYPE" = "$1"; exit 23', 'sh', protocol]
                result = subprocess.run(command, env=environment, capture_output=True, timeout=5)
                self.assertEqual(23, result.returncode, result.stderr)
                self.assertFalse(runtime.exists())

    def test_session_rejects_invalid_arguments_before_running_command(self):
        for args in (['--session'], ['--session', 'unknown', '--', 'true'],
                     ['--session', 'wayland', '--'], ['--session', 'wayland', 'true']):
            with self.subTest(args=args):
                result = subprocess.run([str(self.helper), *args], capture_output=True, timeout=5)
                self.assertEqual(2, result.returncode)

    def test_embedded_script_is_stable_across_windows_checkout_line_endings(self):
        native = Path(__file__).resolve().parents[2] / 'native'
        source = Path(self.work.name) / 'session with spaces.sh'
        source.write_bytes((native / 'magicdesk_guest_session.sh').read_bytes().replace(b'\r\n', b'\n').replace(b'\n', b'\r\n'))
        output = source.with_suffix('.inc')
        subprocess.run(['cmake', '-DINPUT=' + str(source), '-DOUTPUT=' + str(output),
                        '-P', str(native / 'embed-guest-session.cmake')], check=True, timeout=20)
        self.assertEqual((Path(self.work.name) / 'magicdesk_guest_session.inc').read_bytes(), output.read_bytes())

    def test_malformed_path_ends_only_its_connection(self):
        process, peer = self.launch()
        peer.sendall(b"\0")
        self.assert_command_ready(process)
        other, other_peer = self.launch()
        other_peer.sendall(b"\0")
        self.assert_command_ready(other)
        peer.sendall(struct.pack("!BI", 1, 4) + b"/a\0b")
        self.assertEqual(b"", peer.recv(1))
        self.assertIsNone(process.poll())
        source = Path(self.work.name) / "other-session.txt"
        source.write_bytes(b"unaffected")
        self.assertEqual(b"unaffected", self.receive(other_peer, str(source)))

    @unittest.skipUnless(os.environ.get("MAGICDESK_GUEST_FILE_HELPER") and shutil.which("proot-distro"), "Opt-in PRoot fixture")
    def test_static_helper_resolves_guest_paths_without_android_root(self):
        source = Path(self.work.name) / "guest-only.txt"
        source.write_bytes(b"PRoot namespace")
        command = ["proot-distro", "login", "--isolated", "--bind", self.work.name + ":/magicdesk-files-test",
                   "--bind", os.environ.get("MAGICDESK_GUEST_FILE_HELPER") + ":/magicdesk-helper",
                   os.environ.get("MAGICDESK_TEST_PROOT", "ubuntu"), "--", "/magicdesk-helper", "--", "cat"]
        process, peer = self.launch(command)
        peer.sendall(b"\0")
        self.assertEqual(b"PRoot namespace", self.receive(peer, "/magicdesk-files-test/guest-only.txt"))
        peer.shutdown(socket.SHUT_WR)
        self.assertEqual(b"", peer.recv(1))
        process.communicate(timeout=5)
        self.assertEqual(0, process.returncode)
