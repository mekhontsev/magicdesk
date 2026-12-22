"""The recovery driver must distinguish a lost receipt from actual owner loss."""
from pathlib import Path
import sys
import unittest
from unittest.mock import Mock, patch

drivers = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(drivers))
from fixture_cleanup import ReportedCleanup
import test_environment_recovery as driver


class RecoveryTest(unittest.TestCase):
    def setUp(self):
        self.client = Mock()
        self.cleanup = ReportedCleanup({})
        self.run = driver.Recovery(self.client, self.cleanup)

    def test_only_native_writer_with_exact_private_library_and_archive_matches(self):
        args = 'library /work/lib restore /backups/test file interrupted'
        native = '/runtime/libshroot_guest_image.so'
        owned = f'113 {native} --client-v2 0 {args}'
        other = '\n'.join((f'111 sh -c {native} {args}', f'112 {native} {args} --help',
                           owned.replace('/work/lib', '/peer/lib'), owned.replace('file', 'file2')))
        self.assertIsNone(driver.restore_pid(other, '/work/lib', '/backups/test file'))
        self.assertEqual(113, driver.restore_pid(other+'\n'+owned, '/work/lib', '/backups/test file'))
        with self.assertRaisesRegex(RuntimeError, 'Ambiguous'):
            driver.restore_pid(owned+'\n'+owned.replace('113', '114'), '/work/lib', '/backups/test file')

    def test_lost_start_and_unknown_or_foreign_observations_do_not_retire_work(self):
        self.client.call.side_effect = OSError('lost reply')
        with self.assertRaises(OSError):
            self.run.start('/owned', 'restore', '/input', '--name', 'interrupted')
        self.assertTrue(self.run.uncertain)
        self.assertIsNone(self.run.operation)
        self.run.operation = 'owned'
        for state, identity in [('unknown', 'owned'), ('completed','peer'), ('running','peer')]:
            with self.assertRaises(RuntimeError):
                self.run.finish(dict(state=state,operationId=identity))
            self.assertEqual(self.run.operation,'owned')
        self.run.finish(dict(state='cancelled',operationId='owned'), 'cancelled')
        self.assertIsNone(self.run.operation)

    def test_only_new_instance_can_replace_owned_handles(self):
        before = {'instanceId': 'old', 'package': 'example'}
        self.run.console, self.run.lease, self.run.operation = 'old-console', 'old-lease', 'old-job'
        self.client.call.side_effect = [OSError('disconnect'),
            dict(app=before, shell={'uid':2000}), OSError('disconnect'),
            dict(app={'instanceId':'new'}, shell={'uid':2000}), {'leaseId':'new-lease'}, {'sessionId':'new-console'}]
        with patch.object(driver.subprocess, 'run') as launch:
            with self.assertRaisesRegex(RuntimeError, 'new instance'):
                self.run.restart(before, 'example/.Main', Mock(ToolError=OSError))
            self.assertEqual(('old-console','old-lease','old-job'),(self.run.console,self.run.lease,self.run.operation))
            self.assertTrue(self.run.uncertain)
            self.run.restart(before, 'example/.Main', Mock(ToolError=OSError))
            self.assertEqual(2,launch.call_count)
        self.assertTrue(self.run.uncertain, 'new instance alone does not prove helper exit')
        self.assertEqual(('new-console','new-lease',None),(self.run.console,self.run.lease,self.run.operation))

    def test_partial_attach_releases_only_own_lease(self):
        for borrowed in (None,'existing'):
            run = driver.Recovery(self.client,self.cleanup,borrowed)
            self.client.call.reset_mock()
            self.client.call.side_effect = [dict(leaseId=borrowed or 'new'),OSError('no console'),{}]
            with self.assertRaises(OSError): run.attach()
            run.release()
            self.assertEqual(2 if borrowed else 3, self.client.call.call_count)
            if not borrowed:
                self.client.call.assert_called_with('device.release_awake',{'leaseId':'new'})

    def test_process_death_refuses_active_terminal_before_taking_a_lease(self):
        self.client.call.return_value = dict(shell={'uid':2000}, workspaces=[], graphics=[], homeLease=None,
                                             runtime=dict(selfTestRunning=False, terminalSessions=1))
        with self.assertRaisesRegex(RuntimeError, 'idle MagicDesk'):
            driver.exercise(self.client,Mock(),'/archive',True,self.cleanup)
        self.client.call.assert_called_once_with('get_state')
