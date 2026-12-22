import base64
import hashlib
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import mcp_remote as remote


class RemoteTest(unittest.TestCase):
    host = "ssh-ed25519 " + base64.b64encode(b"\0\0\0\x0bssh-ed25519\0\0\0\x20" + bytes(range(32))).decode()
    phone = host + " magicdesk:" + "ab" * 32

    def test_only_the_controller_gets_the_bearer(self):
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "controller"
            args = (path, "home", "phone@server", 18765, self.host, self.phone)
            invitation = remote.pair(*args)
            client = remote.Remote(path)
            self.assertNotIn(client.token, invitation)
            self.assertEqual(client.fingerprint.hex(), "ab" * 32)
            self.assertEqual(invitation.split(":")[:5], ["mdssh1", "phone", "server", "22", "18765"])
            self.assertEqual(base64.urlsafe_b64decode(invitation.split(":")[-1] + "="),
                             hashlib.sha256(client.token.encode()).digest())
            with self.assertRaises(FileExistsError):
                remote.pair(*args)
            path.chmod(0o644)
            with self.assertRaises(ValueError):
                remote.Remote(path)

    def test_invalid_endpoints_and_incomplete_public_keys_never_create_a_profile(self):
        with tempfile.TemporaryDirectory() as work:
            path = Path(work) / "controller"
            for server, port, key in [("phone@host,other", 18765, self.phone), ("phone@host", 22, self.phone),
                                      ("phone@host", 18765, self.host), ("phone@host", 18765, self.phone[:-1])]:
                with self.assertRaises(ValueError):
                    remote.pair(path, "home", server, port, self.host, key)
                self.assertFalse(path.exists())

    def test_stdio_does_not_reply_to_notifications_and_closes_its_transport(self):
        with patch.object(remote, "Remote") as transport, patch.object(sys, "stdin") as source, \
                patch.object(sys, "stdout", new_callable=io.StringIO) as output:
            source.buffer = io.BytesIO(b'{"method":"notifications/initialized"}\n{"id":2,"method":"ping"}\n')
            transport.return_value.post.side_effect = [b"", b'{"id":2,"result":{}}']
            remote.stdio(None)
            self.assertEqual(json.loads(output.getvalue()), {"id": 2, "result": {}})
            transport.return_value.close.assert_called_once()
