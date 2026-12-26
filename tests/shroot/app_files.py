"""Inert fixture bytes owned by the app, without run-as or a privilege switch."""
import _bootstrap
import hashlib
import mcp_client
from pathlib import Path
import shlex
import shutil
from fixture_channel import run_channel


class AppFiles:
    def __init__(self, client, *, console=None):
        self.client = client
        self.owns_console = console is None
        self.console = client.call('console.open', dict(backend='app'))['sessionId'] if self.owns_console else console
        self.packaged = {}

    def upload(self, source, target, libraries, packaged_name=None, *, guest_only=False, **options):
        source = Path(source)
        if guest_only and packaged_name:
            raise ValueError('A guest payload cannot request an Android executable alias')
        name = packaged_name or source.name
        if packaged_name and (not name.startswith('libshroot_guest_') or '/' in name):
            raise ValueError('Invalid packaged fixture name')
        if name.startswith('libshroot_guest_'):
            with source.open('rb') as stream:
                if stream.read(4) == b'\x7fELF':
                    stream.seek(0)
                    digest = hashlib.file_digest(stream, 'sha256').hexdigest()
                    if not libraries:
                        raise ValueError('Missing APK library directory for native fixture')
                    packaged = libraries + '/' + name
                    if packaged not in self.packaged:
                        actual = self.checksum(packaged, check=not guest_only)
                        if actual is None:
                            return self.transfer(target, source, upload=True, **options)
                        self.packaged[packaged] = actual
                    if self.packaged[packaged] != digest:
                        # Only the guest loader consumes this file. The APK is a local copy,
                        # not the authority for code executed inside the guest.
                        if guest_only:
                            return self.transfer(target, source, upload=True, **options)
                        raise RuntimeError(
                            f'Packaged execution requires the exact build of {name} in the APK. '
                            'For a standalone host check, upload the ELF to the app console and run '
                            'shroot exec --host=direct ./probe instead.')
                    try:
                        self.command(shlex.join(['cp', packaged, target]))
                    except mcp_client.DISCONNECTED:
                        # A lost reply is not permission to repeat a write.
                        # The staging contract is the exact bytes in this console.
                        if self.checksum(target, check=False) != digest:
                            raise
                    return dict(path=target, sha256=digest, packaged=packaged)
        return self.transfer(target, source, upload=True, **options)

    def command(self, command, check=True):
        value = self.client.call('console.execute', dict(sessionId=self.console, command=command))
        if check and value['exitCode']:
            raise RuntimeError(value['output'])
        return value

    def checksum(self, path, *, check=True):
        result = self.command(shlex.join(['sha256sum', str(path)]), check=check)
        return None if result['exitCode'] else result['output'].split()[0]

    def transfer(self, remote, local, *, upload=False, **options):
        # The loopback stream is local to the controller. For a paired phone,
        # bind every transfer to the very same App console (never Shell).
        if self.client.remote is not None:
            if upload:
                return mcp_client.upload(self.client, local, remote, console_session_id=self.console, **options)
            return mcp_client.download(self.client, remote, local, console_session_id=self.console, **options)

        def exchange(stream):
            with Path(local).open('rb' if upload else 'wb') as file:
                if upload:
                    shutil.copyfileobj(file, stream)
                else:
                    shutil.copyfileobj(stream, file)

        def invoke(hello, nc):
            command = (hello + ' | ' + nc + ' > ' + shlex.quote(str(remote)) if upload else
                       '( ' + hello + '; cat ' + shlex.quote(str(remote)) + ' ) | ' + nc)
            return self.command('set -o pipefail\n' + command)

        run_channel(invoke, exchange, accept_timeout=15, io_timeout=120, finish_timeout=125)
        with Path(local).open('rb') as file:
            digest = hashlib.file_digest(file, 'sha256').hexdigest()
        actual = self.checksum(remote)
        if digest != actual:
            raise IOError('Fixture transfer checksum mismatch')
        return dict(path=str(remote), sha256=digest)

    def close(self):
        if self.owns_console:
            self.client.call('console.close', dict(sessionId=self.console))
