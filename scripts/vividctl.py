#!/usr/bin/env python3
"""Control Vivid on an authorized Android device."""

import argparse
import getpass
import json
from pathlib import Path
import subprocess
import sys
import time

from vivid_agent_config import Configuration, apply_configuration, read_document
from vivid_client import (DEBUG_APPS, SCOPES, BootstrapError, RpcError, VividClient, connect, debug_session,
                          operation_parameters, preview_bytes, send_rpc, subscription_events)

def output(value):
    print(json.dumps(value, ensure_ascii=False), flush=True)


def watch_session(websocket, socket, subscribed=lambda: None):
    output(send_rpc(socket, "events.subscribe", {}))
    subscribed()
    for event in subscription_events(websocket, socket):
        output(event)


def watch_debug(websocket, args, initial, scopes):
    lease = initial.get("lease")
    if not isinstance(lease, str) or not lease:
        raise ValueError("This debug build does not support watch resumption")
    session = initial
    deadline = None
    delay = 0.5

    def subscribed():
        nonlocal deadline, delay
        deadline = None
        delay = 0.5

    while True:
        if deadline is not None and time.monotonic() >= deadline:
            raise RuntimeError("Timed out resuming the Vivid subscription")
        try:
            if session is None:
                session = debug_session(args.device, args.debug_app, scopes, action="resume", lease=lease)
            with connect(websocket, args.device, session["port"], session["token"]) as socket:
                watch_session(websocket, socket, subscribed)
        except BootstrapError as error:
            if str(error) == "SESSION_REVOKED":
                print("Vivid session revoked.", file=sys.stderr)
                return
            raise
        except RpcError:
            raise
        except (OSError, RuntimeError, subprocess.SubprocessError, websocket.WebSocketException):
            pass
        if deadline is None:
            print("Vivid disconnected. Waiting to resume the subscription.", file=sys.stderr)
            deadline = time.monotonic() + args.reconnect_timeout
        time.sleep(min(delay, max(0, deadline - time.monotonic())))
        delay = min(delay * 2, 5)
        session = None


def call_parameters(args):
    if args.params_file == "-":
        params = json.load(sys.stdin)
    elif args.params_file:
        params = json.loads(Path(args.params_file).read_text())
    else:
        params = json.loads(args.params or "{}")
    return operation_parameters(args.method, params, args.operation_id)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device", help="ADB device serial when several devices are connected")
    transport = parser.add_mutually_exclusive_group(required=True)
    transport.add_argument("--device-port", type=int, help="USB port shown in Vivid")
    transport.add_argument("--debug-app", choices=DEBUG_APPS, help="open a session through an authorized ADB shell")
    parser.add_argument("--token-file", type=Path, help="read the session token from a local file")
    parser.add_argument("--scope", choices=SCOPES, action="append", help="restrict a debug session to selected scopes")
    parser.add_argument("--foreground", action="store_true", help="bring the debug app to the foreground before the call")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("capabilities")
    watch = commands.add_parser("watch")
    watch.add_argument("--reconnect-timeout", type=int, default=120, help="seconds to resume a debug subscription")
    commands.add_parser("revoke", help="close the session opened with --debug-app")
    call = commands.add_parser("call")
    call.add_argument("method")
    parameters = call.add_mutually_exclusive_group()
    parameters.add_argument("--params", help="JSON object with parameters")
    parameters.add_argument("--params-file", help="read JSON from a file, or - for stdin")
    call.add_argument("--operation-id", help="reuse a previous operation ID after a lost response")
    media = commands.add_parser("upload")
    media.add_argument("file", type=Path)
    preview = commands.add_parser("preview", help="save a JPEG of the composed Vivid output")
    preview.add_argument("file", type=Path)
    for command in ("plan", "apply"):
        configure = commands.add_parser(command, help=f"{command} a declarative JSON configuration")
        configure.add_argument("file", help="configuration JSON file, or - for stdin")
        configure.add_argument("--credentials-file", help="separate JSON with write-only fields, or - for stdin")
        if command == "apply":
            configure.add_argument("--expect-plan", type=Path, help="check the diff and revisions from an earlier plan")
    args = parser.parse_args()
    if args.device_port is not None and not 1 <= args.device_port <= 65535:
        parser.error("--device-port must be between 1 and 65535")
    if args.debug_app and args.token_file:
        parser.error("--token-file is only for manually paired sessions")
    if not args.debug_app and (args.scope or args.foreground or args.command == "revoke"):
        parser.error("--scope, --foreground and revoke require --debug-app")
    if args.command == "watch" and args.reconnect_timeout < 0:
        parser.error("--reconnect-timeout must be nonnegative")
    if args.command == "revoke":
        try:
            output(debug_session(args.device, args.debug_app, (), action="close"))
            return 0
        except (OSError, RuntimeError, ValueError, subprocess.SubprocessError) as error:
            print(error, file=sys.stderr)
            return 1
    try:
        import websocket
    except ImportError:
        parser.exit(1, "Install the Python websocket-client package to use vividctl.\n")
    try:
        if args.command == "call":
            params = call_parameters(args)
        if args.command in ("plan", "apply"):
            configuration = Configuration.load(args.file, args.credentials_file)
        if args.debug_app:
            client = VividClient(device=args.device, debug_app=args.debug_app, scopes=args.scope,
                                 foreground=args.foreground)
            session = client.open_debug()
            if args.command == "watch" and args.reconnect_timeout and "lease" in session:
                watch_debug(websocket, args, session, client.scopes)
                return 0
        else:
            token = args.token_file.read_text().strip() if args.token_file else getpass.getpass("Vivid session token: ")
            client = VividClient(device=args.device, device_port=args.device_port, token=token)
            session = None
        with client.connection(session) as control:
            rpc = control.call

            if args.command == "capabilities":
                output(rpc("capabilities.get"))
            elif args.command == "watch":
                watch_session(websocket, control.socket)
            elif args.command == "upload":
                output(control.upload(args.file))
            elif args.command == "preview":
                frame = rpc("preview.capture")
                data = preview_bytes(frame)
                with args.file.open("xb") as destination:
                    destination.write(data)
                output({"file": str(args.file), "width": frame["width"], "height": frame["height"]})
            elif args.command in ("plan", "apply"):
                plan = configuration.plan(rpc)
                if args.command == "plan":
                    output(plan.describe())
                else:
                    if args.expect_plan and read_document(args.expect_plan) != plan.describe():
                        raise ValueError("REVISION_CONFLICT: current configuration plan differs from the expected plan")
                    report = apply_configuration(rpc, plan)
                    output(report)
                    if report.get("failed"):
                        return 1
            else:
                output(rpc(args.method, params))
    except KeyboardInterrupt:
        return 130
    except websocket.WebSocketException:
        print("WebSocket session failed. Check the device port, token and session status.", file=sys.stderr)
        return 1
    except (OSError, RuntimeError, ValueError, subprocess.SubprocessError) as error:
        print(error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
