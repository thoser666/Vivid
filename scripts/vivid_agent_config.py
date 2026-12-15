"""Plan and apply a Vivid configuration using the revision-checked RPCs."""

from dataclasses import dataclass
import json
from math import isfinite
from pathlib import Path
import sys
from urllib.parse import urlsplit


GROUPS = ("profiles", "widgets", "scenes")
SCENE_FIELDS = {"name", "enabled", "cameraId", "widgets", "videoSource", "composition"}
WIDGET_FIELDS = {"name", "enabled", "type", "configuration"}
URL_FIELDS = {"chatBotApiBaseUrl", "chatBotOwnerLlmBaseUrl", "streamUrl", "secondaryStreamUrl", "browserUrl"}


def json_object(value, label):
    if not isinstance(value, dict):
        raise ValueError(f"{label} must be a JSON object")
    return value


def object_list(value, label):
    if not isinstance(value, list):
        raise ValueError(f"{label} must be a JSON array")
    return [json_object(item, label) for item in value]


def reject_unknown(values, fields, label):
    if values.keys() - fields:
        raise ValueError(f"Unknown fields in {label}: {', '.join(sorted(values.keys() - fields))}")


def read_document(filename):
    def unique_pairs(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError("Configuration JSON contains a repeated key")
            result[key] = value
        return result

    content = sys.stdin.read() if filename == "-" else Path(filename).read_text(encoding="utf-8")
    def invalid_number(value):
        raise ValueError(f"Unsupported JSON number: {value}")

    return json_object(json.loads(content, object_pairs_hook=unique_pairs, parse_constant=invalid_number),
                       "Configuration document")


def validate_settings(values, schema):
    types = {"boolean": (bool,), "string": (str,), "integer": (int,), "number": (int, float), "array": (list,)}
    for name, value in values.items():
        field = schema[name]
        expected = field.get("type")
        if expected in types and type(value) not in types[expected]:
            raise ValueError(f"Invalid type for {name}, expected {expected}")
        if "enum" in field and value not in field["enum"]:
            raise ValueError(f"Invalid value for {name}")
        if expected in ("integer", "number") and (not isfinite(value) or
                not field.get("minimum", float("-inf")) <= value <= field.get("maximum", float("inf"))):
            raise ValueError(f"Value outside the supported range for {name}")


def url_origin(value):
    if not isinstance(value, str):
        raise ValueError("Endpoint URL must be a string")
    if not value.strip():
        return ""
    try:
        endpoint = urlsplit(value)
        host = endpoint.hostname
        port = endpoint.port
    except ValueError:
        raise ValueError("Invalid endpoint URL") from None
    if not endpoint.scheme or not host or endpoint.username is not None:
        raise ValueError("Endpoint URL must have a scheme and host without user information")
    host = f"[{host}]" if ":" in host else host
    return f"{endpoint.scheme}://{host}" + (f":{port}" if port is not None else "")


def find_item(items, key, value, group):
    matches = [item for item in items if item.get(key) == value]
    if len(matches) > 1:
        raise ValueError(f"Ambiguous {group} {key}: {value}. Use the device ID.")
    return matches[0] if matches else None


def includes(current, desired):
    if isinstance(desired, dict):
        return isinstance(current, dict) and all(key in current and includes(current[key], value)
                                                for key, value in desired.items())
    if isinstance(desired, list):
        return isinstance(current, list) and len(current) == len(desired) and all(
            includes(existing, requested) for existing, requested in zip(current, desired)
        )
    if isinstance(desired, bool) or isinstance(current, bool):
        return type(current) is type(desired) and current == desired
    return current == desired


def changed_fields(current, desired, write_only):
    changes, description = {}, {}
    for key, value in desired.items():
        before = current.get(key)
        if key in write_only:
            description[key] = {"writeOnly": True}
        elif key in URL_FIELDS:
            # Public snapshots only show an origin. Even an origin-only input can clear a stored path.
            if value == before == "":
                continue
            description[key] = {"fromOrigin": before, "toOrigin": url_origin(value), "verifyOnApply": True}
        elif key == "configuration":
            changes[key], description[key] = changed_fields(before or {}, json_object(value, key), set())
            if not changes[key]:
                changes.pop(key)
                description.pop(key)
            continue
        elif key in current and includes(before, value):
            continue
        elif isinstance(value, (dict, list)):
            description[key] = {"changed": True}
        else:
            description[key] = {"from": before, "to": value}
        changes[key] = value
    return changes, description


def resolve_widgets(changes, widgets):
    def resolve(reference):
        if not isinstance(reference, str) or not reference.startswith("@"):
            return reference
        name = reference[1:]
        if name not in widgets:
            raise ValueError(f"Unknown widget reference: {name}")
        return widgets[name]

    changes = dict(changes)
    if "widgets" in changes:
        changes["widgets"] = [dict(item, widgetId=resolve(item.get("widgetId")))
                              for item in object_list(changes["widgets"], "scene placements")]
    if changes.get("composition") is not None:
        graph = json_object(changes["composition"], "composition")
        if "sources" in graph:
            changes["composition"] = dict(graph, sources=[
                dict(source, locator=resolve(source.get("locator"))) if source.get("type") == "WIDGET" else source
                for source in object_list(graph["sources"], "scene sources")
            ])
    return changes


@dataclass
class Change:
    method: str
    group: str
    target: str
    params: dict
    fields: dict

    def describe(self):
        return {"method": self.method, "target": self.target, "fields": self.fields}


@dataclass
class Plan:
    revisions: dict
    methods: dict
    changes: list
    widgets: dict
    profiles: dict
    credentials: bool
    permissions: set

    def describe(self):
        return {"revisions": self.revisions, "changes": [change.describe() for change in self.changes]}


class Configuration:
    def __init__(self, document, credentials):
        reject_unknown(document, {"settings", *GROUPS, "activeProfile"}, "configuration")
        reject_unknown(credentials, {"settings", "profiles"}, "credentials")
        self.document = document
        self.credentials = credentials

    @classmethod
    def load(cls, filename, credentials_filename):
        if filename == credentials_filename == "-":
            raise ValueError("Only one configuration input can use stdin")
        return cls(read_document(filename), read_document(credentials_filename) if credentials_filename else {})

    def plan(self, rpc):
        capabilities = rpc("capabilities.get")
        methods = capabilities["methods"]
        settings_schema = methods["settings.update"]["params"]["changes"]
        profile_schema = methods["profiles.update"]["params"]["changes"]
        settings = json_object(self.document.get("settings", {}), "settings")
        secrets = json_object(self.credentials.get("settings", {}), "credential settings")
        write_only_settings = {name for name, spec in settings_schema.items() if spec.get("writeOnly")}
        reject_unknown(settings, settings_schema.keys() - write_only_settings, "settings")
        reject_unknown(secrets, write_only_settings, "credential settings")
        validate_settings(settings | secrets, settings_schema)
        plan = Plan({}, methods, [], {}, {}, bool(secrets), set(capabilities.get("permissions", [])))
        if settings or secrets:
            current = rpc("settings.get")
            plan.revisions["settings"] = current["revision"]
            changes, fields = changed_fields(current["values"], settings | secrets, write_only_settings)
            if changes:
                plan.changes.append(Change("settings.update", "settings", "settings", {"changes": changes}, fields))

        profile_credentials = json_object(self.credentials.get("profiles", {}), "credential profiles")
        profile_fields = set(profile_schema["fields"])
        profile_secrets = set(profile_schema["writeOnly"])
        for values in profile_credentials.values():
            reject_unknown(json_object(values, "profile credentials"), profile_secrets, "profile credentials")
            if any(not isinstance(value, str) for value in values.values()):
                raise ValueError("Profile credentials must be strings")
        plan.credentials |= any(profile_credentials.values())
        if "profiles" in self.document or "activeProfile" in self.document or profile_credentials:
            profiles = rpc("profiles.list")
            plan.revisions["profiles"] = profiles["revision"]
            plan.profiles = self.entities(plan, "profiles", profiles["profiles"], profile_fields - profile_secrets,
                                          profile_credentials, profile_secrets)
            if "activeProfile" in self.document:
                target = self.document["activeProfile"]
                if target is not None and (not isinstance(target, str) or target not in plan.profiles):
                    raise ValueError("activeProfile must reference a unique profile name or ID, or be null")
                if (plan.profiles.get(target) if target else None) != profiles["activeId"] or (
                        target is not None and plan.profiles[target] is None):
                    plan.changes.append(Change("profiles.select", "profiles", target or "activeProfile", {},
                                               {"activeProfile": {"to": target}}))

        if "widgets" in self.document or "scenes" in self.document:
            library = rpc("scenes.list")
            plan.revisions["scenes"] = library["revision"]
            plan.widgets = self.entities(plan, "widgets", library["widgets"], WIDGET_FIELDS)
            self.entities(plan, "scenes", library["scenes"], SCENE_FIELDS)
        return plan

    def entities(self, plan, group, items, fields, credentials=None, write_only=()):
        entries = object_list(self.document.get(group, []), group)
        indexed = {item["id"]: item["id"] for item in items}
        names = {item["name"] for item in items}
        for name in names:
            matches = [item["id"] for item in items if item["name"] == name]
            if len(matches) == 1 and name not in indexed:
                indexed[name] = matches[0]
        matched = set()
        targets = set()
        credentials = dict(credentials or {})
        for entry in entries:
            reject_unknown(entry, fields | {"id"}, group)
            desired = dict(entry)
            identifier = desired.pop("id", None)
            name = desired.get("name")
            if name is not None and (not isinstance(name, str) or not name.strip() or len(name.strip()) > 160):
                raise ValueError(f"{group} name must contain 1 to 160 characters")
            if name is not None:
                name = desired["name"] = name.strip()
            if identifier is not None:
                if not isinstance(identifier, str):
                    raise ValueError(f"{group} ID must be a string")
                current = find_item(items, "id", identifier, group)
                if current is None:
                    raise ValueError(f"Unknown {group} ID: {identifier}")
            elif name is not None:
                current = find_item(items, "name", name, group)
            else:
                raise ValueError(f"Each {group} entry needs a name or device ID")
            target = identifier or name
            if target in targets or (current and current["id"] in matched):
                raise ValueError(f"Repeated target in {group}: {target}")
            if name is not None and any(item["name"] == name and item is not current for item in items):
                raise ValueError(f"Name already used in {group}: {name}")
            if name is not None and name in targets and name != target:
                raise ValueError(f"Repeated name in {group}: {name}")
            targets.add(target)
            if name is not None:
                targets.add(name)
            if current:
                matched.add(current["id"])
            current = current or {}
            indexed[target] = current.get("id")
            if name is not None:
                indexed[name] = current.get("id")
            desired.update(credentials.pop(target, {}))
            compared = desired
            if group == "scenes":
                reference_ids = {key: value or "@" + key for key, value in plan.widgets.items()}
                compared = resolve_widgets(desired, reference_ids)
            changes, description = changed_fields(current, compared, write_only)
            if changes:
                if group == "profiles":
                    method = "profiles.update" if current else "profiles.create"
                else:
                    method = group + ".save"
                params = {"changes": {key: desired[key] if group == "scenes" else value for key, value in changes.items()}}
                if current:
                    params["id"] = current["id"]
                plan.changes.append(Change(method, "scenes" if group == "widgets" else group, target, params, description))
        if credentials:
            raise ValueError("Each credential profile must match an entry in the configuration")
        return indexed


def apply_configuration(rpc, plan):
    if any(not plan.methods[change.method]["allowed"] for change in plan.changes):
        raise ValueError("The session lacks permission to apply this configuration")
    if plan.credentials and "CREDENTIALS" not in plan.permissions:
        raise ValueError("The session lacks CREDENTIALS permission")
    revisions = dict(plan.revisions)
    completed = []
    for change in plan.changes:
        previous = revisions[change.group]
        params = dict(change.params, expectedRevision=previous)
        if change.method == "profiles.select":
            params["id"] = plan.profiles[change.target] if change.fields["activeProfile"]["to"] is not None else None
        if change.method == "scenes.save":
            params["changes"] = resolve_widgets(params["changes"], plan.widgets)
        try:
            response = rpc(change.method, params)
        except Exception as failure:
            reason = getattr(failure, "reason", None)
            return {"completed": completed, "revisions": revisions, "failed": {"method": change.method, "target": change.target,
                    "reason": reason or "RESPONSE_LOST", "outcome": "rejected" if reason else "unknown"}}
        revision = response["revision"]
        revisions[change.group] = revision
        if change.method in ("profiles.create", "widgets.save") and "id" not in params:
            group = change.method.split(".", 1)[0]
            item = find_item(response[group], "name", params["changes"]["name"], group)
            identifiers = plan.profiles if group == "profiles" else plan.widgets
            identifiers[change.target] = item["id"]
        completed.append({"method": change.method, "target": change.target,
                          "status": "changed" if revision != previous else "unchanged"})
    return {"completed": completed, "revisions": revisions}
