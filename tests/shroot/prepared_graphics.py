"""Own the lifetime of a prepared Debian bundle used by a graphical Shell workflow."""
from hashlib import sha256
import json
import shlex
import time

from graphical_fixture import FixtureCleanup
from shell_workspace import console_workspace


def qualified_manifest(build, profiles, required_packages=()):
    manifest = json.loads((build / 'manifest.json').read_text())
    receipt = json.loads((build / 'results-shell' / 'device-results.json').read_text())
    checks = receipt['checks']
    if (manifest != receipt['manifest'] or manifest['profile'] not in profiles
            or not all(check['passed'] is True for check in checks)
            or not any(check['name'] == 'executor remains usable after cancellation' for check in checks)):
        raise ValueError('A complete passing Shell qualification for this prepared profile is required')
    missing = set(required_packages) - {p['name'] for p in manifest['packages']}
    if missing:
        raise ValueError('Missing prepared packages: ' + ', '.join(sorted(missing)))
    return manifest


def run_prepared(args, transport, client, report, receipt, workflow, *, import_store=True):
    cleanup = FixtureCleanup(report)
    removable = True
    try:
        with console_workspace(client, cleanup, 'graphics', can_remove=lambda: removable) as (console, root):
            archive = root + '/bundle.tar.gz'
            transport.upload(client, args.build / 'bundle.tar.gz', archive)
            # Shell qualification records package inputs, not a lease on its deleted device directory.
            manifest_sha = sha256((args.build / 'manifest.json').read_bytes()).hexdigest()
            commands = [shlex.join(['tar', '-xzf', archive, '-C', root]),
                        'cd ' + shlex.quote(root),
                        "printf '%s  manifest.json\\n' " + manifest_sha + ' | sha256sum -c -',
                        shlex.join(['rm', '--', archive])]
            if import_store:
                commands.append(shlex.join(['timeout', '180', root + '/libshroot_guest_service.so',
                                            '--import', root + '/rootfs', root + '/store']))
            # A lost reply is not completion of extraction or import.
            removable = False
            value = client.call('console.execute', dict(sessionId=console, command=' && '.join(commands)),
                                deadline=time.monotonic() + 300, request_timeout=300)
            removable = True
            if value['exitCode'] != 0:
                raise RuntimeError('Prepare graphical workspace: ' + value['output'])
            removable = False
            workflow(console, root, cleanup)
            removable = not cleanup.errors
    finally:
        cleanup.write(args.build / receipt)
