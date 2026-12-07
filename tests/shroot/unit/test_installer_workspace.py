"""Installer transport custody; no network, package manager or retained real store."""
import io
import json
from contextlib import redirect_stdout
from pathlib import Path
import shlex
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import test_installer as installer


class InstallerWorkspaceTest(unittest.TestCase):
    def run_driver(self, fault=None, *, resume=False):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        receipt = root / 'result.json'
        argv = ['fixture', '--distro', 'alpine', '--gui', 'none', '--name', 'alpine',
                '--downloads', '/fixture/cache', '--output', str(receipt)]
        if resume:
            argv.append('--resume')
        log = []
        def call(name, options=None):
            if name == 'get_state': return {'app': {}}
            if name == 'console.open': return {'sessionId': 'ours'}
            self.assertEqual('ours', options['sessionId'])
            if name == 'console.close': return {}
            self.assertEqual('console.execute', name)
            cmd = shlex.split(options['command'])
            log.append(cmd)
            code, out = 0, ''
            if cmd[0] == 'id':
                out = '2000\n' + str(root)
            elif cmd[:3] == ['magicdesk', 'linux', 'inspect']:
                out = '{}'
            elif cmd[-1] == '--resume':
                if fault == 'lost': raise OSError('transport lost')
                if fault == 'exit': code = 7
            elif cmd[-2:-1] == ['probe'] and 'mkdir -m 700' in cmd[-3] and fault == 'collision':
                code = 1
            return dict(exitCode=code, output=out)
        transport = Mock()
        transport.upload.return_value = {}
        if fault == 'download':
            transport.download.side_effect = OSError('no log transport')
        with (patch.object(sys, 'argv', argv),
              patch.object(installer, 'connect', return_value=(Mock(call=call), transport)), redirect_stdout(io.StringIO())):
            if fault:
                with self.assertRaises((OSError, RuntimeError)): installer.main()
            else:
                installer.main()
        return json.loads(receipt.read_text()), log, transport

    def test_success_and_confirmed_failure_remove_only_the_run_probe(self):
        for fault in (None, 'exit', 'collision'):
            with self.subTest(fault=fault):
                report, log, transport = self.run_driver(fault)
                self.assertEqual(fault is None, report['passed'])
                self.assertTrue(report['workspaceRemoved'] and report['consoleClosed'])
                probe = report['guestProbe']
                self.assertEqual('/home/mdtester/.' + Path(report['directory']).name, probe)
                probes = [cmd for cmd in log if cmd[-2:] == ['probe', probe]]
                self.assertIn('mkdir -m 700', probes[0][-3])
                self.assertEqual(fault != 'collision', report.get('guestProbeRemoved', False))
                self.assertEqual(fault != 'collision', any(cmd[-3].startswith('rm -f') for cmd in probes))
                self.assertEqual(fault is None, any('test "$(cat' in cmd[-3] for cmd in probes))
                transport.download.assert_called_once()
                self.assertNotIn('pendingInstallerLog', report)
                self.assertEqual('passed', report['phases']['freshInstall'])
                self.assertEqual(fault is None, report['phases'].get('userDataAfterResume') == 'passed')
                if fault == 'exit':
                    self.assertEqual('failed', report['phases']['resume'])
                self.assertTrue(any('--downloads' in cmd and cmd[cmd.index('--downloads') + 1] == '/fixture/cache'
                                    for cmd in log))

    def test_existing_store_is_never_reported_as_a_clean_install(self):
        report, _, _ = self.run_driver(resume=True)
        self.assertEqual({'resumeExisting': 'passed', 'resume': 'passed', 'userDataAfterResume': 'passed'},
                         report['phases'])

    def test_unknown_install_or_uncollected_log_preserves_evidence(self):
        for fault in ('lost', 'download'):
            with self.subTest(fault=fault):
                report, log, transport = self.run_driver(fault)
                self.assertTrue(report['workspaceRetained'] and report['consoleClosed'])
                self.assertFalse(report['workspaceRemoved'] or report['passed'])
                self.assertIn('pendingInstallerLog', report)
                self.assertEqual(fault == 'lost', bool(report.get('commandUnconfirmed')))
                self.assertEqual('unconfirmed' if fault == 'lost' else 'passed', report['phases']['resume'])
                self.assertEqual(fault == 'download', bool(report.get('guestProbeRemoved')))
                self.assertNotIn('rm', [c[0] for c in log])
