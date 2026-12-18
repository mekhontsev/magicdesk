"""Compile the production graphical launch contract for native device fixtures."""
import _bootstrap
from contextlib import contextmanager
import hashlib
from pathlib import Path
import shlex
import subprocess
import shutil
from magicdesk_executor import source_root
from shell_workspace import shell_directory


def recipe_command(script, tools=None, *, shell='/system/bin/sh', prefix=(), file=False):
    assert shell.startswith('/') and '\n' not in shell, 'Missing executor shell'
    # Assignment words, not env(1): APK shell paths may contain '='.
    selected = '' if tools is None else (
        'MAGICDESK_TOOLS=' + shlex.quote(tools) +
        ' MAGICDESK_ANDROID_SHELL=' + shlex.quote(shell) + ' ')
    return selected + shlex.join([*prefix, shell, *([] if file else ['-c']), script])


@contextmanager
def native_recipe_tools(command, cleanup, runtime):
    # The production launcher reads a shell script. Never point it at an ELF
    # or replace a possibly shared runtime/shroot with a test symlink.
    if not runtime.startswith('/'):
        raise ValueError('Staged native runtime must be an absolute device directory')
    with shell_directory(command, cleanup, 'recipe-tools') as directory:
        script = 'exec ' + shlex.quote(runtime + '/libshroot_guest_run.so') + ' "$@"'
        command("printf '%s\\n' " + shlex.quote(script) + ' > ' + shlex.quote(directory + '/shroot'))
        yield directory


def compile_recipe(classes):
    repo = source_root()
    modules = {
        'connection-runtime': ('LinuxConnectionContract', 'GuestNetworkProfile', 'GuestSessionOptions',
                               'GuestSessionCommand', 'ShellCommandLine'),
        'app': ('LinuxGraphicalEnvironment', 'GuestGraphicalConnection', 'AndroidWindowEnvironment', 'GuestLaunchPlan',
                'GuestEnvironment', 'GraphicalProtocol', 'LinuxAudioEnvironment', 'GamepadWire'),
    }
    sources = [Path(__file__).with_name('GraphicalRecipe.java'),
               *(repo / module / 'src/main/java/io/github/mekhontsev/magicdesk' / (name + '.java')
                 for module, names in modules.items() for name in names)]
    classes.mkdir(parents=True, exist_ok=True)
    session = repo / 'native/magicdesk_guest_session.sh'
    shutil.copyfile(session, classes / session.name)
    # EVENT_WAIT: compiler exit; expiry fails preparation before client launch.
    subprocess.run(['javac', '-d', str(classes), *map(str, sources)], check=True, timeout=30)
    return {str(path.relative_to(repo)) if path.is_relative_to(repo) else path.name:
            hashlib.sha256(path.read_bytes()).hexdigest() for path in [*sources, session]}
