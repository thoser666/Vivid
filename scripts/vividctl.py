#!/usr/bin/env python3
"""Use Vivid's opt-in agent control session on an authorized Android device."""

import argparse
import base64
from contextlib import contextmanager
import getpass
import json
import mimetypes
from pathlib import Path
import subprocess
import sys
from uuid import uuid4


@contextmanager
def forward(device, device_port):
    adb = ["adb", "-s", device] if device else ["adb"]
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
    parser.add_argument("--device-port", required=True, type=int, help="USB port shown in Vivid")
    parser.add_argument("--token-file", type=Path, help="read the session token from a local file")
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("capabilities")
    commands.add_parser("watch")
    call = commands.add_parser("call")
    call.add_argument("method")
    parameters = call.add_mutually_exclusive_group()
    parameters.add_argument("--params", help="JSON object with parameters")
    parameters.add_argument("--params-file", help="read JSON from a file, or - for stdin")
    call.add_argument("--operation-id", help="reuse a previous operation ID after a lost response")
    media = commands.add_parser("upload")
    media.add_argument("file", type=Path)
    args = parser.parse_args()
    if not 1 <= args.device_port <= 65535:
        parser.error("--device-port must be between 1 and 65535")
    try:
        import websocket
    except ImportError:
        parser.exit(1, "Install the Python websocket-client package to use vividctl.\n")
    try:
        token = args.token_file.read_text().strip() if args.token_file else getpass.getpass("Vivid session token: ")
        if not token or any(char.isspace() for char in token):
            raise ValueError("Invalid session token")
        with forward(args.device, args.device_port) as local_port:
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
    except (OSError, RuntimeError, ValueError, subprocess.CalledProcessError) as error:
        print(error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
