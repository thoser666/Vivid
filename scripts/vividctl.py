#!/usr/bin/env python3
"""Use Vivid's opt-in agent control session on an authorized Android device."""

import argparse
import base64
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


DEBUG_APPS = ("com.vivid.foss.debug", "com.vivid.debug")
SCOPES = ("READ", "CONFIGURE", "LIVE", "OBS", "CREDENTIALS", "DIAGNOSTICS")


def adb_command(device):
    return ["adb", "-s", device] if device else ["adb"]


def debug_session(device, package, scopes, foreground=False, action="open"):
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
    if running.returncode and action == "close":
        checked_app_shell("true")
        return {"revoked": True}
    try:
        checked_app_shell(
            f"umask 077; mkdir -p {directory} && cat > {temporary} && mv {temporary} {request}",
            input_text=json.dumps({"action": action, "scopes": scopes}),
        )
        if action == "open" and (foreground or running.returncode):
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
                    raise RuntimeError(result["error"])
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
    )
    local_port = int(result.stdout.strip())
    try:
        yield local_port
    finally:
        subprocess.run([*adb, "forward", "--remove", f"tcp:{local_port}"], check=False)


def send_rpc(socket, method, params):
    request_id = uuid4().hex
    socket.send(json.dumps({"jsonrpc": "2.0", "id": request_id, "method": method, "params": params}))
    while True:
        reply = json.loads(socket.recv())
        if reply.get("id") != request_id:
            continue
        if "error" in reply:
            error = reply["error"]
            raise RuntimeError(f"{error['message']} ({error['code']})")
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
    commands.add_parser("watch")
    commands.add_parser("revoke", help="close the session opened with --debug-app")
    call = commands.add_parser("call")
    call.add_argument("method")
    parameters = call.add_mutually_exclusive_group()
    parameters.add_argument("--params", help="JSON object with parameters")
    parameters.add_argument("--params-file", help="read JSON from a file, or - for stdin")
    call.add_argument("--operation-id", help="reuse a previous operation ID after a lost response")
    media = commands.add_parser("upload")
    media.add_argument("file", type=Path)
    args = parser.parse_args()
    if args.device_port is not None and not 1 <= args.device_port <= 65535:
        parser.error("--device-port must be between 1 and 65535")
    if args.debug_app and args.token_file:
        parser.error("--token-file is only for manually paired sessions")
    if not args.debug_app and (args.scope or args.foreground or args.command == "revoke"):
        parser.error("--scope, --foreground and revoke require --debug-app")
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
        if args.debug_app:
            session = debug_session(args.device, args.debug_app, args.scope or SCOPES, args.foreground)
            device_port, token = session.get("port"), session.get("token")
            if type(device_port) is not int or not 1 <= device_port <= 65535:
                raise ValueError("Invalid session port")
        else:
            device_port = args.device_port
            token = args.token_file.read_text().strip() if args.token_file else getpass.getpass("Vivid session token: ")
        if not isinstance(token, str) or not token or any(char.isspace() for char in token):
            raise ValueError("Invalid session token")
        with forward(args.device, device_port) as local_port:
            socket = websocket.create_connection(
                f"ws://127.0.0.1:{local_port}/api/v1/ws",
                header={"Authorization": f"Bearer {token}"},
                suppress_origin=True,
                http_no_proxy=["127.0.0.1"],
                timeout=20,
            )
            try:
                if args.command == "capabilities":
                    output(send_rpc(socket, "capabilities.get", {}))
                elif args.command == "watch":
                    output(send_rpc(socket, "events.subscribe", {}))
                    socket.settimeout(None)
                    while True:
                        frame = socket.recv()
                        if not frame:
                            break
                        output(json.loads(frame))
                elif args.command == "upload":
                    output(upload(socket, args.file))
                else:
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
                    output(send_rpc(socket, args.method, params))
            finally:
                socket.close()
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
