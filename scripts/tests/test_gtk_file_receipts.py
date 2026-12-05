"""Both GTK drop peers acknowledge the same bytes, without opening a display."""
import hashlib
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import sys
import tempfile
import unittest


PEERS = Path(__file__).resolve().parents[2] / 'wayland-runtime/tests'


class GtkFileReceiptTest(unittest.TestCase):
    def verify_peer(self, command, root):
        path = root / 'sample #%.bin'
        contents = bytes(range(256)) * 600
        path.write_bytes(contents)
        fifo = root / 'fifo'
        os.mkfifo(fifo)
        expected = f'FILE:{len(contents)}:{hashlib.sha256(contents).hexdigest()}\n'
        uri = path.as_uri()
        for value, accepted in ((uri, True), (uri.replace('file://', 'file://localhost'), True),
                                (uri.replace('file://', 'file://other'), False),
                                (uri.replace('file://', 'https://other'), False),
                                (root.as_uri(), False), (fifo.as_uri(), False)):
            with self.subTest(value=value):
                result = subprocess.run([*command, '--file-receipt', value], timeout=10,
                                        capture_output=True, text=True)
                self.assertEqual(accepted, result.returncode == 0, result.stderr)
                self.assertEqual(expected if accepted else '', result.stdout)

    def test_c_peer(self):
        if not shutil.which('cc') or not shutil.which('pkg-config'):
            self.skipTest('GTK build tools unavailable')
        flags = subprocess.run(['pkg-config', '--cflags', '--libs', 'gtk+-3.0'],
                               capture_output=True, text=True)
        if flags.returncode:
            self.skipTest('GTK 3 headers unavailable')
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            binary = root / 'gtk-interaction'
            subprocess.run(['cc', '-Wall', '-Wextra', '-Werror', str(PEERS / 'gtk-interaction.c'),
                            '-o', str(binary), *shlex.split(flags.stdout)], check=True)
            self.verify_peer([str(binary)], root)

    def test_python_peer(self):
        try:
            import gi
            gi.require_version('Gtk', '3.0')
        except (ImportError, ValueError):
            self.skipTest('GTK 3 Python bindings unavailable')
        with tempfile.TemporaryDirectory() as directory:
            self.verify_peer([sys.executable, str(PEERS / 'gtk-guest-content.py')], Path(directory))
