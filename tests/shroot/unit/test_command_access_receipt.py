"""The command-channel qualification consumes only its own completed child result."""
import json
from pathlib import Path
import shlex
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

import _bootstrap
import test_command_access as fixture


class CommandAccessReceiptTest(unittest.TestCase):
    def test_late_failure_is_not_three_successful_checks(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'build').mkdir()
            client = Mock()

            def checks(_, records):
                records.extend([dict(exitCode=0, output='COMMAND_CHECK_OK')] * 3)
                raise RuntimeError('last command failed')

            def invoke(name, args=None):
                if name == 'get_state':
                    return dict(workspaces=[], limits=dict(active=dict(maximumAccess='app_only')), app={})
                if name == 'device.keep_awake':
                    return dict(leaseId='fixture')
                if name == 'terminal.open':
                    result = Path(shlex.split(args['command'])[-1])
                    self.assertFalse(result.exists())
                    with self.assertRaisesRegex(RuntimeError, 'last command failed'):
                        fixture.termux_child(SimpleNamespace(result=result))
                    self.assertFalse(result.with_suffix('.pending').exists())
                    return dict(terminalId='ours')
                if name == 'terminal.list':
                    return dict(terminals=[dict(terminalId='ours')])
                if name == 'terminal.close':
                    raise OSError('close failed')
                if name == 'device.release_awake':
                    return {}
                self.fail(name)

            client.call.side_effect = invoke
            with patch.object(_bootstrap, 'SOURCE', root), patch.object(fixture, 'client', return_value=client), \
                    patch.object(fixture, 'termux_checks', side_effect=checks), \
                    patch.object(sys, 'argv', ['fixture', '--access', 'app_only']), \
                    self.assertRaisesRegex(AssertionError, 'last command failed'):
                fixture.main()
            report = json.loads((root / 'build/command-access-app_only.json').read_text())
            self.assertFalse(report['passed'])
            self.assertIn('last command failed', report['failure'])
            self.assertIn('close failed', report['cleanupErrors'][0])
            client.call.assert_any_call('device.release_awake', {'leaseId': 'fixture'})
