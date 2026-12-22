"""MagicDesk integration tests reuse the selected Shroot checkout's fixtures."""
import os
from pathlib import Path
import sys

SOURCE = Path(__file__).resolve().parents[2]
RECIPE = SOURCE / 'vendor/shrootkit/shrootkit'
SHROOT = Path(os.environ.get('SHROOT_SOURCE', SOURCE / 'native/shroot')).resolve(strict=True)
SHROOT_TESTS = SHROOT / 'tests'
for directory in (SHROOT_TESTS, SOURCE / 'scripts'):
    if str(directory) not in sys.path:
        sys.path.insert(1, str(directory))
os.environ.setdefault('SHROOT_TEST_ADAPTER', 'magicdesk_executor')


def integration_build():
    directory = SOURCE / 'build'
    directory.mkdir(exist_ok=True)
    return directory
