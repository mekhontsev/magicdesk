"""Exercise the build driver's source preparation with a real patch and no GPU build."""
from contextlib import redirect_stderr
import io
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch


DRIVER = Path(__file__).resolve().parents[1] / 'build-mesa.py'
PATCH = b'--- a/value\n+++ b/value\n@@ -1 +1 @@\n-before\n+after\n'


class MesaWorkspaceTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        root = Path(directory.name)
        self.source, self.output, self.sysroot = root / 'source', root / 'output', root / 'sysroot'
        self.source.mkdir()
        self.sysroot.mkdir()
        (self.source / 'VERSION').write_text('1.2.3\n')
        (self.source / 'value').write_text('before\n')
        self.tools = []

    def build(self):
        real_run = subprocess.run
        def execute(argv, **kwargs):
            self.tools.append(argv[0])
            if argv[0] == 'patch':
                return real_run(argv, **kwargs, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            self.assertIn(argv[0], ('meson', 'ninja'))
            if argv[:2] == ['meson', 'setup']:
                build = self.output / 'build'
                build.mkdir(exist_ok=True)
                (build / 'build.ninja').touch()
            return subprocess.CompletedProcess(argv, 0)
        argv = [str(DRIVER), str(self.source), str(self.sysroot), str(self.output), '--driver', 'zink', '--wayland-zink']
        def exported(command, **kwargs):
            return {'--print-mesa-source': 'version=1.2.3\n', '--print-mesa-patch': PATCH}[command[-1]]
        with patch.object(sys, 'argv', argv), patch('subprocess.check_output', side_effect=exported), \
                patch('subprocess.run', side_effect=execute), redirect_stderr(io.StringIO()):
            runpy.run_path(str(DRIVER), run_name='__main__')

    def test_rejects_recursive_copy_before_creating_output(self):
        self.output = self.source / 'nested'
        with patch('shutil.copytree', side_effect=AssertionError('recursive copy')), self.assertRaises(SystemExit):
            self.build()
        self.assertFalse(self.output.exists())

    def test_failed_patch_leaves_source_untouched_and_can_retry(self):
        (self.source / 'value').write_text('does not match\n')
        with self.assertRaises(subprocess.CalledProcessError):
            self.build()
        self.assertEqual([], list(self.output.iterdir()))
        (self.source / 'value').write_text('before\n')
        self.build()
        self.assertEqual('before\n', (self.source / 'value').read_text())
        self.assertEqual('after\n', (self.output / 'patched-source/value').read_text())
        self.build()
        self.assertEqual(2, self.tools.count('patch'))

    def test_changed_source_and_different_sysroot_do_not_reuse_old_build(self):
        self.build()
        cross = self.output / 'linux-aarch64.ini'
        original = cross.read_bytes()
        self.tools.clear()
        old = self.sysroot
        self.sysroot = self.source.parent / 'other-sdk'
        self.sysroot.mkdir()
        with self.assertRaises(SystemExit):
            self.build()
        self.assertEqual(original, cross.read_bytes())
        self.sysroot = old
        (self.source / 'new-input').touch()
        with self.assertRaises(SystemExit):
            self.build()
        self.assertEqual([], self.tools)
