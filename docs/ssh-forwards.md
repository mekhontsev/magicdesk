# SSH reverse forwards

All devices connect to the existing public SSH port. A device can request
one assigned listener on the server's IPv4 loopback interface. A controller
connects to that listener via SSH. No extra firewall openings, server scripts
or public MCP endpoints are required.

The registry manages **SSH public keys and loopback ports**, not application
credentials. [Remote MCP](remote-mcp.md) adds its own pairing, TLS authentication
and permissions. Other devices can use the same mechanism for their own SSH
tunnels. Authenticate the service at the far end: a port number is not an
identity, and other processes on the server can reach loopback.

## One-time server setup

Use dedicated unprivileged accounts. Leave existing jump-host, administrator
and unrelated tunnel accounts alone. This OpenSSH example reserves four
internal ports. Choose unused ports, with the same list in `PermitListen`,
`PermitOpen` and the registry header. Reserve enough to avoid changing server
configuration for each new device.

The **device** and the **registrar** authenticate to `md-device` with different
keys. Only the registrar key starts SFTP. A separate account, `md-controller`,
allows connections to those ports, not registration. Do not copy the registrar
key to devices. Treat it as administrative authority over the entire registry.

```text
Match User md-device,md-controller
    AuthenticationMethods publickey
    GatewayPorts no
    AllowAgentForwarding no
    AllowStreamLocalForwarding no
    X11Forwarding no
    PermitTunnel no
    PermitTTY no
    PermitUserRC no

Match User md-device
    AuthorizedKeysFile /etc/ssh/md-registrar.pub /srv/md-ssh/registry/forwards
    ChrootDirectory /srv/md-ssh
    MaxSessions 1
    AllowTcpForwarding remote
    PermitOpen none
    PermitListen 127.0.0.1:18765 127.0.0.1:18766 127.0.0.1:18767 127.0.0.1:18768

Match User md-controller
    MaxSessions 0
    AllowTcpForwarding local
    PermitListen none
    PermitOpen 127.0.0.1:18765 127.0.0.1:18766 127.0.0.1:18767 127.0.0.1:18768

Match all
```

1. Keep `StrictModes` enabled. Use a root-owned `/srv/md-ssh` with no shell,
   executables or unrelated data. All ancestors must be root-owned and not
   writable by group or others. Set the device account's home to `/` inside
   the jail. Only `/srv/md-ssh/registry` is writable by `md-device` (0700).
2. Enable the OpenSSH SFTP subsystem. In `/etc/ssh/md-registrar.pub`, owned
   by root and readable by `md-device`, install **only** the registrar's public
   key with the following options, replacing `BASE64` with its key data:

   ```text
   restrict,command="internal-sftp -d /registry -u 077" ssh-ed25519 BASE64
   ```

   Do not set `ForceCommand internal-sftp` for the account: it would override
   the per-key commands. Do not authorize other keys or user certificates for
   this account outside the two files.
3. Create `/srv/md-ssh/registry/forwards` owned by `md-device` (0600) with this
   one line and a final newline:

   ```text
   # MagicDesk SSH v1 ports 18765 18766 18767 18768
   ```

4. Authorize the controller's own public key for `md-controller`. Review the
   effective [sshd configuration](https://man.openbsd.org/sshd_config) for
   both users, including inherited rules, before applying it. Configure local
   SSH aliases `md-registry` and `md-controller` with the respective users,
   verified host key and separate `IdentityFile` settings. Use `IdentitiesOnly yes`.

For **manual enrollment** without SFTP, omit the registrar, jail and custom
`AuthorizedKeysFile`, set `MaxSessions 0` for both accounts and have the
administrator install each device's public key in the device account's
`authorized_keys` with the same [key restrictions](https://man.openbsd.org/sshd.8#AUTHORIZED_KEYS_FILE_FORMAT)
as a registry entry:

```text
restrict,port-forwarding,command="/bin/false",permitlisten="127.0.0.1:18765" ssh-ed25519 BASE64 tablet
```

## Manage devices

Use [MCP pairing](remote-mcp.md#pair-and-connect) for a phone. To reserve a
port for another device with its own Ed25519 public key, list assignments
or revoke a key, run the following from the controller:

```sh
python3 scripts/ssh_forwards.py md-registry add workstation --key workstation.pub --forward 18768
python3 scripts/ssh_forwards.py md-registry list
python3 scripts/ssh_forwards.py md-registry revoke workstation --key workstation.pub
```

Without `--forward`, `add` returns the first unassigned port. Repeating the
same registration returns the same port. Use the exact bind address
`127.0.0.1` in the device's reverse forward, not `localhost`. The registry does
not start the device's tunnel, change its credentials or report availability.

Revocation checks both the name and public key. It blocks **new logins**,
not established connections. Stop the tunnel on the device or have the
administrator end the active connection before reassigning a port. A device
can consume traffic and hold its assigned port; the registry is not a quota.

Only the dedicated `forwards` file is managed. Writers serialize via a
`.forwards.lock` directory and publish by renaming a staged file with OpenSSH
SFTP. After an interrupted operation, check `list` before retrying. If a
lock remains, confirm no writer is active before removing the staging file
`.forwards.lock/new` (if present) and empty lock directory via SFTP.
