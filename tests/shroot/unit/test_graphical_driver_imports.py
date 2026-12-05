"""Importing a matrix driver must not parse CLI arguments or acquire a device."""
from pathlib import Path
import subprocess
import sys
import unittest


class GraphicalDriverImportsTest(unittest.TestCase):
    def test_import_does_not_start_device_qualification(self):
        drivers = ("test_gnome_runtime", "test_kwin_binary_desktop", "test_kwin_binary_module",
                   "test_weston_child_desktop", "test_weston_child_guard")
        code = """
import argparse, importlib, sys
from unittest.mock import patch
import _bootstrap, test_oci_services
with patch.object(argparse.ArgumentParser, "parse_args", side_effect=AssertionError("parsed CLI")), \\
     patch.object(test_oci_services, "Suite", side_effect=AssertionError("acquired device")):
    for module in sys.argv[1:]:
        importlib.import_module(module)
"""
        subprocess.run([sys.executable, "-c", code, *drivers], cwd=Path(__file__).resolve().parents[1],
                       check=True, timeout=15)
