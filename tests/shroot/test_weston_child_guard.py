#!/usr/bin/env python3
"""Public-API Weston guard proof; all installed binaries remain unchanged."""
import _bootstrap
import argparse
from pathlib import Path
from test_oci_services import Suite


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--name', required=True)
    args = parser.parse_args()
    out = Path('build/weston-child-guard') / args.name
    suite = Suite(out)
    target = '/tmp/md-weston-child-' + suite.report['id']
    target_created = False
    try:
        info = suite.installed_environment(args.name)
        assert not info['launches'], 'Keep this experiment isolated'
        suite.report['environment'] = info
        for name in ('weston-child-guard.c', 'weston-child-probe.c', 'weston-child-build.py', 'compositor_cache.py'):
            suite.upload(_bootstrap.fixture(name), suite.base + '/' + name)
        suite.command(['chmod', '-R', 'a+rX', suite.base])
        suite.chmod('777', suite.base)
        suite.command([suite.runner, '--store', info['store'], '--', '/bin/mkdir', target])
        target_created = True
        suite.command([suite.runner, '--store', info['store'], '--bind', suite.base, target,
                       '--', '/usr/bin/python3', target + '/weston-child-build.py'])
        suite.report['passed'] = True
    finally:
        try:
            for name in ('result.json', 'libmd-weston-child.so', 'probe'):
                if suite.command(['/system/bin/sh', '-c', 'test ! -f "$1" || printf present', 'sh', suite.base + '/' + name], quiet=True):
                    suite.download(suite.base + '/' + name, out / name, overwrite=True)
        finally:
            try:
                if target_created:
                    suite.command([suite.runner, '--store', info['store'], '--', '/bin/rmdir', target])
            finally:
                try:
                    suite.command(['rm', '-rf', suite.base])
                finally:
                    suite.finish()


if __name__ == '__main__':
    main()
