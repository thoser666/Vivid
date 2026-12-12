"""Host-side tests for declarative control and session resumption."""

from contextlib import contextmanager, redirect_stderr, redirect_stdout
import io
import json
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from vivid_agent_config import Configuration, apply_configuration
from vividctl import BootstrapError, RpcError, watch_debug


def metadata(**params):
    return {"allowed": True, "params": params}


class Fixture:
    def __init__(self):
        self.methods = {
            "settings.update": metadata(changes={"overlay": {}, "secret": {"writeOnly": True}}),
            "profiles.update": metadata(changes={"fields": ["name", "streamUrl", "streamKey"], "writeOnly": ["streamKey"]}),
            "profiles.create": metadata(), "profiles.select": metadata(),
            "widgets.save": metadata(), "scenes.save": metadata(),
        }
        self.permissions = ["READ", "CONFIGURE", "CREDENTIALS"]
        self.calls = []
        self.settings = {"revision": "s0", "values": {"overlay": False, "secret": False}}
        self.profiles = {"revision": "p0", "profiles": [], "activeId": None}
        self.scenes = {"revision": "l0", "scenes": [], "widgets": []}
        self.fail = None

    def rpc(self, method, params=None):
        if method == "capabilities.get":
            return {"methods": self.methods, "permissions": self.permissions}
        if method == "settings.get":
            return self.settings
        if method == "profiles.list":
            return self.profiles
        if method == "scenes.list":
            return self.scenes
        self.calls.append((method, dict(params)))
        if method == self.fail:
            raise RpcError({"message": "REVISION_CONFLICT", "code": -32000})
        if method == "settings.update":
            assert params["expectedRevision"] == self.settings["revision"]
            self.settings = {"revision": "s1", "values": params["changes"]}
            return self.settings
        if method == "profiles.create":
            assert params["expectedRevision"] == "p0"
            profile = {"id": "new-profile", "name": params["changes"]["name"], "streamUrl": "rtmp://localhost"}
            self.profiles = {"revision": "p1", "profiles": [profile], "activeId": None}
            return self.profiles
        if method == "profiles.select":
            assert params["expectedRevision"] == "p1" and params["id"] == "new-profile"
            self.profiles = dict(self.profiles, revision="p2", activeId=params["id"])
            return self.profiles
        if method == "widgets.save":
            assert params["expectedRevision"] == "l0"
            self.scenes = dict(self.scenes, revision="l1", widgets=[{"id": "new-widget", **params["changes"]}])
            return self.scenes
        if method == "scenes.save":
            assert params["expectedRevision"] == "l1"
            assert params["changes"]["widgets"] == [{"widgetId": "new-widget"}]
            self.scenes = dict(self.scenes, revision="l2", scenes=[{"id": "new-scene", **params["changes"]}])
            return self.scenes
        raise AssertionError(method)


class ConfigurationTest(unittest.TestCase):
    def setUp(self):
        self.device = Fixture()
        self.document = {
            "settings": {"overlay": True}, "activeProfile": "Selected",
            "profiles": [{"name": "Selected", "streamUrl": "rtmp://localhost/private"}],
            "widgets": [{"name": "Timer", "type": "TEXT"}],
            "scenes": [{"name": "Camera", "widgets": [{"widgetId": "@Timer"}]}],
        }

    def test_plan_redacts_credentials_and_apply_resolves_references(self):
        config = Configuration(self.document, {"profiles": {"Selected": {"streamKey": "synthetic-key"}}})
        plan = config.plan(self.device.rpc)
        self.assertEqual([], self.device.calls)
        diff = json.dumps(plan.describe())
        self.assertNotIn("synthetic-key", diff)
        self.assertNotIn("private", diff)
        self.assertIn("writeOnly", diff)
        report = apply_configuration(self.device.rpc, plan)
        self.assertEqual(5, len(report["completed"]))
        self.assertEqual("synthetic-key", self.device.calls[1][1]["changes"]["streamKey"])
        self.assertEqual({"profiles": "p2", "scenes": "l2", "settings": "s1"}, report["revisions"])
        document_without_url = {**self.document, "profiles": [{"name": "Selected"}]}
        self.assertEqual([], Configuration(document_without_url, {}).plan(self.device.rpc).changes)

    def test_apply_reports_partial_conflict_and_stops(self):
        self.device.fail = "widgets.save"
        plan = Configuration(self.document, {}).plan(self.device.rpc)
        report = apply_configuration(self.device.rpc, plan)
        self.assertEqual("REVISION_CONFLICT", report["failed"]["reason"])
        self.assertEqual("rejected", report["failed"]["outcome"])
        self.assertEqual(3, len(report["completed"]))
        self.assertNotIn("scenes.save", [method for method, _ in self.device.calls])

    def test_unknown_widget_and_missing_credentials_grant_prevent_all_writes(self):
        missing = {**self.document, "widgets": []}
        with self.assertRaisesRegex(ValueError, "Unknown widget reference"):
            Configuration(missing, {}).plan(self.device.rpc)
        self.device.permissions.remove("CREDENTIALS")
        plan = Configuration(self.document, {"settings": {"secret": "synthetic"}}).plan(self.device.rpc)
        with self.assertRaisesRegex(ValueError, "lacks CREDENTIALS"):
            apply_configuration(self.device.rpc, plan)
        self.assertEqual([], self.device.calls)


class ResumptionTest(unittest.TestCase):
    def test_watch_uses_existing_lease_after_disconnection_and_stops_after_revocation(self):
        websocket = SimpleNamespace(WebSocketException=ConnectionError)
        first = {"port": 1, "token": "old", "lease": "resume-grant"}
        next_session = dict(first, port=2, token="fresh")
        args = SimpleNamespace(device="device", debug_app="debug", reconnect_timeout=20)
        opened = []

        @contextmanager
        def connect(_websocket, device, port, token):
            opened.append((device, port, token))
            yield None

        def subscribe(_websocket, _socket, subscribed):
            subscribed()
            raise ConnectionError()

        with patch("vividctl.connect", side_effect=connect), patch("vividctl.watch_session", side_effect=subscribe), \
                patch("vividctl.debug_session", side_effect=[OSError(), next_session, BootstrapError("SESSION_REVOKED")]) as resume, \
                patch("vividctl.time.sleep"), redirect_stderr(io.StringIO()) as stderr, redirect_stdout(io.StringIO()):
            watch_debug(websocket, args, first, ["READ"])
        self.assertEqual([("device", 1, "old"), ("device", 2, "fresh")], opened)
        self.assertEqual(3, resume.call_count)
        for request in resume.call_args_list:
            self.assertEqual({"action": "resume", "lease": "resume-grant"}, request.kwargs)
        self.assertIn("session revoked", stderr.getvalue())


if __name__ == "__main__":
    unittest.main()
