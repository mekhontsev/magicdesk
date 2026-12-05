"""Matrix staging is distinct from both the installed store and a retained session."""
import os
import sys
import unittest
from unittest.mock import Mock, patch

from fixture_cleanup import finish_scratch_suite
import test_steamos_install as steamos


class ScratchSuiteTest(unittest.TestCase):
    def suite(self, mode='shell'):
        suite = Mock(base='/fixture/staging', report={'passed': True, 'store': '/installed/real'})
        suite.executor.mode, suite.executor.root = mode, suite.base
        return suite

    def test_device_scratch_only_removed_after_success(self):
        for mode in ('app', 'shell', 'local'):
            with self.subTest(mode=mode):
                suite = self.suite(mode)
                finish_scratch_suite(suite)
                if mode == 'local':
                    suite.command.assert_not_called()
                else:
                    suite.command.assert_called_once_with(['rm', '-rf', '--', suite.base], quiet=True)
                    self.assertTrue(suite.report['workspaceRemoved'])
                suite.finish.assert_called_once()

    def test_primary_failure_retains_staging_and_records_close_failure(self):
        suite = self.suite()
        suite.finish.side_effect = OSError('transport lost')
        with self.assertRaisesRegex(ValueError, 'guest failure') as error:
            try:
                raise ValueError('guest failure')
            finally:
                finish_scratch_suite(suite)
        self.assertEqual(suite.base, suite.report['workspaceRetained'])
        self.assertFalse(suite.report['passed'])
        self.assertIn('transport lost', error.exception.__notes__[0])
        suite.command.assert_not_called()

    def test_foreign_root_not_removed_and_failed_removal_is_not_a_pass(self):
        for borrowed in (False, True):
            suite = self.suite()
            if borrowed:
                suite.base = suite.report['store']
            suite.command.side_effect = OSError('busy')
            with self.assertRaisesRegex(RuntimeError, 'does not belong' if borrowed else 'busy'):
                finish_scratch_suite(suite)
            self.assertFalse(suite.report['passed'])
            if borrowed:
                suite.command.assert_not_called()
            suite.finish.assert_called_once()

    def test_steamos_uses_recipe_cache_unless_overridden_for_selected_identity(self):
        for mode, flags in (('app', []), ('shell', ['--downloads', '/cache/with spaces'])):
            suite = self.suite(mode)
            suite.command.return_value = '/installed/real'
            with patch.dict(os.environ, SHROOT_TEST_EXECUTOR=mode), patch.object(steamos, 'Suite', return_value=suite) as start, \
                    patch.object(sys, 'argv', ['test_steamos_install', '--resume', *flags]):
                steamos.main()
            self.assertEqual(mode, start.call_args.kwargs['executor'])
            install = suite.command.call_args_list[0].args[0]
            self.assertIn('--resume', install)
            if flags:
                self.assertEqual(flags[-1], install[install.index('--downloads') + 1])
            else:
                self.assertNotIn('--downloads', install)
