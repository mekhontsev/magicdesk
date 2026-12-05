"""Private disposable scratch for Android shell probes, not retained Linux environments."""
from contextlib import contextmanager
from pathlib import PurePosixPath
import re
import shlex
import uuid

from fixture_cleanup import ReportedCleanup


def workspace_leaf(label, tag):
    if not re.fullmatch('[a-zA-Z0-9][a-zA-Z0-9._-]*', label) or not re.fullmatch('[a-f0-9]{32}', tag):
        raise ValueError('Invalid workspace name')
    return label + '-' + tag


@contextmanager
def shell_directory(execute, cleanup, label, *, retain_on_success=False, can_remove=None, backend='shell'):
    """Transfer only a fully prepared reusable store; otherwise remove acknowledged scratch."""
    name = 'md-' + workspace_leaf(label, uuid.uuid4().hex)
    env = execute('id -u && printf "%s\\n" "$TMPDIR"').splitlines()
    uid = int(env[0]) if len(env) == 2 and env[0].isascii() and env[0].isdecimal() else -1
    if not (backend == 'shell' and uid == 2000 or backend == 'app' and uid >= 10000 and 10000 <= uid % 100000 <= 19999):
        raise RuntimeError(f'Expected the selected Android {backend} UID and its temporary directory')
    parent = PurePosixPath(env[1])
    if not parent.is_absolute() or not parent.parts[1:] or '..' in parent.parts or str(parent) != env[1]:
        raise RuntimeError('Invalid shell temporary directory')
    path = str(parent / name)
    report = cleanup.report
    report.update(directory=path, workspaceUid=uid, workspaceRemoved=False)
    execute(shlex.join(['mkdir', '-m', '700', '--', path]))
    retained = False
    try:
        yield path
        retained = retain_on_success
    finally:
        if retained:
            report['workspaceRetained'] = True
        else:
            with cleanup.step('remove shell workspace'):
                if can_remove is not None:
                    # A failed ownership query is not permission to delete the directory.
                    report['workspaceRetained'] = True
                    if not can_remove():
                        raise RuntimeError('Guest completion unconfirmed; workspace retained')
                    report.pop('workspaceRetained')
                execute(shlex.join(['rm', '-rf', '--', path]))
                report['workspaceRemoved'] = True


@contextmanager
def console_workspace(client, cleanup, label, *, can_remove=None, backend='shell'):
    console = None
    report = cleanup.report
    report['consoleClosed'] = False

    def execute(command):
        result = client.call('console.execute', dict(sessionId=console, command=command))
        if result['exitCode'] != 0:
            raise RuntimeError(result)
        return result['output']

    try:
        console = client.call('console.open', {'backend': backend})['sessionId']
        with shell_directory(execute, cleanup, label, can_remove=can_remove, backend=backend) as directory:
            yield console, directory
    finally:
        if console is not None:
            with cleanup.step('close shell console'):
                client.call('console.close', {'sessionId': console})
                report['consoleClosed'] = True


@contextmanager
def shell_workspace(client, report, label, receipt):
    cleanup = ReportedCleanup(report)
    try:
        with console_workspace(client, cleanup, label) as owned:
            yield owned
    finally:
        cleanup.write(receipt)
        print('Report:', receipt, flush=True)
