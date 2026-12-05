import importlib.util
from pathlib import Path
import tempfile
import unittest

import _bootstrap


spec = importlib.util.spec_from_file_location('compositor_cache', _bootstrap.fixture('compositor_cache.py'))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class CompositorCacheTest(unittest.TestCase):
    def test_profiles_select_exact_build_not_hash_order(self):
        for tool, version, profile_name, required in (
                ('weston', '13.0.4', 'weston.sh', 'build/compile_commands.json'),
                ('kwin', '6.2.5', 'plasma-kwin.sh', 'build/build.ninja')):
            with self.subTest(tool=tool), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                profile = root / 'etc/magicdesk' / profile_name
                profile.parent.mkdir(parents=True)
                cache = root / 'var/cache/magicdesk' / tool
                def make(suffix):
                    path = cache / (version + '-' + suffix * 64)
                    (path / required).parent.mkdir(parents=True)
                    (path / required).touch()
                    return path
                def select():
                    return module.build_cache(tool, version, required, root=root)
                first = make('1')
                self.assertEqual(first, select())
                make('f')
                with self.assertRaisesRegex(ValueError, 'found 2'):
                    select()
                profile.write_text(f"{tool}_prefix='/opt/magicdesk/{tool}/{first.name}'\n")
                self.assertEqual(first, select())
                (first / required).unlink()
                with self.assertRaises(FileNotFoundError):
                    select()
                profile.write_text(f"{tool}_prefix='/other/{first.name}'\n")
                with self.assertRaisesRegex(ValueError, 'Unexpected'):
                    select()
