"""Exercise the archive handoff with a real tar, checksum and private workspace."""
import json
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
from types import SimpleNamespace
import unittest

from prepared_graphics import qualified_manifest, run_prepared


class PreparedGraphicsTest(unittest.TestCase):
    def test_qualification_requires_final_check_matching_manifest_and_toolkit(self):
        with tempfile.TemporaryDirectory() as tmp:
            build = Path(tmp)
            receipt = build / 'results-shell/device-results.json'
            receipt.parent.mkdir()
            manifest = dict(profile='applications', packages=[dict(name='qml-qt6')])
            (build / 'manifest.json').write_text(json.dumps(manifest))
            final = dict(name='executor remains usable after cancellation', passed=True)
            for recorded, checks, packages, allowed in [
                    (manifest, [final], ('qml-qt6',), True),
                    (manifest, [], (), False),
                    (manifest, [dict(final, name='partial')], (), False),
                    (manifest, [dict(final, passed=False), final], (), False),
                    (manifest, [final], ('qt6-wayland',), False),
                    (dict(manifest, suite='other'), [final], (), False)]:
                with self.subTest(recorded=recorded, checks=checks, packages=packages):
                    receipt.write_text(json.dumps(dict(manifest=recorded, checks=checks)))
                    if allowed:
                        self.assertEqual(manifest, qualified_manifest(build, ('applications',), packages))
                    else:
                        with self.assertRaises(ValueError):
                            qualified_manifest(build, ('applications',), packages)

    def test_disposable_staging_admits_only_bundled_manifest_and_cleans_both_outcomes(self):
        with tempfile.TemporaryDirectory() as tmp:
            build = Path(tmp)
            path = build / 'manifest.json'
            path.write_text('{"profile":"graphics"}')
            with tarfile.open(build / 'bundle.tar.gz', 'w:gz') as bundle:
                bundle.add(path, arcname='./manifest.json')
            commands = []
            def call(tool, args, **options):
                if tool == 'console.open':
                    self.assertEqual({'backend': 'shell'}, args)
                    return {'sessionId': 'ours'}
                if tool == 'console.close':
                    return {}
                self.assertEqual('console.execute', tool)
                command = args['command']
                commands.append(command)
                if command.startswith('id -u'):
                    return dict(output='2000\n' + tmp + '\n', exitCode=0)
                proc = subprocess.run(['sh', '-c', command], text=True, capture_output=True)
                return dict(output=proc.stdout + proc.stderr, exitCode=proc.returncode)
            def workflow(console, root, cleanup):
                self.assertTrue((Path(root) / 'manifest.json').is_file())
                self.assertFalse((Path(root) / 'bundle.tar.gz').exists())
                cleanup.report['passed'] = True
            def run():
                run_prepared(SimpleNamespace(build=build), SimpleNamespace(upload=lambda c,s,t: shutil.copyfile(s,t)),
                             SimpleNamespace(call=call), {}, 'report.json', workflow, import_store=False)
            run()
            path.write_text('{"profile":"different"}')
            with self.assertRaisesRegex(RuntimeError, 'Prepare graphical workspace'):
                run()
            report = json.loads((build / 'report.json').read_text())
            self.assertTrue(report['workspaceRemoved'] and report['consoleClosed'])
            self.assertFalse(report['passed'])
            self.assertFalse(list(build.glob('md-graphics-*')))
            self.assertFalse(any('--import' in c for c in commands))
