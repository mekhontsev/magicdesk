# Remote MCP over SSH

Use this when the controller and phone cannot reach each other directly.
Both connect out to an SSH server you administer. The phone needs only
MagicDesk. The controller needs Python 3.10+ with TLS 1.3, OpenSSH and the
repository's [client scripts](../scripts/mcp_remote.py). No MagicDesk code
runs on the server. No public MCP port, domain or public certificate is needed.

## Before pairing

1. On the phone enable **Settings > Automation > Local MCP automation server**.
   Leave **MCP access over local network** off unless you also need direct LAN access.
   Select **Phone public key**. Send the entire line to the controller over
   a trusted channel and save it there as `phone.pub`. The `magicdesk:`
   comment contains the fingerprint of the phone's TLS certificate.
2. Obtain the SSH server's verified Ed25519 **public** host key from its
   administrator (normally `/etc/ssh/ssh_host_ed25519_key.pub`). Save it on
   the controller as `host.pub`. Never send the server's private key.
3. Configure the [SSH server](ssh-forwards.md) once. All devices share its
   public SSH port. Each device gets one private loopback port. The controller
   uses a local SSH alias for access to those ports, and optionally a separate
   alias for enrolling devices via SFTP. Verify the host key before using
   either alias. Both must authenticate non-interactively.

## Pair and connect

With the registry configured, the controller registers the phone's public
key, allocates a free port, saves a private profile and prints an invitation:

```sh
python3 scripts/mcp_remote.py pair tablet.json \
  --via md-controller --server md-device@ssh.example.org \
  --registry md-registry --host-key host.pub --phone-key phone.pub
```

Use your SSH aliases and a server name or IPv4 address reachable from the
phone. Append `:PORT` to `--server` for a non-default SSH port. The registry
name defaults to the profile filename without the extension; use `--name`
to choose a different label. To require a particular port, add `--forward`.

For a manually authorized key, omit `--registry` and specify the reserved
port (default 18765):

```sh
python3 scripts/mcp_remote.py pair tablet.json \
  --via md-controller --server md-device@ssh.example.org --forward 18765 \
  --host-key host.pub --phone-key phone.pub
```

Keep the new profile private (mode 0600, outside shared storage and
source control). It contains a fresh MCP bearer token. Only the invitation
printed on stdout goes to the phone. Send it over a trusted channel. On the
phone enable **Remote MCP access**, paste the invitation, verify the SSH
destination and confirm. **Ready** means that the SSH server accepted the
forward. Verify the complete path from the controller:

```sh
python3 scripts/mcp-client.py --remote tablet.json call get_state
```

For an MCP client with stdio support use `python3` with arguments
`/absolute/path/scripts/mcp_remote.py`, `stdio`, `/private/path/tablet.json`.
The [transfer and update client](automation.md#file-transfers-and-updates)
uses the same profile. No local or LAN bearer token is needed.
Python and OpenSSH run on the controller, not on the managed phone. Termux
is optional. The Android service owns the leases, operation IDs and update
receipts; another MCP client can follow the same [recovery rules](automation.md#controller-sessions).

## Existing pairing

If the phone is already paired with the same SSH user, host, host key
and ports, register it without changing its invitation or profile:

```sh
python3 scripts/mcp_remote.py register tablet.json --registry md-registry --phone-key phone.pub
```

This checks the TLS fingerprint in the supplied phone key against the profile
and requests the exact saved port. It cannot change the SSH destination on the
phone. A different destination needs a new invitation and owner confirmation.
Use [the registry commands](ssh-forwards.md#manage-devices) to list or revoke
assignments. Registration alone neither enables the phone nor proves it is online.

## Access and lifetime

- The phone opens a private loopback TLS listener on an assigned port. The
  SSH server can see connection metadata and interrupt traffic. The controller
  checks the exact phone certificate over TLS 1.3 before sending its bearer.
  The phone stores a verifier, not that bearer. SSH authentication alone
  does not grant MCP access.
- The new client can observe device state, app and task lists, events and
  diagnostics. This can reveal personal information, even without Shizuku.
  Revoking Shizuku does not revoke the app's own file access or the client's
  MCP permissions. Enable only the
  required [permissions](automation.md#permissions) under **Remote MCP permissions**.
  These do not elevate the app's Android privileges or enable Desktop.
- Remote access reconnects while the runtime is active. Android can suspend
  the app or the network. After a reboot, open MagicDesk. A lost connection
  does not cancel a command already accepted; query its ID before retrying.
- Switching off **Remote MCP access** closes the tunnel and retains the pairing
  and grants. **Forget remote client** removes the pairing and its grants.
  Disabling the main MCP switch resets all grants and disables remote access.
  To retire the phone, also remove its public key on the server. The SSH
  identity is private to this app installation, separate from console keys.
- A new client, server key or phone identity requires a new pairing. Do not
  overwrite a profile to ignore a certificate mismatch. Confirm both public
  keys with their owners first.
