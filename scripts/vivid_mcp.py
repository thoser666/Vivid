#!/usr/bin/env python3
"""Expose one authorized Vivid device as an MCP server over stdio."""

import argparse
import json
from pathlib import Path
import re
import subprocess

import anyio
from jsonschema import ValidationError, validate
from mcp import MCPError, types
from mcp.server import Server
from mcp.server.stdio import stdio_server
from websocket import WebSocketException

from vivid_agent_config import Configuration, apply_configuration, read_document
from vivid_client import DEBUG_APPS, SCOPES, BootstrapError, RpcError, VividClient, preview_bytes


OPTIONAL_LEGACY = {"source.select": {"id", "assetId"}, "scenes.save": {"id"}, "widgets.save": {"id", "visibility"}}
DESCRIPTIONS = {
    "capabilities.get": "List the Vivid control methods and the current session's permissions.",
    "settings.update": "Update selected settings using the revision from settings.get.",
    "source.select": "Select a Vivid source. An uploaded video needs assetId, and a replay needs its id.",
    "preview.capture": "Capture a JPEG of Vivid's composed output while Vivid is visible.",
    "stream.preflight": "Check configured destinations, foreground state and Android permissions before streaming.",
    "stream.start": "Request a stream start. Read stream.get to confirm the actual result.",
    "stream.stop": "Stop or cancel the Vivid stream. Read stream.get to confirm the result.",
}
PLAN = "vivid_plan"
APPLY = "vivid_apply"
CONFIG_SCHEMA = {"type": "object", "properties": {
    "settings": {"type": "object"}, "profiles": {"type": "array", "items": {"type": "object"}},
    "widgets": {"type": "array", "items": {"type": "object"}}, "scenes": {"type": "array", "items": {"type": "object"}},
    "activeProfile": {"type": ["string", "null"]},
}, "additionalProperties": False}
DEVICE_ERRORS = (OSError, subprocess.SubprocessError, WebSocketException)
BRIDGE_ERRORS = (ValueError, RuntimeError, *DEVICE_ERRORS)


def tool_name(method):
    words = re.sub(r"(?<=[a-z0-9])([A-Z])", r"_\1", method).replace(".", "_")
    return "vivid_" + words.lower()


def legacy_property(value):
    if isinstance(value, dict):
        if "fields" in value:
            secret = value.get("writeOnly", [])
            fields = {name: {"writeOnly": True} if name in secret else {} for name in value["fields"]}
        else:
            fields = value
        return {"type": "object", "properties": fields, "additionalProperties": False}
    if value == "string[]":
        return {"type": "array", "items": {"type": "string"}}
    if value == "string|null":
        return {"type": ["string", "null"]}
    return {"type": "string" if value == "revision" else value}


def input_schema(method, spec, may_write_credentials):
    schema = spec.get("inputSchema")
    if schema is None:
        fields = spec.get("params", {})
        schema = {"type": "object", "properties": {key: legacy_property(value) for key, value in fields.items()},
                  "required": sorted(fields.keys() - OPTIONAL_LEGACY.get(method, set())), "additionalProperties": False}
    return select_properties(schema, may_write_credentials, optional={"operationId"})


def select_properties(schema, may_write_credentials, optional=frozenset()):
    result = dict(schema)
    if "properties" in schema:
        properties = schema["properties"]
        result["properties"] = {key: select_properties(value, may_write_credentials) for key, value in properties.items()
                                if may_write_credentials or not value.get("writeOnly")}
        if "required" in schema:
            result["required"] = [key for key in schema["required"]
                                  if key in result["properties"] and key not in optional]
    return result


def available_tools(capabilities):
    methods = capabilities["methods"]
    permissions = set(capabilities.get("permissions", []))
    may_write_credentials = "CREDENTIALS" in permissions
    tools = {}
    for method, spec in methods.items():
        if not spec["allowed"] or method == "events.subscribe":
            continue
        name = tool_name(method)
        if name in tools or name in (PLAN, APPLY):
            raise ValueError("Vivid control method names collide in MCP")
        readonly = spec.get("permission") in ("READ", "PREVIEW", "DIAGNOSTICS") or method in ("capabilities.get", "obs.get")
        tools[name] = method, types.Tool(
            name=name, description=DESCRIPTIONS.get(method, f"Call the Vivid {method} operation."),
            input_schema=input_schema(method, spec, may_write_credentials),
            annotations=types.ToolAnnotations(read_only_hint=readonly),
        )
    for name, allowed, description in (
        (PLAN, "READ" in permissions, "Compare a declarative configuration with Vivid without writing it."),
        (APPLY, {"READ", "CONFIGURE"} <= permissions, "Apply a configuration with revision checks and report completed changes."),
    ):
        if allowed:
            properties = {"configuration": CONFIG_SCHEMA}
            if name == APPLY:
                properties["expectedPlan"] = {"type": "object", "description": "The result from vivid_plan, to reject a stale diff."}
            tools[name] = None, types.Tool(
                name=name, description=description,
                input_schema={"type": "object", "properties": properties, "required": ["configuration"], "additionalProperties": False},
                annotations=types.ToolAnnotations(read_only_hint=name == PLAN),
            )
    return tools


def json_result(data, *, is_error=False):
    payload = data if isinstance(data, dict) else {"result": data}
    return types.CallToolResult(content=[types.TextContent(type="text", text=json.dumps(payload, ensure_ascii=False))],
                                structured_content=payload, is_error=is_error)


def error_reason(error):
    if isinstance(error, RpcError):
        return error.reason
    if isinstance(error, BootstrapError):
        return str(error)
    if isinstance(error, DEVICE_ERRORS):
        return "DEVICE_UNAVAILABLE"
    return "INVALID_VIVID_CONFIGURATION"


class VividMcp:
    def __init__(self, client, credentials_path=None):
        self.client = client
        self.credentials_path = credentials_path

    def list_tools(self):
        tools = available_tools(self.client.call("capabilities.get"))
        return types.ListToolsResult(tools=[tool for _, tool in tools.values()])

    def call_tool(self, name, arguments):
        try:
            with self.client.connection() as control:
                methods = available_tools(control.call("capabilities.get"))
                if name not in methods:
                    return json_result({"error": "TOOL_UNAVAILABLE"}, is_error=True)
                method, tool = methods[name]
                validate(arguments, tool.input_schema)
                if method is None:
                    return self.configure(control, name, arguments)
                value = control.call(method, arguments)
                if method == "preview.capture" and isinstance(value, dict):
                    preview_bytes(value)
                    metadata = {key: value[key] for key in ("width", "height", "mimeType")}
                    return types.CallToolResult(
                        content=[types.ImageContent(type="image", data=value["base64"], mime_type="image/jpeg")],
                        structured_content=metadata,
                    )
                return json_result(value)
        except ValidationError:
            return json_result({"error": "INVALID_TOOL_ARGUMENTS"}, is_error=True)
        except BRIDGE_ERRORS as error:
            return json_result({"error": error_reason(error)}, is_error=True)

    def configure(self, control, name, arguments):
        credentials = read_document(self.credentials_path) if self.credentials_path else {}
        plan = Configuration(arguments["configuration"], credentials).plan(control.call)
        if name == PLAN:
            return json_result(plan.describe())
        if "expectedPlan" in arguments and arguments["expectedPlan"] != plan.describe():
            return json_result({"error": "REVISION_CONFLICT"}, is_error=True)
        report = apply_configuration(control.call, plan)
        return json_result(report, is_error="failed" in report)


def server_for(adapter):
    lock = anyio.Lock()

    async def list_tools(_context, _params):
        try:
            async with lock:
                return await anyio.to_thread.run_sync(adapter.list_tools)
        except BRIDGE_ERRORS as error:
            raise MCPError(types.ErrorData(code=-32000, message=error_reason(error))) from None

    async def call_tool(_context, params):
        async with lock:
            return await anyio.to_thread.run_sync(adapter.call_tool, params.name, params.arguments or {})

    return Server("vivid", version="1.0.0", on_list_tools=list_tools, on_call_tool=call_tool)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device", help="ADB device serial")
    transport = parser.add_mutually_exclusive_group(required=True)
    transport.add_argument("--debug-app", choices=DEBUG_APPS, help="use an authorized debug install")
    transport.add_argument("--device-port", type=int, help="port of a manually paired session")
    parser.add_argument("--token-file", type=Path, help="read the manually paired token from a file")
    parser.add_argument("--scope", choices=SCOPES, action="append", help="limit the permissions of the debug session")
    parser.add_argument("--foreground", action="store_true", help="bring the debug app to the foreground on the first call")
    parser.add_argument("--credentials-file", type=Path, help="supply credentials for plan/apply outside MCP tool arguments")
    args = parser.parse_args()
    if args.debug_app and args.token_file:
        parser.error("--token-file requires --device-port")
    if args.device_port is not None and (not 1 <= args.device_port <= 65535 or not args.token_file):
        parser.error("--device-port requires a valid port and --token-file")
    if not args.debug_app and (args.scope or args.foreground):
        parser.error("--scope and --foreground require --debug-app")
    try:
        token = args.token_file.read_text().strip() if args.token_file else None
    except OSError as error:
        parser.error(str(error))
    client = VividClient(device=args.device, debug_app=args.debug_app, scopes=args.scope, foreground=args.foreground,
                         device_port=args.device_port, token=token, require_resumption=True)
    server = server_for(VividMcp(client, args.credentials_file))

    async def serve():
        async with stdio_server() as (source, sink):
            await server.run(source, sink, server.create_initialization_options())

    anyio.run(serve)


if __name__ == "__main__":
    main()
