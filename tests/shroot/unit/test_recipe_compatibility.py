"""Verify the MagicDesk version floor of the pinned public installer."""
from pathlib import Path
import re
import subprocess
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import _bootstrap


class RecipeCompatibilityTest(unittest.TestCase):
    def test_this_apk_meets_the_installer_floor(self):
        help_text = subprocess.check_output(['sh', str(_bootstrap.RECIPE), '--help'], text=True)
        floor = re.search(r'requires MagicDesk ([0-9.]+) or newer \(versionCode ([0-9]+)\)', help_text)
        self.assertIsNotNone(floor, help_text)
        properties = dict(line.split('=', 1) for line in
                          (_bootstrap.SOURCE / 'gradle.properties').read_text().splitlines()
                          if '=' in line and not line.startswith('#'))
        minimum, current = int(floor[2]), int(properties['magicDeskVersionCode'])
        self.assertLessEqual(minimum, current)
        if minimum == current:
            self.assertEqual(floor[1], properties['magicDeskVersionName'])
