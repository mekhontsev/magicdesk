#!/usr/bin/env python3
"""Run the public installer and verify settings inside a named test environment."""
import _bootstrap
import argparse
from contextlib import ExitStack
from app_files import AppFiles
from fixture_cleanup import ReportedCleanup
from magicdesk_executor import connect, source_root
from shell_workspace import console_workspace
import json
from pathlib import Path
import re
import shlex


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--distro', required=True)
    parser.add_argument('--gui', default='apps')
    parser.add_argument('--gpu', choices=('keep', 'auto', 'software', 'turnip'), default='keep')
    parser.add_argument('--jobs', type=int, choices=range(1, 9), default=2)
    parser.add_argument('--dns', default='auto')
    parser.add_argument('--locale', default='en_US.UTF-8', help='Explicit guest locale to verify')
    parser.add_argument('--timezone', default='UTC', help='Explicit IANA timezone to verify')
    parser.add_argument('--package', action='append', default=[])
    parser.add_argument('--timeout', type=int, default=7200,
                        help='Installer command failure bound, including a source GPU build')
    parser.add_argument('--name', required=True, help='Dedicated fixture name; retained for graphics checks')
    parser.add_argument('--resume', action='store_true')
    parser.add_argument('--executor', choices=('app', 'shell'), default='shell')
    parser.add_argument('--library', help='Dedicated library owned by the selected executor')
    parser.add_argument('--downloads', help='Recipe download cache; independent of the environment library')
    parser.add_argument('--output', type=Path, help='Location of the installer receipt')
    parser.add_argument('--ipv4', action='store_true', help='Set XBPS FORCE_IPV4 for networks without working IPv6')
    args = parser.parse_args()
    if not re.fullmatch('[A-Za-z0-9][A-Za-z0-9_.-]{0,63}', args.name) or args.timeout <= 0:
        parser.error('Expected a valid environment name and positive command timeout')
    destination = args.output or source_root() / 'build' / ('installer-' + args.name + '.json')
    destination.parent.mkdir(parents=True, exist_ok=True)
    report = {'distro': args.distro, 'gui': args.gui, 'name': args.name, 'library': args.library,
              'ipv4': args.ipv4, 'gpu': args.gpu, 'jobs': args.jobs,
              'dns': args.dns, 'packages': args.package, 'locale': args.locale, 'timezone': args.timezone,
              'downloads': args.downloads, 'phases': {}, 'checks': [], 'passed': False}
    cleanup = ReportedCleanup(report)
    try:
        client, transport = connect(timeout=args.timeout, request_timeout=args.timeout)
        report['app'] = client.call('get_state')['app']
        exercise(client, transport, cleanup, args, destination)
    finally:
        cleanup.write(destination)
        print(destination, flush=True)


def exercise(client, transport, cleanup, args, destination):
    report = cleanup.report
    def can_remove():
        return not (report.get('commandUnconfirmed') or report.get('pendingInstallerLog'))

    with (console_workspace(client, cleanup, 'installer', backend=args.executor,
                            can_remove=can_remove) as (console, directory), ExitStack() as releases):
        def command(argv):
            # EVENT_WAIT: command exit; transport deadline fails without replaying a running install.
            try:
                result = client.call('console.execute', {'sessionId': console, 'command': shlex.join(argv)})
            except BaseException:
                report['commandUnconfirmed'] = argv
                raise
            report['checks'].append({'argv': argv, **result})
            print(result['output'], flush=True)
            if result['exitCode'] != 0:
                raise RuntimeError(result)
            return result['output']

        report['executor'] = {'mode': args.executor, 'uid': report['workspaceUid']}
        if args.library:
            command(['export', 'MAGICDESK_GUEST_HOME=' + args.library])
        if args.ipv4:
            command(['export', 'FORCE_IPV4=1'])
        source = source_root() / 'scripts/install_linux.sh'
        script = directory + '/install_linux.sh'
        files = AppFiles(client, console=console) if args.executor == 'app' else None
        report['upload'] = files.transfer(script, source, upload=True) if files else transport.upload(client, source, script)
        invocation = ['sh', script, '--yes', '--name', args.name, '--distro', args.distro,
                      '--gui', args.gui, '--locale', args.locale, '--timezone', args.timezone,
                      '--create-user', 'mdtester', '--fonts', 'basic', '--package', 'jq',
                      '--gpu', args.gpu, '--jobs', str(args.jobs)]
        for package in args.package:
            invocation += ['--package', package]
        if args.downloads:
            invocation += ['--downloads', args.downloads]
        invocation += ['--resume'] if args.resume else ['--dns', args.dns]
        remote_log = directory + '/installer.log'
        local_log = destination.parent / (Path(directory).name + '.log')
        command(['touch', remote_log])
        report['pendingInstallerLog'] = remote_log
        print('Installer output: ' + remote_log, flush=True)

        def collect_log():
            if not report.get('commandUnconfirmed'):
                with cleanup.step('collect installer log'):
                    if files:
                        files.transfer(remote_log, local_log)
                    else:
                        transport.download(client, remote_log, local_log)
                    report['installerLog'] = str(local_log)
                    del report['pendingInstallerLog']
        releases.callback(collect_log)

        def install(argv):
            command(['sh', '-c', 'log=$1; shift; "$@" >>"$log" 2>&1 || '
                     '{ code=$?; tail -c 8192 "$log"; exit "$code"; }', 'installer-log', remote_log, *argv])
        def phase(name, action, argv):
            try:
                action(argv)
            except BaseException:
                report['phases'][name] = 'unconfirmed' if report.get('commandUnconfirmed') else 'failed'
                raise
            report['phases'][name] = 'passed'

        phase('resumeExisting' if args.resume else 'freshInstall', install, invocation)
        inspect = command(['shroot', 'inspect', args.name])
        report['environment'] = json.loads(inspect)
        checks = ('set -eu\ncat /etc/os-release\n'
                  'test "$(cat /etc/locale.conf)" = ' + shlex.quote('LANG=' + args.locale) + '\n'
                  'test "$(readlink /etc/localtime)" = ' + shlex.quote('/usr/share/zoneinfo/' + args.timezone) + '\n'
                  'test "$(id -u mdtester)" -ge 1000\n'
                  'jq -n 42\n'
                  'if command -v mousepad; then command -v thunar; command -v xfce4-terminal; '
                  'dbus-run-session -- dbus-send --session --print-reply '
                  '--dest=org.freedesktop.DBus / org.freedesktop.DBus.ListNames; fi\n')
        if args.gui not in ('none', 'keep'):
            checks += ('bash -n /usr/local/bin/magicdesk-audio-session\n'
                       'sh -n /usr/local/bin/magicdesk-desktop-session\n'
                       'for program in pipewire pipewire-pulse wireplumber pw-link; do command -v "$program"; done\n'
                       'for library in libudev.so.1 libSDL2-2.0.so.0; do\n'
                       '  found=no\n'
                       '  for path in /usr/lib/"$library" /usr/lib64/"$library" /usr/lib/*-linux-gnu/"$library"; do\n'
                       '    [ ! -e "$path" ] || found=yes\n'
                       '  done\n'
                       '  [ "$found" = yes ] || { echo "Missing library: $library" >&2; exit 1; }\n'
                       'done\n')
        command(['shroot', 'exec', args.name, '--user', 'root', '--', '/bin/sh', '-c', checks])
        login_locale_check = ('set -eu; test "$LANG" = ' + shlex.quote(args.locale) + '; '
                              'test "${LC_ALL:-$LANG}" = ' + shlex.quote(args.locale) + '; ')
        probe = '/home/mdtester/.' + Path(directory).name
        report['guestProbe'] = probe
        login = ['shroot', 'login', args.name, '--user', 'mdtester', '--', '/bin/sh', '-lc']
        command([*login, login_locale_check + 'locale; test "$HOME" = /home/mdtester; mkdir -m 700 "$1"; '
                 'if ! printf retained > "$1/data"; then rm -f "$1/data"; rmdir "$1"; exit 1; fi', 'probe', probe])
        def remove_probe():
            if not report.get('commandUnconfirmed'):
                with cleanup.step('remove guest resume probe'):
                    command([*login, 'rm -f -- "$1/data" && rmdir -- "$1"', 'probe', probe])
                    report['guestProbeRemoved'] = True
        releases.callback(remove_probe)
        phase('resume', install, ['sh', script, '--yes', '--name', args.name, '--resume'])
        phase('userDataAfterResume', command,
              [*login, login_locale_check + 'test "$(cat "$1/data")" = retained', 'probe', probe])
        report['passed'] = True


if __name__ == '__main__':
    main()
