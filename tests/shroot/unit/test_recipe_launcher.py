"""Verify the generated production recipe selects its requested test executor."""
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import tempfile
import unittest

from fixture_cleanup import ReportedCleanup
from graphical_recipe import compile_recipe, native_recipe_tools, recipe_command


class RecipeLauncherTest(unittest.TestCase):
    def test_installed_script_staged_script_and_raw_runner_are_not_interchangeable(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            shell = shutil.which('sh')
            classes, installed, staged = (root / name for name in ('classes', 'installed', 'stage = private'))
            compile_recipe(classes)
            recipe = subprocess.check_output(['java', '-cp', str(classes),
                'io.github.mekhontsev.magicdesk.GraphicalRecipe', 'routed', 'wayland',
                '/fixture', '/', '/bin/true'], text=True, timeout=20)
            env = dict(os.environ, MAGICDESK_ANDROID_SHELL=shell, MAGICDESK_TOOLS=str(installed),
                       MAGICDESK_GRAPHICS_ENDPOINT='/endpoint')
            for directory in [installed, staged]:
                directory.mkdir()
                (directory / 'shroot').write_text("printf '%s\\n' " + shlex.quote(directory.name) + ' "$1" "$2"\n')
            # PATH deliberately points at the other tool as in the old fixtures.
            env['PATH'] = str(staged) + ':' + env['PATH']
            def execute(command):
                return subprocess.check_output([shell, '-ec', command], env=env, text=True, timeout=10)
            for tools, expected in [(None, installed.name), (str(staged), staged.name)]:
                actual = execute(recipe_command(recipe, tools, shell=shell, prefix=['timeout', '5']))
                self.assertEqual([expected, '--store', '/fixture'], actual.splitlines())
            # A real ELF must be executed, not opened by sh as a script.
            subprocess.run(['cc', '-x', 'c', '-', '-o', str(staged / 'libshroot_guest_run.so')],
                           input='#include <stdio.h>\nint main(int n, char **v) {\n'
                                 '  if (n < 3) return 1; puts(v[1]); puts(v[2]); return 0;\n}\n',
                           text=True, check=True, timeout=20)
            def console(command):
                return '2000\n' + temp + '\n' if command.startswith('id -u') else execute(command)
            generated = root / 'recipe'
            generated.write_text(recipe)
            report = {}
            with native_recipe_tools(console, ReportedCleanup(report), str(staged)) as tools:
                actual = execute(recipe_command(str(generated), tools, shell=shell, file=True))
                self.assertEqual(['--store', '/fixture'], actual.splitlines())
            self.assertTrue(report['workspaceRemoved'])
            self.assertTrue((staged / 'shroot').is_file())
