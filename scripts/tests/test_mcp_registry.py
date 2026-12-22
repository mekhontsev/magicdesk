import base64
import io
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import ssh_forwards
import mcp_remote
from remote_peer import key, local_ssh


def public(number):
    return base64.b64encode(b"\0\0\0\x0bssh-ed25519\0\0\0\x20" + bytes([number]) * 32).decode()


HEADER = "# MagicDesk SSH v1 ports 18765 18766\n"
PHONE = "ssh-ed25519 " + public(1) + " magicdesk:" + "ab" * 32
HOST = "ssh-ed25519 " + public(2)


class RegistryTest(unittest.TestCase):
    def test_pool_and_per_key_limits(self):
        phones = ssh_forwards.Registry(HEADER)
        self.assertEqual(phones.register("first", public(1)), 18765)
        self.assertEqual(phones.register("first", public(1)), 18765)
        self.assertEqual(phones.serialize(), HEADER +
                         'restrict,port-forwarding,command="/bin/false",permitlisten="127.0.0.1:18765" '
                         f'ssh-ed25519 {public(1)} first\n')
        for args in [("first", public(2)), ("first", public(1), 18766), ("second", public(1)),
                     ("b", public(2), 18765), ("b", public(2), 22), ("b", public(2) + "\nx"),
                     ("x\nother", public(2)), ("x y", public(2))]:
            with self.subTest(args=args), self.assertRaises(ValueError):
                phones.register(*args)
        self.assertEqual(phones.register("second", public(2)), 18766)
        with self.assertRaisesRegex(ValueError, "No free"):
            phones.register("third", public(3))
        phones = ssh_forwards.Registry(phones.serialize())
        with self.assertRaises(ValueError):
            phones.revoke("first", public(2))
        phones.revoke("first", public(1))
        self.assertEqual(phones.register("third", public(3)), 18765)
        self.assertEqual(phones.devices["second"], (public(2), 18766))

    def test_refuse_unrelated_or_modified_files(self):
        row = ssh_forwards.entry("a", public(1), 18765)
        for data in ["", PHONE, HEADER + PHONE, HEADER.rstrip(), HEADER + row + row,
                     HEADER + row.replace("restrict,", ""), HEADER + row.replace("127.0.0.1", "0.0.0.0"),
                     HEADER.replace("18766", "18765"), HEADER + row.replace("18765", "20000")]:
            with self.subTest(data=data), self.assertRaises(ValueError):
                ssh_forwards.Registry(data)

    def test_invalid_requests_do_not_contact_server(self):
        with tempfile.TemporaryDirectory() as work, patch("ssh_forwards.subprocess.run") as run:
            path = Path(work) / "phone.json"
            for alias in ("-oProxyCommand=x", "host:path", "bad alias"):
                with self.assertRaises(ValueError):
                    ssh_forwards.registry(alias)
            with self.assertRaises(ValueError):
                ssh_forwards.ed25519(PHONE + "\n" + HOST)
            with self.assertRaises(FileNotFoundError):
                mcp_remote.pair(path / "missing", "test", "user@host", None, HOST, PHONE, registrar="registrar")
            mcp_remote.pair(path, "controller", "user@host", None, HOST, PHONE)
            with self.assertRaises(FileExistsError):
                mcp_remote.pair(path, "controller", "user@host", None, HOST, PHONE, registrar="registrar")
            with self.assertRaisesRegex(ValueError, "certificate"):
                mcp_remote.register(path, "registrar", None, PHONE[:-1] + "c")
            run.assert_not_called()


def sftp_server():
    client = shutil.which("sftp")
    if client:
        for path in (Path(client).parent.parent / "libexec/sftp-server",
                     Path("/usr/lib/openssh/sftp-server"), Path("/usr/libexec/openssh/sftp-server")):
            if path.is_file():
                return path


@unittest.skipUnless(sftp_server(), "requires the OpenSSH sftp-server binary")
class SftpTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.work = Path(folder.name)
        self.forwards = self.work / "forwards"
        self.forwards.write_text(HEADER)
        self.lock = self.work / ".forwards.lock"
        self.profile = self.work / "phone.json"
        run = subprocess.run

        def direct(command, **kwargs):
            self.assertEqual(command[-1], "registrar")
            kwargs["input"] = f'cd "{self.work}"\n' + kwargs["input"]
            return run(["sftp", "-D", sftp_server(), "-b", "-"], **kwargs)

        mock = patch("ssh_forwards.subprocess.run", direct)
        mock.start()
        self.addCleanup(mock.stop)

    def test_existing_profile_and_new_pairing(self):
        mcp_remote.pair(self.profile, "test", "user@host", 18765, HOST, PHONE)
        before = self.profile.read_bytes()
        mcp_remote.register(self.profile, "registrar", "one", PHONE)
        inode = self.forwards.stat().st_ino
        mcp_remote.register(self.profile, "registrar", "one", PHONE)
        self.assertEqual(self.forwards.stat().st_ino, inode)
        self.assertEqual(self.profile.read_bytes(), before)
        second = self.work / "two.json"
        invite = mcp_remote.pair(second, "test", "user@host", None, HOST, PHONE.replace(public(1), public(3)),
                                 registrar="registrar")
        self.assertIn(":18766:", invite)
        self.assertEqual(mcp_remote.Remote(second).forward, 18766)
        self.assertEqual(self.forwards.stat().st_mode & 0o777, 0o600)
        for secret in (mcp_remote.Remote(second).token, "ab" * 32, invite):
            self.assertNotIn(secret, self.forwards.read_text())
        ssh_forwards.registry("registrar", lambda phones: phones.revoke("one", public(1)))
        self.assertEqual(ssh_forwards.registry("registrar").devices, {"two": (public(3), 18766)})
        self.assertFalse(self.lock.exists())

    def test_foreign_file_and_existing_lock_are_preserved(self):
        self.forwards.write_text(PHONE)
        with self.assertRaises(ValueError):
            mcp_remote.pair(self.profile, "test", "user@host", None, HOST, PHONE, registrar="registrar")
        self.assertFalse(self.lock.exists())
        self.lock.mkdir()
        with self.assertRaises(OSError):
            mcp_remote.pair(self.profile, "test", "user@host", None, HOST, PHONE, registrar="registrar")
        self.assertTrue(self.lock.exists())
        self.assertFalse(self.profile.exists())
        self.assertEqual(self.forwards.read_text(), PHONE)

    def test_interruption_before_publish_leaves_previous_assignments(self):
        ssh_forwards.reserve("registrar", "first", public(3))
        before = self.forwards.read_bytes()
        transfer = ssh_forwards._sftp

        def interrupted(alias, work, batch):
            upload, rename, _ = batch.partition("\nrename ")
            transfer(alias, work, upload)
            if rename:
                self.assertTrue((self.lock / "new").exists())
                raise OSError("interrupted")

        with patch("ssh_forwards._sftp", interrupted), self.assertRaisesRegex(OSError, "interrupted"):
            mcp_remote.pair(self.profile, "test", "user@host", None, HOST, PHONE, registrar="registrar")
        self.assertEqual(self.forwards.read_bytes(), before)
        self.assertFalse(self.lock.exists())
        self.assertFalse(self.profile.exists())

    def test_standalone_forward_does_not_require_mcp(self):
        path = self.work / "workstation.pub"
        path.write_text(HOST + " workstation\n")

        def run(*args):
            with patch.object(sys, "argv", ["ssh_forwards.py", "registrar", *args]), \
                    patch.object(sys, "stdout", new_callable=io.StringIO) as output:
                ssh_forwards.main()
                return output.getvalue()

        self.assertEqual(run("add", "workstation", "--key", str(path)), "18765\n")
        self.assertEqual(run("list"), "workstation\t18765\n")
        run("revoke", "workstation", "--key", str(path))
        self.assertEqual(run("list"), "")


@unittest.skipUnless(os.environ.get("MAGICDESK_TEST_SSH"), "opt-in loopback OpenSSH fixture")
class PhonePermissionsTest(unittest.TestCase):
    def test_documented_server_roles(self):
        guide = (Path(__file__).resolve().parents[2] / "docs/ssh-forwards.md").read_text()
        policy = guide.split("```text\n", 1)[1].split("```", 1)[0]
        with tempfile.TemporaryDirectory() as root:
            work = Path(root)
            key(work, "host")
            config = work / "sshd_config"
            config.write_text('HostKey "' + str(work / "host") + '"\nSubsystem sftp internal-sftp\n' + policy)
            for user, direction, sessions in (("md-device", "remote", 1), ("md-controller", "local", 0)):
                raw = subprocess.check_output([shutil.which("sshd"), "-T", "-f", config,
                                               "-C", f"user={user},host=localhost,addr=127.0.0.1"], text=True)
                options = {k.lower(): v for k, v in (line.split(" ", 1) for line in raw.splitlines()
                                                      if " " in line)}
                ports = " ".join(f"127.0.0.1:{port}" for port in range(18765, 18769))
                self.assertEqual(options["gatewayports"], "no")
                self.assertEqual(options["allowtcpforwarding"], direction)
                self.assertEqual(options["maxsessions"], str(sessions))
                self.assertEqual(options["allowstreamlocalforwarding"], "no")
                self.assertEqual(options["forcecommand"], "none")
                if user == "md-device":
                    self.assertEqual(options["chrootdirectory"], "/srv/md-ssh")
                    self.assertEqual(options["permitopen"], "none")
                    self.assertEqual(options["permitlisten"], ports)
                else:
                    self.assertEqual(options["permitlisten"], "none")
                    self.assertEqual(options["permitopen"], ports)

    def test_phone_key_only_owns_its_reverse_forward(self):
        with tempfile.TemporaryDirectory(dir=Path.home()) as root:
            work = Path(root)
            phone = key(work, "handset")
            with local_ssh(work, phone_only=True) as (server, forward, host):
                mcp_remote.pair(work / "device.json", "test", server, None, host,
                                "ssh-ed25519 " + phone + " magicdesk:" + "ab" * 32,
                                registrar="registrar")
                other = ssh_forwards.registry("registrar").ports[1]

                def ssh(*args):
                    return subprocess.run(["ssh", "-oBatchMode=yes", "-oExitOnForwardFailure=yes",
                                           "-T", *args], capture_output=True, text=True, timeout=5)

                command = ssh("handset", "true")
                self.assertNotIn(command.returncode, (0, 255), command.stderr)
                sftp = subprocess.run(["sftp", "-b", "-", "handset"], input="pwd\n",
                                      capture_output=True, text=True, timeout=5)
                self.assertNotEqual(sftp.returncode, 0)
                blocked = ssh("-R", f"127.0.0.1:{other}:127.0.0.1:12345", "handset", "true")
                self.assertIn("remote port forwarding failed", blocked.stderr)
                blocked = ssh("-W", f"127.0.0.1:{forward}", "handset")
                self.assertIn("administratively prohibited", blocked.stderr)
                ssh_forwards.registry("registrar", lambda phones: phones.revoke("device", phone))
                self.assertIn("Permission denied", ssh("handset", "true").stderr)
