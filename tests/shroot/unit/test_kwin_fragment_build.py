import importlib.util
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

import _bootstrap

spec = importlib.util.spec_from_file_location('kwin_fragment_build', _bootstrap.fixture('kwin_fragment_build.py'))
fragment = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fragment)


class FragmentBuildTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which('ninja') and shutil.which('c++'), 'needs Ninja and a C++ compiler')
    def test_incremental_build_tracks_consumed_inputs_and_command_per_object(self):
        with tempfile.TemporaryDirectory(prefix='kwin fixture ') as tmp:
            root = Path(tmp)
            source, generated = root / 'source', root / 'generated'
            source.mkdir()
            (source / 'a').mkdir()
            (source / 'b').mkdir()
            (source / 'a/window.cpp').write_text('#include "window.moc"\nint a(){return VALUE;}\n')
            (source / 'b/window.cpp').write_text('int b(){return VALUE;}\n')

            def stage(value, obsolete=False):
                with fragment.staged_tree(generated) as inputs:
                    (inputs / 'window.moc').write_text(f'#define VALUE {value}\n')
                    if obsolete:
                        (inputs / 'unused.moc').touch()

            def build(flag='-DVALUE=0'):
                plan = fragment.FragmentBuild(root / 'objects', root)
                a = plan.add(source / 'a/window.cpp', 'c++', ['-Igenerated'])
                b = plan.add(source / 'b/window.cpp', 'c++', [flag])
                self.assertNotEqual(a, b)
                return plan.build(lambda args, **kw: subprocess.check_output(args, text=True))

            stage(1, obsolete=True)
            self.assertEqual(2, build())
            stage(1)
            self.assertFalse((generated / 'unused.moc').exists())
            self.assertEqual(0, build())
            stage(2)
            self.assertEqual(1, build())
            self.assertEqual(1, build('-DVALUE=7'))
            self.assertEqual(0, build('-DVALUE=7'))
            self.assertFalse((root / '.ninja_deps').exists())
            self.assertTrue((root / 'objects/.ninja_deps').is_file())

    def test_failed_generator_does_not_replace_last_staged_inputs(self):
        with tempfile.TemporaryDirectory() as tmp:
            generated = Path(tmp) / 'generated'
            with fragment.staged_tree(generated) as inputs:
                (inputs / 'required').write_text('good')
            with self.assertRaises(OSError):
                with fragment.staged_tree(generated) as inputs:
                    (inputs / 'partial').touch()
                    raise OSError('failed')
            self.assertEqual(['required'], [p.name for p in generated.iterdir()])
