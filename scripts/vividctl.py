#!/usr/bin/env python3
"""Use Vivid's opt-in agent control session on an authorized Android device."""

import argparse
import base64
from contextlib import closing
from contextlib import contextmanager
import getpass
import json
import mimetypes
from pathlib import Path
import shlex
import subprocess
import sys
import time
from uuid import uuid4

from vivid_agent_config import Configuration, apply_configuration, read_document

DEBUG_APPS = ("com.vivid.foss.debug", "com.vivid.debug")
SCOPES = ("READ", "CONFIGURE", "LIVE", "OBS", "CREDENTIALS", "DIAGNOSTICS", "PREVIEW")


class BootstrapError(RuntimeError):
    pass


class RpcError(RuntimeError):
    def __init__(self, error):
        self.reason = error["message"]
        super().__init__(f"{self.reason} ({error['code']})")


def adb_command(device):
    return ["adb", "-s", device] if device else ["adb"]


def debug_session(device, package, scopes, foreground=False, action="open", lease=None):
    adb = adb_command(device)
    request_id = uuid4().hex
    directory = "cache/vivid-agent-adb"
    request = f"{directory}/request-{request_id}.json"
    response = f"{directory}/response-{request_id}.json"
    temporary = request + ".tmp"

    def app_shell(script, input_text=""):
        return subprocess.run(
            [*adb, "shell", "-T", shlex.join(["run-as", package, "sh", "-c", script])],
            input=input_text, capture_output=True, text=True, timeout=15,
        )

    def checked_app_shell(script, input_text=""):
        result = app_shell(script, input_text)
        if result.returncode:
            raise RuntimeError(result.stderr.strip() or f"Could not access the private data for {package}.")
        return result.stdout

    running = subprocess.run(
        [*adb, "shell", "pidof", package], stdin=subprocess.DEVNULL, capture_output=True, timeout=10,
    )
    try:
        checked_app_shell(
            f"umask 077; mkdir -p {directory} && cat > {temporary} && mv {temporary} {request}",
            input_text=json.dumps({"action": action, "scopes": scopes, "lease": lease}),
        )
        if foreground or running.returncode:
            launch = subprocess.run(
                [*adb, "shell", "am", "start", "-W", "-n",
                 f"{package}/com.vivid.irlbroadcaster.MainActivity"],
                stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=25,
            )
            if launch.returncode or "Status: ok" not in launch.stdout:
                raise RuntimeError(f"Android could not open {package}.")
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            text = checked_app_shell(f"if test -f {response}; then cat {response}; fi")
            if text:
                result = json.loads(text)
                if "error" in result:
                    raise BootstrapError(result["error"])
                return result
            time.sleep(0.25)
        raise RuntimeError(f"{package} did not answer the ADB request. Use a build with debug agent control.")
    finally:
        try:
            app_shell(f"rm -f {request} {response} {temporary} {response}.tmp")
        except (OSError, subprocess.SubprocessError):
            pass


@contextmanager
def forward(device, device_port):
    adb = adb_command(device)
    result = subprocess.run(
        [*adb, "forward", "tcp:0", f"tcp:{device_port}"],
        check=True,
        text=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        timeout=10,
    )
    local_port = int(result.stdout.strip())
    try:
        yield local_port
    finally:
        try:
            subprocess.run([*adb, "forward", "--remove", f"tcp:{local_port}"], capture_output=True, timeout=5)
        except (OSError, subprocess.SubprocessError):
            pass


def send_rpc(socket, method, params):
    request_id = uuid4().hex
    socket.send(json.dumps({"jsonrpc": "2.0", "id": request_id, "method": method, "params": params}))
    while True:
        frame = socket.recv()
        if not frame:
            raise ConnectionError("Vivid closed the RPC session")
        reply = json.loads(frame)
        if reply.get("id") != request_id:
            continue
        if "error" in reply:
            raise RpcError(reply["error"])
        return reply["result"]


def upload(socket, path):
    mime_type = mimetypes.guess_type(path.name)[0]
    if mime_type is None:
        raise ValueError("Unknown media type. Use PNG, JPEG, WebP or MP4.")
    begin = send_rpc(socket, "assets.begin", {"bytes": path.stat().st_size, "mimeType": mime_type})
    asset_id = begin["id"]
    offset = 0
    with path.open("rb") as file:
        while chunk := file.read(96 * 1024):
            reply = send_rpc(socket, "assets.append", {
                "id": asset_id, "offset": offset, "base64": base64.b64encode(chunk).decode("ascii"),
            })
            offset = reply["offset"]
    send_rpc(socket, "assets.commit", {"id": asset_id})
    return {"id": asset_id, "locator": f"asset:{asset_id}"}


def output(value):
    print(json.dumps(value, ensure_ascii=False), flush=True)


@contextmanager
def connect(websocket, device, port, token):
    if type(port) is not int or not 1 <= port <= 65_535:
        raise ValueError("Invalid session port")
    if not isinstance(token, str) or not token or any(char.isspace() for char in token):
        raise ValueError("Invalid session token")
    with forward(device, port) as local_port, closing(websocket.create_connection(
        f"ws://127.0.0.1:{local_port}/api/v1/ws",
        header={"Authorization": f"Bearer {token}"}, suppress_origin=True,
        http_no_proxy=["127.0.0.1"], timeout=20,
    )) as socket:
        yield socket


def watch_session(websocket, socket, subscribed=lambda: None):
    output(send_rpc(socket, "events.subscribe", {}))
    subscribed()
    waiting_for_pong = False
    while True:
        try:
            opcode, frame = socket.recv_data(control_frame=True)
        except websocket.WebSocketTimeoutException:
            if waiting_for_pong:
                raise
            socket.ping()
            waiting_for_pong = True
            continue
        waiting_for_pong = False
        if opcode == websocket.ABNF.OPCODE_CLOSE:
            return
        if opcode == websocket.ABNF.OPCODE_TEXT:
            output(json.loads(frame))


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
    if not isinstance(params, dict):
        raise ValueError("RPC parameters must be a JSON object")
    if args.operation_id:
        params["operationId"] = args.operation_id
    elif args.method in {"stream.start", "stream.stop", "replays.setRecording", "obs.screenshot"}:
        params.setdefault("operationId", uuid4().hex)
    return params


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
            scopes = args.scope or SCOPES
            try:
                session = debug_session(args.device, args.debug_app, scopes, args.foreground)
            except BootstrapError as error:
                if args.scope or str(error) != "INVALID_REQUEST":
                    raise
                scopes = tuple(scope for scope in SCOPES if scope != "PREVIEW")
                session = debug_session(args.device, args.debug_app, scopes, args.foreground)
            if args.command == "watch" and args.reconnect_timeout and "lease" in session:
                watch_debug(websocket, args, session, scopes)
                return 0
            device_port, token = session["port"], session["token"]
        else:
            device_port = args.device_port
            token = args.token_file.read_text().strip() if args.token_file else getpass.getpass("Vivid session token: ")
        with connect(websocket, args.device, device_port, token) as socket:
            def rpc(method, parameters=None):
                return send_rpc(socket, method, parameters if parameters is not None else {})

            if args.command == "capabilities":
                output(rpc("capabilities.get"))
            elif args.command == "watch":
                watch_session(websocket, socket)
            elif args.command == "upload":
                output(upload(socket, args.file))
            elif args.command == "preview":
                frame = rpc("preview.capture")
                data = base64.b64decode(frame["base64"], validate=True)
                if frame["mimeType"] != "image/jpeg" or not data.startswith(b"\xff\xd8"):
                    raise ValueError("Invalid Vivid preview image")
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
