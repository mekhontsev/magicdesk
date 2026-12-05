"""Admit a retained KWin fixture only within the selected executor's scratch."""
from pathlib import PurePosixPath

from shell_workspace import workspace_leaf


# Private binaries embed this guest path. Acquire it for each build or launch,
# independently of whether the executor-side artifacts are retained.
def mountpoint(suite, store, *, create):
    op = 'mkdir' if create else 'rmdir'
    suite.command([suite.runner, '--store', store, '--user', '0:0', '--', '/bin/sh', '-ec',
                   'PATH=/run/current-system/sw/bin:/usr/bin:/bin exec ' + op + ' "$1"',
                   'kwin-mountpoint', '/tmp/md-kwin-module'])


def retained_directory(suite, value, marker):
    path = PurePosixPath(value)
    base = PurePosixPath(suite.base)
    if (not path.is_absolute() or str(path) != value or path.parent != base.parent
            or path == base or path.name != workspace_leaf('oci-services', path.name.rpartition('-')[2])):
        raise ValueError('Expected a retained oci-services directory from this executor')
    suite.command(['/system/bin/sh', '-ec',
                   'test -d "$1" && test ! -L "$1" && test -f "$2" && test ! -L "$2"',
                   'kwin-workspace', value, str(path / marker)], quiet=True)
    return value
