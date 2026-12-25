"""Optional MagicDesk transport; no runtime or test assertions belong here."""
import _bootstrap
import mcp_client
from contextlib import ExitStack, contextmanager, nullcontext
import io
import os
from pathlib import Path
import shlex
import subprocess
import threading
import time
import uuid
from fixture_executor import deadline_seconds
from fixture_channel import run_channel
from shell_workspace import workspace_leaf

PACKAGE = 'io.github.mekhontsev.magicdesk'
PRIVATE_DIRECTORY = 'cache/guest-fixtures'


def source_root():
    return _bootstrap.SOURCE


def executor(output, mode, prefix, *, config=None, server=None):
    server = server or 'magicdesk'
    client, transport = connect(config, server)
    return MagicDeskExecutor(client, transport, output, mode, prefix, config=config, server=server)


def init_prepare():
    return subprocess.check_output(['sh', str(_bootstrap.RECIPE),
                                   '--print-init-prepare'], text=True)


def init_helper():
    return subprocess.check_output(['sh', str(_bootstrap.RECIPE),
                                   '--print-init-session'], text=True)


@contextmanager
def mcp_connection(remote=None, *, keep_awake=False):
    client, transport = connect(remote=remote)
    with client, client.awake() if keep_awake else nullcontext():
        yield client, transport


def connect(config=None, server='magicdesk', *, timeout=270, request_timeout=240, remote=None):
    options = dict(timeout=timeout, request_timeout=request_timeout)
    paired = os.environ.get('MAGICDESK_TEST_REMOTE')
    if paired:
        if remote is not None:
            raise ValueError('Multiple paired MCP profiles')
        remote = paired
    if remote is not None:
        if config is not None or server != 'magicdesk':
            raise ValueError('Choose a paired profile or a configured MCP server, not both')
        client = mcp_client.Client(profile=remote, **options)
        if paired and client.remote.fingerprint.hex() != os.environ.get('MAGICDESK_TEST_PEER'):
            raise ValueError('Paired phone identity changed')
        return client, mcp_client
    return mcp_client.Client.configured(config, server, **options), mcp_client


class MagicDeskExecutor:
    shell = '/system/bin/sh'
    command_shell = '"$MAGICDESK_ANDROID_SHELL"'

    def __init__(self, client, transport, output, mode=None, prefix='fixture', *, config=None, server='magicdesk'):
        self.client, self.transport = client, transport
        self.config, self.server = config, server
        self.files = None
        self.receipts = []
        self.executables = {}
        self.closed = False
        self.active = set()
        self.lock = threading.Lock()
        with ExitStack() as resources:
            self._resources = resources
            resources.enter_context(client)
            state = client.call('get_state')
            self.state = {key: state[key] for key in ('app', 'device')}
            self.output = Path(output)
            self.output.mkdir(parents=True, exist_ok=True)
            self.mode = mode or os.environ.get('SHROOT_TEST_EXECUTOR', 'shell')
            if self.mode not in ('shell', 'app'):
                raise ValueError('Unknown fixture executor: ' + self.mode)
            self.tag = uuid.uuid4().hex
            leaf = workspace_leaf(prefix, self.tag)
            self.console = client.call('console.open')['sessionId']
            resources.callback(self._close_console)
            if self.mode == 'app':
                from app_files import AppFiles
                self.files = AppFiles(client)
                resources.callback(self.files.close)
                self.receipt_home = self.files.command('printf %s "${MAGICDESK_ROOT:?}"')['output']
                result = self._app_command('printf "%s\\n" "${MAGICDESK_ROOT:?}"', 30)
                self.home = result['output'].strip()
                assert self.home.startswith('/data/'), self.home
            else:
                result = self.execute('id -u; cat /proc/self/attr/current')
                uid, selinux = result['output'].strip().splitlines()
                assert uid == '2000' and selinux.rstrip('\0') == 'u:r:shell:s0', result
                self.uid, self.selinux = int(uid), selinux.rstrip('\0')
                self.home = '/data/local/tmp/magicdesk'
            parent = self.home + '/cache/tmp'
            self.root = parent + '/' + leaf
            result = self.execute(shlex.join(['mkdir', '-p', '--', parent]) + ' && '
                                  + shlex.join(['mkdir', '-m', '700', '--', self.root]))
            if result['exitCode'] != 0:
                raise RuntimeError(result)
            self.directory = self.root
            self._resources = resources.pop_all()

    @property
    def evidence(self):
        return dict(mode=self.mode, uid=self.uid, selinux=self.selinux,
                    receipts=self.receipts, closed=self.closed)

    def _app_command(self, command, timeout, *, on_line=None):
        from fixture_app import run
        timeout = deadline_seconds(timeout)
        identity = uuid.uuid4().hex
        directory = self.output / ('app-command-' + identity)
        # The debug service owns the launch and receipt; its User console only
        # transports inert artifacts under that same application identity.
        with self.lock:
            if self._resources is None:
                raise RuntimeError('Fixture executor is closed')
            self.active.add(identity)
        try:
            report = run(self.client, self.console, self.files, self.receipt_home,
                         identity, directory, command, timeout, on_line=on_line)
        finally:
            with self.lock:
                self.active.discard(identity)
        receipt = directory / (identity + '.json')
        if not receipt.is_file():
            raise RuntimeError('Missing exact app launch receipt: ' + identity)
        self.receipts.append(str(receipt))
        assert report['runId'] == identity and report['finished'] and report['uid'] >= 10000, report
        assert 'untrusted_app' in report['selinux'], report['selinux']
        self.uid, self.selinux = report['uid'], report['selinux'].rstrip('\0')
        self.libraries = report['nativeLibraryDir']
        records = report['commands']
        assert len(records) == 1 and records[0]['name'] == 'shell', records
        record = records[0]
        if not record.get('completed'):
            raise TimeoutError('App command did not complete: ' + str(receipt))
        # A test's nonzero exit is data, not a transport failure. The driver
        # still verifies that the main MagicDesk process retained its identity.
        if not report['success']:
            raise RuntimeError(f'App fixture failed ({receipt}): ' + (report.get('error') or 'unconfirmed'))
        output = '' if on_line else (directory / (identity + '-shell.log')).read_text(errors='replace')
        self.files.command('rm -rf "${MAGICDESK_ROOT:?}/' + PRIVATE_DIRECTORY + '/runs/' + identity + '"')
        return dict(exitCode=record['exitCode'], output=output)

    def execute(self, command, timeout=120, *, capture=False, on_line=None):
        timeout = deadline_seconds(timeout)
        if on_line is not None:
            return self._stream(command, timeout, on_line)
        if getattr(self, 'directory', None):
            command = 'cd ' + shlex.quote(self.directory) + ' || exit\n' + command
        if self.mode == 'app':
            return self._app_command(command, timeout)
        if capture:
            # Console replies are bounded summaries. Diagnostic assertions need
            # the complete stream, transported as a file without rerunning it.
            name = 'command-' + uuid.uuid4().hex + '.log'
            # Cleanup may remove the workload root; its receipt has independent ownership.
            remote, local = self.root + '-' + name, self.output / name
            try:
                value = self._shell_command(
                    '(\n' + command + '\n) > ' + shlex.quote(remote) + ' 2>&1', timeout)
                self.download(remote, local)
                return dict(value, output=local.read_text(errors='replace'))
            finally:
                self._transport_command(shlex.join(['rm', '-f', '--', remote]))
        return self._shell_command(command, timeout)

    def _shell_command(self, command, timeout=120, *, client=None):
        timeout = deadline_seconds(timeout)
        return (client or self.client).call('console.execute', dict(sessionId=self.console, command=command),
                                           deadline=time.monotonic() + timeout, request_timeout=timeout)

    def _transport_command(self, command, *, client=None):
        result = self._shell_command(command, client=client)
        assert result['exitCode'] == 0, result
        return result['output']

    def upload(self, source, target, *, packaged_name=None, guest_only=False, **options):
        source = Path(source)
        if self.mode == 'shell':
            return self.transport.upload(self.client, source, target, **options)
        result = self.files.upload(source, target, self.libraries, packaged_name, guest_only=guest_only, **options)
        if 'packaged' in result and not guest_only:
            self.executables[target] = result['packaged']
        else:
            self.executables.pop(target, None)
        return result

    def chmod(self, mode, *targets):
        return self.execute(shlex.join(['chmod', mode, *targets]))

    def native_path(self, target):
        return self.executables.get(str(target), str(target))

    def host_tool(self, name):
        return '/system/bin/' + name

    def fork(self, prefix='server'):
        from fixture_executor import FixtureExecutor
        return FixtureExecutor.connect(self.output, self.mode, prefix,
                                       config=self.config, server=self.server)

    def _stream(self, command, timeout, on_line):
        if getattr(self.client, 'remote', None) is not None:
            if self.mode != 'app':
                raise ValueError('Live Shell streams require a local controller')
            return self._app_command(command, timeout, on_line=on_line)
        def exchange(stream):
            with io.TextIOWrapper(stream, encoding='utf-8', errors='replace') as text:
                for line in text:
                    on_line(line)

        def invoke(hello, nc):
            return self.execute('set -o pipefail\n{ ' + hello + '; (\n' + command + '\n) 2>&1; } | ' + nc, timeout)

        return run_channel(invoke, exchange, accept_timeout=min(20, timeout), io_timeout=timeout, finish_timeout=20)

    def download(self, source, target, **options):
        if self.mode == 'shell':
            return self.transport.download(self.client, source, target, **options)
        return self.files.transfer(source, target, **options)

    def _close_console(self):
        self.client.call('console.close', dict(sessionId=self.console),
                         deadline=time.monotonic() + 30, request_timeout=30)
        self.closed = True

    def close(self):
        with self.lock:
            resources, self._resources = self._resources, None
        if resources is not None:
            with resources:
                self.cancel()

    def cancel(self):
        with self.lock:
            active = tuple(self.active)
        if not active:
            return
        # The command owner is still collecting its receipt. A paired TLS
        # stream transports sequential requests only, even on cancellation.
        with ExitStack() as cleanup:
            peer = (cleanup.enter_context(self.client._peer())
                    if getattr(self.client, 'remote', None) is not None else self.client)
            for identity in active:
                self._transport_command(shlex.join(['am', 'start-foreground-service', '-n',
                    PACKAGE + '/.GuestFixtureService', '--es', 'operation', 'cancel',
                    '--es', 'runId', identity]), client=peer)
