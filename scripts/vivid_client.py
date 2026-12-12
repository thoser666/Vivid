"""Reusable native client for Vivid's versioned JSON-RPC control API."""

import base64
from contextlib import closing, contextmanager
import json
import mimetypes
from pathlib import Path
import shlex
import subprocess
import time
from uuid import uuid4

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
    if package not in DEBUG_APPS:
        raise ValueError("ADB bootstrapping requires a Vivid debug package")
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
            raise ConnectionError(result.stderr.strip() or f"Could not access the private data for {package}.")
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
                raise ConnectionError(f"Android could not open {package}.")
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            text = checked_app_shell(f"if test -f {response}; then cat {response}; fi")
            if text:
                result = json.loads(text)
                if "error" in result:
                    raise BootstrapError(result["error"])
                return result
            time.sleep(0.25)
        raise ConnectionError(f"{package} did not answer the ADB request. Use a build with debug USB control.")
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


def operation_parameters(method, parameters, operation_id=None):
    if not isinstance(parameters, dict):
        raise ValueError("RPC parameters must be a JSON object")
    result = dict(parameters)
    if operation_id:
        result["operationId"] = operation_id
    elif method in {"stream.start", "stream.stop", "replays.setRecording", "obs.screenshot"}:
        result.setdefault("operationId", uuid4().hex)
    return result


def preview_bytes(frame):
    data = base64.b64decode(frame["base64"], validate=True)
    if frame["mimeType"] != "image/jpeg" or not data.startswith(b"\xff\xd8"):
        raise ValueError("Invalid Vivid preview image")
    return data


def subscription_events(websocket, socket):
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
            yield json.loads(frame)


class VividConnection:
    """A single WebSocket connection. Keep calls and subscriptions on separate connections."""

    def __init__(self, websocket, socket):
        self.socket = socket
        self._websocket = websocket

    def call(self, method, parameters=None, *, operation_id=None):
        return send_rpc(self.socket, method, operation_parameters(
            method, {} if parameters is None else parameters, operation_id,
        ))

    def upload(self, path):
        return upload(self.socket, Path(path))

    def events(self):
        """Yield the initial snapshot and subsequent JSON-RPC state notifications."""
        yield self.call("events.subscribe")
        yield from subscription_events(self._websocket, self.socket)


class VividClient:
    """Connect a script or adapter to one authorized Android device via ADB."""

    def __init__(self, *, device=None, debug_app=None, scopes=None, foreground=False, device_port=None, token=None,
                 require_resumption=False):
        if (debug_app is None) == (device_port is None):
            raise ValueError("Select a debug package or a manually paired device port")
        if scopes is not None and (not scopes or set(scopes) - set(SCOPES)):
            raise ValueError("Invalid Vivid session permissions")
        self.device = device
        self.debug_app = debug_app
        self.scopes = tuple(scopes or SCOPES)
        self.foreground = foreground
        self.device_port = device_port
        self._token = token
        self._implicit_scopes = scopes is None
        self._require_resumption = require_resumption
        self._resumption_unavailable = False
        self._lease = None

    def open_debug(self):
        if self._resumption_unavailable:
            raise BootstrapError("DEBUG_RESUMPTION_UNAVAILABLE")
        if self._lease is not None:
            return debug_session(self.device, self.debug_app, self.scopes, action="resume", lease=self._lease)
        try:
            session = debug_session(self.device, self.debug_app, self.scopes, self.foreground)
        except BootstrapError as error:
            if not self._implicit_scopes or str(error) != "INVALID_REQUEST":
                raise
            self.scopes = tuple(scope for scope in SCOPES if scope != "PREVIEW")
            session = debug_session(self.device, self.debug_app, self.scopes, self.foreground)
        self._lease = session.get("lease")
        if self._require_resumption and (not isinstance(self._lease, str) or not self._lease):
            self._resumption_unavailable = True
            raise BootstrapError("DEBUG_RESUMPTION_UNAVAILABLE")
        return session

    @contextmanager
    def connection(self, debug_grant=None):
        import websocket

        if self.debug_app:
            grant = debug_grant if debug_grant is not None else self.open_debug()
            port, token = grant["port"], grant["token"]
        else:
            port, token = self.device_port, self._token
        with connect(websocket, self.device, port, token) as socket:
            yield VividConnection(websocket, socket)

    def call(self, method, parameters=None, *, operation_id=None):
        with self.connection() as control:
            return control.call(method, parameters, operation_id=operation_id)
