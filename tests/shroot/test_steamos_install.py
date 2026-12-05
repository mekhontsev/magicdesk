#!/usr/bin/env python3
"""Install the official SteamOS image through the complete user-facing recipe.

Retains the named test environment for runtime and graphical checks. Uses the
installed APK's CLI and the selected executor's library and download cache.
"""
import _bootstrap
import argparse
from magicdesk_executor import source_root
from fixture_cleanup import finish_scratch_suite
import hashlib
import os
from pathlib import Path
from test_oci_services import Suite


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--name', default='steamos-recipe-check')
    parser.add_argument('--downloads', help='Override the selected executor\'s download cache')
    parser.add_argument('--executor', choices=('app', 'shell'), default=os.environ.get('SHROOT_TEST_EXECUTOR', 'shell'))
    parser.add_argument('--gui', choices=['plasma', 'keep'], default='plasma')
    parser.add_argument('--gpu', choices=['software', 'keep', 'auto', 'turnip'], default='software')
    parser.add_argument('--resume', action='store_true')
    args = parser.parse_args()
    if args.executor not in ('app', 'shell'):
        parser.error('The installed APK recipe requires an app or shell executor')
    installer = source_root() / 'scripts/install_linux.sh'
    fingerprint = hashlib.sha256(installer.read_bytes()).hexdigest()
    suite = Suite(Path('build/steamos-install-results'), executor=args.executor)
    try:
        suite.report.update(environment=args.name, installerSha256=fingerprint)
        suite.upload(installer, suite.base + '/install_linux.sh')
        options = ['--distro', 'steamos', '--name', args.name,
                   '--gui', args.gui, '--gpu', args.gpu, '--fonts', 'keep', '--yes']
        if args.downloads:
            options.extend(['--downloads', args.downloads])
        if args.resume:
            options.append('--resume')
        else:
            options.extend(['--dns', '1.1.1.1'])
        suite.command(['/system/bin/sh', suite.base + '/install_linux.sh', *options], timeout=3600)
        suite.report['store'] = suite.command(['shroot', 'path', args.name]).strip()
        suite.command(['shroot', 'exec', args.name, '--', '/bin/sh', '-ec',
                       'test "$(id -un)" = steamos; test -x "$HOME/.local/share/Steam/steamrtarm64/steam"; '
                       'test -x /usr/local/bin/magicdesk-steam-game; '
                       'for dir in "$HOME/.config" "$HOME/.cache"; do '
                       'if test -e "$dir"; then test -w "$dir" && test -x "$dir" || exit 1; fi; done; '
                       'cat /etc/os-release; id'])
        suite.report['passed'] = True
    finally:
        finish_scratch_suite(suite)


if __name__ == '__main__':
    main()
