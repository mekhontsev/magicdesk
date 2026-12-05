#!/usr/bin/env python3
"""Optional Turnip discovery: profile gating and real shell-UID device semantics.

Uses a prepared test environment with working Turnip; restores its selection.
"""
import _bootstrap
import argparse
from pathlib import Path
from test_oci_services import Suite
from kernel_profile import KernelProfile
from fixture_cleanup import finish_scratch_suite

POLICY = '/etc/shroot/render-node'
SAVE_POLICY = '''lock=$1.test-save
mkdir -m 700 "$lock"
if test -e "$1" || test -L "$1"; then
    mv -- "$1" "$lock/original" || { rmdir "$lock"; exit 1; }
fi'''
RESTORE_POLICY = '''lock=$1.test-save
rm -f -- "$1"
if test -e "$lock/original" || test -L "$lock/original"; then
    mv -- "$lock/original" "$1"
fi
rmdir "$lock"'''


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('build', type=Path)
    parser.add_argument('store')
    KernelProfile.add_argument(parser)
    args = parser.parse_args()
    suite = Suite(args.build / 'render-results', args.build, kernel_profile=args.kernel_profile)
    target = '/tmp/md-render-' + suite.report['id']
    prefix = [suite.runner, '--store', args.store, '--user', '0:0']
    saved = False
    target_created = False
    try:
        suite.command(prefix + ['--', '/bin/sh', '-ec',
            'test -r /etc/magicdesk/mesa-prefix; mkdir -p /etc/shroot; ' + SAVE_POLICY, 'save', POLICY])
        saved = True
        suite.command(prefix + ['--', '/bin/sh', '-ec',
            'test ! -e /sys/class/drm; printf "turnip\\n" > /etc/shroot/render-node'])
        if suite.kernel_profile.options:
            output = suite.command(prefix + ['--', '/bin/sh', '-ec',
                'test ! -e /sys/class/drm; printf "PASS optional render node absent\\n"'])
            assert 'render-node unavailable:' in output and 'PASS optional render node absent' in output
        suite.command(prefix + ['--', '/bin/sh', '-ec',
            'printf "turnip-completion-v1\\n" > /etc/shroot/render-node'])
        filename = 'libshroot_guest_test_render_guest.so'
        suite.upload(args.build / filename, suite.base + '/' + filename)
        suite.chmod('755', suite.base, suite.base + '/' + filename)
        suite.command(prefix + ['--', '/bin/mkdir', target])
        target_created = True
        suite.command(prefix + ['--bind', suite.base, target, '--', '/bin/sh', '-ec',
            'for node in /sys/class/drm/renderD*; do test -e "$node"; '
            + target + '/' + filename + ' /dev/dri/${node##*/}; done'])
        suite.report['passed'] = True
    finally:
        try:
            if target_created:
                suite.command(prefix + ['--', '/bin/rmdir', target])
        finally:
            try:
                if saved:
                    suite.command(prefix + ['--', '/bin/sh', '-ec', RESTORE_POLICY, 'restore', POLICY])
            finally:
                finish_scratch_suite(suite)


if __name__ == '__main__':
    main()
