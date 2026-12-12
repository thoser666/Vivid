"""Test the MCP contract through an SDK client without a device."""

from contextlib import contextmanager
import unittest
from unittest.mock import patch

from mcp import Client, types

from vivid_client import BootstrapError, VividClient
from vivid_mcp import VividMcp, server_for


class Device:
    def __init__(self, permissions):
        self.permissions = permissions
        self.recorded = []
        self.revision = "before"
        self.show_fps = False

    @contextmanager
    def connection(self):
        yield self

    def call(self, method, params=None):
        if method == "capabilities.get":
            return {"permissions": self.permissions, "methods": {
                "capabilities.get": {"allowed": True},
                "events.subscribe": {"allowed": True, "permission": "READ"},
                "app.info": {"allowed": True, "permission": "READ", "params": {}},
                "preview.capture": {"allowed": "PREVIEW" in self.permissions, "permission": "PREVIEW"},
                "settings.get": {"allowed": True, "permission": "READ"},
                "settings.update": {"allowed": "CONFIGURE" in self.permissions, "permission": "CONFIGURE", "params": {
                    "expectedRevision": "revision", "changes": {
                        "localOverlays.showFps": {"type": "boolean"}, "apiKey": {"type": "string", "writeOnly": True},
                    },
                }},
                "profiles.update": {"allowed": False, "permission": "CONFIGURE", "params": {
                    "changes": {"fields": ["name"], "writeOnly": []},
                }},
                "observations.array": {"allowed": True, "permission": "READ", "inputSchema": {
                    "type": "object", "properties": {}, "required": [], "additionalProperties": False,
                }},
            }}
        self.recorded.append((method, params))
        if method == "app.info":
            return {"flavor": "foss"}
        if method == "preview.capture":
            return {"mimeType": "image/jpeg", "width": 2, "height": 1, "base64": "/9j/2Q=="}
        if method == "settings.get":
            return {"revision": self.revision, "values": {"localOverlays.showFps": self.show_fps}}
        if method == "settings.update":
            assert params["expectedRevision"] == self.revision
            self.show_fps = params["changes"]["localOverlays.showFps"]
            self.revision = "after"
            return {"revision": self.revision, "values": params["changes"]}
        if method == "observations.array":
            return [1, 2]
        raise AssertionError(method)


class McpTest(unittest.IsolatedAsyncioTestCase):
    async def test_read_only_client_discovers_capabilities_and_cannot_call_writes(self):
        device = Device(["READ"])
        async with Client(server_for(VividMcp(device))) as client:
            tools = {tool.name for tool in (await client.list_tools()).tools}
            self.assertIn("vivid_app_info", tools)
            self.assertIn("vivid_plan", tools)
            self.assertNotIn("vivid_events_subscribe", tools)
            self.assertNotIn("vivid_settings_update", tools)
            self.assertNotIn("vivid_apply", tools)
            denied = await client.call_tool("vivid_settings_update", {})
            self.assertTrue(denied.is_error)
            self.assertEqual("TOOL_UNAVAILABLE", denied.structured_content["error"])
            result = await client.call_tool("vivid_app_info", {})
            self.assertEqual({"flavor": "foss"}, result.structured_content)
            array = await client.call_tool("vivid_observations_array", {})
            self.assertEqual({"result": [1, 2]}, array.structured_content)
        self.assertEqual([("app.info", {}), ("observations.array", {})], device.recorded)

    async def test_plan_apply_preview_and_private_input_validation(self):
        device = Device(["READ", "CONFIGURE", "PREVIEW"])
        async with Client(server_for(VividMcp(device))) as client:
            tools = {tool.name: tool for tool in (await client.list_tools()).tools}
            update = tools["vivid_settings_update"].input_schema
            self.assertEqual({"expectedRevision", "changes"}, set(update["required"]))
            self.assertNotIn("apiKey", update["properties"]["changes"]["properties"])
            invalid = await client.call_tool("vivid_settings_update", {
                "expectedRevision": "before", "changes": {"localOverlays.showFps": "true"},
            })
            self.assertEqual("INVALID_TOOL_ARGUMENTS", invalid.structured_content["error"])
            configuration = {"settings": {"localOverlays.showFps": True}}
            plan = await client.call_tool("vivid_plan", {"configuration": configuration})
            self.assertFalse(device.show_fps)
            args = {"configuration": configuration, "expectedPlan": plan.structured_content}
            applied = await client.call_tool("vivid_apply", args)
            self.assertFalse(applied.is_error)
            self.assertTrue(device.show_fps)
            stale = await client.call_tool("vivid_apply", args)
            self.assertEqual("REVISION_CONFLICT", stale.structured_content["error"])
            preview = await client.call_tool("vivid_preview_capture", {})
            self.assertIsInstance(preview.content[0], types.ImageContent)
            self.assertEqual("image/jpeg", preview.content[0].mime_type)
            self.assertNotIn("base64", preview.structured_content)
        changes = [params for method, params in device.recorded if method == "settings.update"]
        self.assertEqual([{"expectedRevision": "before", "changes": {"localOverlays.showFps": True}}], changes)

    def test_shared_client_never_reopens_a_revoked_lease(self):
        client = VividClient(debug_app="com.vivid.debug", scopes=["READ"], require_resumption=True)
        lease = {"port": 1234, "token": "fixture", "lease": "fixture-lease"}
        with patch("vivid_client.debug_session", side_effect=[lease, BootstrapError("SESSION_REVOKED")]) as bootstrap:
            self.assertEqual(lease, client.open_debug())
            with self.assertRaisesRegex(BootstrapError, "SESSION_REVOKED"):
                client.open_debug()
        self.assertEqual({"action": "resume", "lease": "fixture-lease"}, bootstrap.call_args.kwargs)


if __name__ == "__main__":
    unittest.main()
