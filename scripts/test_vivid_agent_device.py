#!/usr/bin/env python3
"""Exercise Vivid automation on a dedicated, already authorized debug Android device."""

import argparse
from contextlib import contextmanager
import json
from pathlib import Path
from queue import Empty, Queue
import signal
import subprocess
import sys
from tempfile import TemporaryDirectory
from threading import Thread
import time
from uuid import uuid4

from vividctl import DEBUG_APPS


def run(args, **kwargs):
    return subprocess.run(args, text=True, capture_output=True, timeout=45, **kwargs)


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


class Device:
    def __init__(self, serial, package):
        self.adb = ["adb", "-s", serial]
        self.package = package
        self.cli = [sys.executable, str(Path(__file__).with_name("vividctl.py")),
                    "--device", serial, "--debug-app", package]

    def command(self, *args, data=None, options=(), expected=None):
        result = run([*self.cli, *options, *map(str, args)], input=json.dumps(data) if data is not None else "")
        if expected:
            require(result.returncode == 1 and expected in result.stderr, f"Expected {expected} from {args[0]}")
            return
        require(result.returncode == 0, f"{args[:2]}: {result.stdout.strip()} {result.stderr.strip()}")
        return json.loads(result.stdout)

    def rpc(self, name, data=None, **kwargs):
        options = ("--params-file", "-") if data is not None else ()
        return self.command("call", name, *options, data=data, **kwargs)

    def restart(self):
        run([*self.adb, "shell", "am", "force-stop", self.package], check=True)

    def remove(self, group, identifier):
        if identifier:
            snapshot = self.rpc(group + ".list")
            self.rpc(group + ".delete", {"id": identifier, "expectedRevision": snapshot["revision"]})


@contextmanager
def monitor(device):
    with subprocess.Popen([*device.cli, "watch", "--reconnect-timeout", "60"], text=True,
                          stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as process:
        events = Queue()

        def read():
            for line in process.stdout:
                events.put(json.loads(line))
            events.put(None)

        Thread(target=read, daemon=True).start()
        try:
            yield process, events
        finally:
            if process.poll() is None:
                process.send_signal(signal.SIGINT)
                process.wait(timeout=10)


def await_event(events, predicate, timeout=55):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            item = events.get(timeout=max(0, deadline - time.monotonic()))
        except Empty:
            break
        require(item is not None, "The watch process ended before its next snapshot")
        if predicate(item):
            return item
    raise RuntimeError("Vivid did not send the expected watch event")


def check_preview(device, frame):
    def capture():
        try:
            return device.command("preview", frame)
        except RuntimeError as error:
            if "PREVIEW_UNAVAILABLE" not in str(error):
                raise
            return None

    image = wait_for(capture, "Vivid did not produce a composed preview")
    require(1 <= max(image["width"], image["height"]) <= 480 and frame.read_bytes().startswith(b"\xff\xd8"),
            "Composed preview was not a bounded JPEG")
    dimensions = run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=width,height",
                      "-of", "csv=p=0", str(frame)], check=True).stdout.strip()
    require(dimensions == f"{image['width']},{image['height']}", "Preview image dimensions differ from its metadata")


def exercise(device, directory, ports):
    state = device.rpc("stream.get")
    require(state["stream"] == "IDLE" and not state["recording"],
            "Use a dedicated installation with no active stream or recording")
    device.command("revoke")
    device.restart()
    expected_flavor = "foss" if device.package == DEBUG_APPS[0] else "standard"
    require(device.rpc("app.info", options=("--scope", "READ"))["flavor"] == expected_flavor, "Cold launch failed")
    device.rpc("settings.update", {}, options=("--scope", "READ"), expected="FORBIDDEN")
    device.rpc("preview.capture", options=("--scope", "READ"), expected="FORBIDDEN")

    settings = device.rpc("settings.get")
    key = "localOverlays.showFps"
    original = settings["values"][key]
    previous_profile = device.rpc("profiles.list")["activeId"]
    previous_scene = device.rpc("scenes.list")["activeId"]
    original_filter = device.rpc("camera.get")["filter"]
    marker = "Agent smoke " + uuid4().hex[:10]
    configuration = directory / "fixture.json"
    credentials = directory / "credentials.json"
    credentials.write_text(json.dumps({"profiles": {marker: {"streamKey": "fixture", "secondaryStreamKey": "fixture"}}}))
    configuration.write_text(json.dumps({
        "settings": {key: not original}, "activeProfile": marker,
        "profiles": [{"name": marker, "streamUrl": f"rtmp://127.0.0.1:{ports[0]}/live",
                      "secondaryStreamUrl": f"rtmp://127.0.0.1:{ports[1]}/live", "encoderPreset": "HD30",
                      "videoCodecPreference": "H264", "videoBitrateKbps": 1000,
                      "keyframeIntervalSeconds": 1, "replayAudioMode": "VIDEO_ONLY"}],
        "widgets": [{"name": marker, "type": "TEXT"}],
        "scenes": [{"name": marker, "widgets": [{"widgetId": "@" + marker}]}],
    }))
    arguments = [configuration, "--credentials-file", credentials]
    saved_plan = directory / "plan.json"
    saved_plan.write_text(json.dumps(device.command("plan", *arguments)))
    require("\"fixture\"" not in saved_plan.read_text(), "Plan exposed stream credentials")
    require(device.rpc("settings.get")["revision"] == settings["revision"], "Planning changed Vivid settings")
    ids = {}
    owned_stream = False
    altered_filter = False
    baseline_clips = None
    try:
        report = device.command("apply", *arguments, "--expect-plan", saved_plan)
        require(len(report["completed"]) == 5, "The configuration did not apply all five changes")
        device.command("apply", *arguments, "--expect-plan", saved_plan, expected="REVISION_CONFLICT")
        device.rpc("settings.update", {"expectedRevision": settings["revision"], "changes": {key: original}},
                   expected="REVISION_CONFLICT")
        report = device.command("apply", configuration)
        require(all(step["status"] == "unchanged" for step in report["completed"]), "Repeat application changed state")
        for group in ("profiles", "scenes", "widgets"):
            items = device.rpc(group + ".list")[group]
            ids[group] = next(item["id"] for item in items if item["name"] == marker)
        print("Cold launch, scopes, plan, apply, stale-plan conflict and idempotence passed.", flush=True)

        with monitor(device) as (watch, events):
            await_event(events, lambda event: event.get("sequence") == 0)
            device.restart()
            await_event(events, lambda event: event.get("sequence") == 0)
            require(device.rpc("settings.get")["values"][key] is not original, "Config did not survive restart")
            print("Watch resumed after the Android process restarted.", flush=True)

            device.rpc("source.select", {"kind": "SCREEN_CAPTURE"}, expected="USER_ACTION_REQUIRED")
            require(device.rpc("stream.preflight")["screenCaptureConsentRequired"], "Capture consent was not reported")
            device.rpc("preview.capture", expected="USER_ACTION_REQUIRED")
            device.rpc("scenes.activate", {"id": ids["scenes"]}, options=("--foreground",))
            preflight = device.rpc("stream.preflight")
            require(preflight["foreground"] and not preflight["permissions"] and
                    not any(issue["severity"] == "ERROR" for issue in preflight["issues"]), "Stream preflight failed")
            baseline_clips = {clip["id"] for clip in device.rpc("replays.list")}
            owned_stream = True
            device.rpc("stream.start")
            wait_for(lambda: streaming(device), "Both local RTMP targets did not start")
            device.rpc("camera.setFilter", {"value": "GRAYSCALE"})
            altered_filter = True
            check_preview(device, directory / "preview.jpg")
            privacy = device.rpc("privacy.get")
            privacy_keys = ("enabled", "fullFrameBlur")
            try:
                device.rpc("privacy.update", {"expectedRevision": privacy["revision"],
                                              "changes": dict.fromkeys(privacy_keys, True)})
                check_preview(device, directory / "preview-private.jpg")
            finally:
                current = device.rpc("privacy.get")
                changes = {key: privacy[key] for key in privacy_keys if current[key] != privacy[key]}
                if changes:
                    device.rpc("privacy.update", {"expectedRevision": current["revision"], "changes": changes})
            device.rpc("replays.setRecording", {"enabled": True})
            wait_for(lambda: any(clip["id"] not in baseline_clips and clip["bytes"] > 0
                                 for clip in device.rpc("replays.list")), "Replay did not receive video")
            device.rpc("replays.setRecording", {"enabled": False})
            device.rpc("camera.setFilter", {"value": original_filter})
            altered_filter = False
            device.rpc("stream.stop")
            wait_for(lambda: device.rpc("stream.get")["stream"] == "IDLE", "Vivid did not stop")
            owned_stream = False
            device.command("revoke")
            require(watch.wait(timeout=20) == 0 and "session revoked" in watch.stderr.read().lower(),
                    "Revocation did not end watch")
            print("Capture consent, composed JPEG, replay, stream stop and watch revocation passed.", flush=True)
    finally:
        try:
            current = device.rpc("stream.get")
            if owned_stream and current["recording"]:
                device.rpc("replays.setRecording", {"enabled": False})
            if altered_filter:
                device.rpc("camera.setFilter", {"value": original_filter})
            if owned_stream:
                device.rpc("stream.stop")
                wait_for(lambda: device.rpc("stream.get")["stream"] == "IDLE", "Stream fixture did not stop")
            if baseline_clips is not None:
                for clip in device.rpc("replays.list"):
                    if clip["id"] not in baseline_clips:
                        device.rpc("replays.delete", {"id": clip["id"]})
            saved = device.rpc("settings.get")
            if saved["values"][key] != original:
                device.rpc("settings.update", {"expectedRevision": saved["revision"], "changes": {key: original}})
            profiles = device.rpc("profiles.list")
            if previous_profile != profiles["activeId"]:
                device.rpc("profiles.select", {"id": previous_profile, "expectedRevision": profiles["revision"]})
            if previous_scene and device.rpc("scenes.list")["activeId"] == ids.get("scenes"):
                device.rpc("scenes.activate", {"id": previous_scene})
            for group in ("scenes", "widgets", "profiles"):
                items = device.rpc(group + ".list")[group]
                for item in items:
                    if item["name"] == marker:
                        device.remove(group, item["id"])
        finally:
            device.command("revoke")


def wait_for(predicate, message):
    deadline = time.monotonic() + 35
    while time.monotonic() < deadline:
        result = predicate()
        if result:
            return result
        time.sleep(0.3)
    raise RuntimeError(message)


def streaming(device):
    state = device.rpc("stream.get")
    require(state["stream"] != "FAILED", "Vivid reported a stream failure")
    return state["stream"] == "STREAMING" and len(state["targets"]) == 2 and all(
        target["status"] == "STREAMING" for target in state["targets"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device", required=True)
    parser.add_argument("--debug-app", choices=DEBUG_APPS, required=True)
    parser.add_argument("--rtmp-ports", type=int, nargs=2, default=(29561, 29562))
    args = parser.parse_args()
    ports = args.rtmp_ports
    if len(set(ports)) != 2 or any(not 1024 <= port <= 65535 for port in ports):
        parser.error("Provide two distinct local RTMP ports between 1024 and 65535")
    device = Device(args.device, args.debug_app)
    processes, mappings = [], []
    with TemporaryDirectory(prefix="vivid-agent-smoke-") as folder:
        directory = Path(folder)
        try:
            for port in ports:
                run([*device.adb, "reverse", "--no-rebind", f"tcp:{port}", f"tcp:{port}"], check=True)
                mappings.append(port)
                processes.append(subprocess.Popen([
                    "ffmpeg", "-nostdin", "-v", "error", "-y", "-timeout", "120", "-listen", "1", "-i",
                    f"rtmp://127.0.0.1:{port}/live/fixture", "-c", "copy", str(directory / f"{port}.flv"),
                ], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL))
            exercise(device, directory, ports)
            for port, process in zip(ports, processes):
                process.wait(timeout=10)
                result = run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-count_packets",
                              "-show_entries", "stream=nb_read_packets", "-of", "csv=p=0", str(directory / f"{port}.flv")],
                             check=True)
                count = int(result.stdout)
                require(count > 0, f"No video packets received at {port}")
                print(f"Local RTMP target {port}: {count} video packets.", flush=True)
        finally:
            for port in mappings:
                run([*device.adb, "reverse", "--remove", f"tcp:{port}"])
            for process in processes:
                if process.poll() is None:
                    process.terminate()
                    process.wait(timeout=10)


if __name__ == "__main__":
    main()
