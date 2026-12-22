#!/usr/bin/env python3
"""Control a local or paired MagicDesk device, transfer files or verify an update."""
import argparse
from contextlib import nullcontext
import json
import os
from pathlib import Path
import sys

from mcp_client import Client, ToolError, digest, download, update, upload, wait_update


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    address = parser.add_mutually_exclusive_group()
    address.add_argument("--endpoint", default="http://127.0.0.1:8765/mcp")
    address.add_argument("--remote", type=Path, help="Paired remote MCP profile")
    parser.add_argument("--token-file", type=Path, help="Defaults to MAGICDESK_TOKEN environment variable")
    parser.add_argument("--timeout", type=float, default=300)
    parser.add_argument("--keep-awake", action="store_true", help="Hold an already unlocked phone for this command")
    parser.add_argument("--allow-plaintext-network", action="store_true")
    commands = parser.add_subparsers(dest="command", required=True)
    call = commands.add_parser("call")
    call.add_argument("tool")
    call.add_argument("arguments", nargs="?", default="{}")
    for name in ("upload", "download"):
        command = commands.add_parser(name)
        command.add_argument("source")
        command.add_argument("target")
        command.add_argument("--transfer-id")
        command.add_argument("--console-session-id", help="Use the captured app or shell host console identity")
        command.add_argument("--overwrite", action="store_true")
    for action in ("update", "check-update"):
        command = commands.add_parser(action, help="Observe an existing install only" if action == "check-update"
                                      else "Stage, submit once and verify installation")
        command.add_argument("apk", type=Path)
        command.add_argument("--update-id", required=action == "check-update")
        command.add_argument("--require-shell", action="store_true", help="Also wait for the connected service")
        command.add_argument("--require-permission", action="append", default=[], help="Required MCP grant; repeatable")
    args = parser.parse_args()
    if args.remote:
        if args.token_file or args.allow_plaintext_network:
            parser.error("--remote supplies its own identity and requires TLS")
        client = Client(timeout=args.timeout, profile=args.remote)
    else:
        token = args.token_file.read_text().strip() if args.token_file else os.environ.get("MAGICDESK_TOKEN", "")
        client = Client(args.endpoint, token, args.timeout, args.allow_plaintext_network)
    if args.command == "check-update" and args.keep_awake:
        parser.error("check-update is observation only; omit --keep-awake")
    with client, client.awake() if args.keep_awake else nullcontext():
        if args.command == "call":
            result = client.call(args.tool, json.loads(args.arguments))
        elif args.command in ("update", "check-update"):
            required = dict(require_shell=args.require_shell, permissions=args.require_permission)
            if args.command == "update":
                result = update(client, args.apk, args.update_id, **required)
            else:
                result = wait_update(client, args.update_id, digest(args.apk), **required)
        else:
            transfer = upload if args.command == "upload" else download
            result = transfer(client, args.source, args.target, args.transfer_id, args.overwrite,
                              args.console_session_id)
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    try:
        main()
    except (ToolError, OSError, ValueError, KeyError) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
