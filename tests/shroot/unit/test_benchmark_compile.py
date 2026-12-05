import _bootstrap
"""Keep sub-millisecond workload timing independent of GNU time rounding."""
import importlib.util
import json
from pathlib import Path
import shlex
import shutil
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import Mock, patch


lab = Path(__file__).resolve().parents[1]
with patch.object(sys, 'path', [str(lab), *sys.path]):
    spec = importlib.util.spec_from_file_location('benchmark_compile', lab / 'benchmark_compile.py')
    benchmark = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(benchmark)
    from benchmark_watches import watch_tree
    from fixture_cleanup import ReportedCleanup


def records(workload='file-stat', times=(0.001, 0.002, 0.003, 0.004)):
    return [dict(workload=workload, block=i, iterations=1024, seconds=value)
            for i, value in enumerate(times)]


def output(rows):
    return 'unrelated output\n' + ''.join('READINESS_BENCH ' + json.dumps(row) + '\n' for row in rows)


class BenchmarkCompileTest(unittest.TestCase):
    def test_import_releases_archives_and_transfers_only_complete_store(self):
        for fail in (None, 'upload', 'rootfs', 'create'):
            with self.subTest(fail=fail), tempfile.TemporaryDirectory() as tmp:
                work = Path(tmp)
                root = work / 'sysroot'
                root.mkdir()
                (root / 'payload').write_bytes(b'data')
                cleanup = ReportedCleanup({})
                def upload(client, source, destination):
                    with tarfile.open(source) as archive:
                        member = archive.getmember('./payload')
                        self.assertEqual((0, 0), (member.uid, member.gid))
                        self.assertEqual(b'data', archive.extractfile(member).read())
                    self.assertEqual(benchmark.digest(Path(source)), cleanup.report['importArchiveSha256'])
                    shutil.copyfile(source, destination)
                    if fail == 'upload': raise OSError(fail)
                def shell(line):
                    args = shlex.split(line)
                    if args[0] == 'id':
                        return '2000\n' + tmp + '\n'
                    if args[0].endswith('/libshroot_guest_image.so'):
                        self.assertFalse(list(work.glob('compile-import-*')))
                        path = Path(args[2])
                        if args[1] == 'rootfs': self.assertTrue(path.is_file())
                        if args[1] == 'create': self.assertFalse((path.parent / 'root.tar').exists())
                        Path(args[3]).mkdir()
                        if args[1] == fail: raise OSError(fail)
                        return ''
                    return subprocess.check_output(args, text=True)
                def prepare():
                    return benchmark.prepare_store(None, Mock(upload=upload), shell, cleanup,
                                                   root, work, '/runtime')
                if fail:
                    with self.assertRaisesRegex(OSError, fail): prepare()
                    self.assertFalse(Path(cleanup.report['directory']).exists())
                else:
                    store = Path(prepare())
                    self.assertTrue(store.is_dir())
                    self.assertEqual({'image', 'store'}, {p.name for p in store.parent.iterdir()})
                self.assertFalse(list(work.glob('compile-import-*')))

    def test_watch_tree_releases_only_its_own_directory(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'fixture tree'
            def guest(script):
                return subprocess.run(['sh', '-c', script], check=True, capture_output=True, text=True).stdout
            def tree(): return watch_tree(guest, ReportedCleanup({}), str(path))
            with self.assertRaises(ValueError), tree() as owned:
                self.assertTrue(owned)
                (path / 'partial').touch()
                raise ValueError('preparation failed')
            self.assertFalse(path.exists())
            path.mkdir()
            (path / 'existing').touch()
            with tree() as owned: self.assertFalse(owned)
            self.assertTrue((path / 'existing').is_file())
            shutil.rmtree(path)
            path.symlink_to(tmp)
            with self.assertRaises(subprocess.CalledProcessError), tree():
                self.fail('symlink admitted')
            self.assertTrue(path.is_symlink())

    def test_target_is_geometric_per_workload(self):
        summary = {mode: {"medianSeconds": value} for mode, value in
                   (("chroot", 1), ("proot", 9), ("guest", 3))}
        result = benchmark.performance_target(summary)
        self.assertEqual(3, result['seconds'])
        self.assertEqual(1, result['guestOverTarget'])
        self.assertTrue(result['met'])
        summary['guest']['medianSeconds'] = 4
        self.assertFalse(benchmark.performance_target(summary)['met'])
        self.assertIsNone(benchmark.performance_target({'guest': summary['guest']}))
        for value in (0, -1, float('nan'), float('inf')):
            summary['guest']['medianSeconds'] = value
            with self.assertRaises(ValueError):
                benchmark.performance_target(summary)

    def test_preserves_all_blocks_and_sub_centisecond_timing(self):
        rows = records()
        measured = benchmark.loop_measurement(output(rows), 'file-stat', 1024, 4)
        self.assertEqual(rows, measured['blocks'])
        self.assertAlmostEqual(0.010, measured['workSeconds'])
        self.assertAlmostEqual(0.001, measured['firstBlockSeconds'])
        self.assertAlmostEqual(0.0035, measured['tailBlockSeconds'])

    def test_readiness_uses_one_block(self):
        for workload in ('poll', 'epoll', 'memory'):
            with self.subTest(workload=workload):
                measured = benchmark.loop_measurement(output(records(workload, (0.123,))), workload, 1024, 8)
                self.assertEqual(0.123, measured['workSeconds'])

    def test_rejects_partial_duplicate_or_mismatched_results(self):
        rows = records()
        for invalid in ([], rows[:-1], [rows[0]] * 4, list(reversed(rows)),
                        [dict(row, workload='file-open') for row in rows],
                        [dict(row, iterations=512) for row in rows],
                        *[[dict(row, seconds=value) for row in rows]
                          for value in (0, -1, float('nan'), float('inf'))]):
            with self.subTest(invalid=invalid):
                with self.assertRaises(ValueError):
                    benchmark.loop_measurement(output(invalid), 'file-stat', 1024, 4)

    def test_affinity_checks_both_endpoints(self):
        text = 'MD_AFFINITY before 00000000,0000000f\nMD_AFFINITY after f\n'
        self.assertEqual('f', benchmark.affinity_measurement(text, 15)['after'])
        for invalid in (text.replace('after f', 'after 3'), text.replace('before', 'after'), ''):
            with self.assertRaises(ValueError):
                benchmark.affinity_measurement(invalid, 15)
        with self.assertRaises(ValueError):
            benchmark.affinity_measurement(text, 3)

    def test_priority_is_equal_without_boosting_guests(self):
        text = 'MD_NICE before 0\nMD_NICE after 0\n'
        self.assertEqual({'before': 0, 'after': 0}, benchmark.priority_measurement(text))
        for invalid in ('', text.replace('before', 'after'), text.replace('after 0', 'after -10'),
                        text.replace('before 0', 'before 1')):
            with self.assertRaises(ValueError):
                benchmark.priority_measurement(invalid)


if __name__ == '__main__':
    unittest.main()
