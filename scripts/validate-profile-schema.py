#!/usr/bin/env python3
"""Validate Mirror's unified v1 JSON Schema, landing parity, HTML examples, and fixture corpus."""

from __future__ import annotations

import argparse
import html
import json
import re
import subprocess
import sys
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parent.parent
CANONICAL_SCHEMA = REPO_ROOT / "docs/knowledge/schema/mirror-profile.v1.json"
PUBLISHED_SCHEMA = REPO_ROOT / "landing/schema/mirror-profile.v1.json"
FIXTURES_ROOT = REPO_ROOT / "docs/knowledge/schema/fixtures"
LANDING_HTML_FILES = [
    REPO_ROOT / "landing/index.html",
    REPO_ROOT / "landing/docs/index.html",
]
SYNC_SCRIPT = REPO_ROOT / "scripts/sync-schema-docs.py"

EXPECTED_META_SCHEMA = "https://json-schema.org/draft/2020-12/schema"
EXPECTED_SCHEMA_ID = "https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v1.json"

ALLOWED_SCHEMA_KEYWORDS = {
    "$schema",
    "$id",
    "$defs",
    "$ref",
    "$comment",
    "title",
    "description",
    "type",
    "const",
    "enum",
    "oneOf",
    "anyOf",
    "allOf",
    "not",
    "properties",
    "patternProperties",
    "additionalProperties",
    "propertyNames",
    "required",
    "minProperties",
    "maxProperties",
    "items",
    "minItems",
    "maxItems",
    "uniqueItems",
    "minLength",
    "maxLength",
    "pattern",
    "minimum",
    "maximum",
}

PRE_EXAMPLE_RE = re.compile(
    r"<pre\b[^>]*\bdata-validate-profile\b[^>]*>(.*?)</pre>",
    re.DOTALL | re.IGNORECASE,
)
TAG_RE = re.compile(r"<[^>]+>")


def parse_json_no_duplicates(raw_text: str, source_label: str) -> Any:
    def no_dups(pairs: list[tuple[str, Any]]) -> dict[str, Any]:
        result: dict[str, Any] = {}
        for key, value in pairs:
            if key in result:
                raise ValueError(f"{source_label}: duplicate JSON key {key!r}")
            result[key] = value
        return result

    return json.loads(raw_text, object_pairs_hook=no_dups)


def load_json_no_duplicates(path: Path) -> Any:
    return parse_json_no_duplicates(path.read_text(encoding="utf-8"), str(path))


def json_equal(left: Any, right: Any) -> bool:
    if isinstance(left, bool) or isinstance(right, bool):
        return isinstance(left, bool) and isinstance(right, bool) and left is right
    if isinstance(left, (int, float)) and isinstance(right, (int, float)):
        return left == right
    if type(left) is not type(right):
        return False
    if isinstance(left, list):
        return len(left) == len(right) and all(json_equal(a, b) for a, b in zip(left, right))
    if isinstance(left, dict):
        return left.keys() == right.keys() and all(json_equal(left[k], right[k]) for k in left)
    return left == right


def matches_type(instance: Any, expected: str) -> bool:
    if expected == "null":
        return instance is None
    if expected == "boolean":
        return isinstance(instance, bool)
    if expected == "integer":
        return (isinstance(instance, int) and not isinstance(instance, bool)) or (
            isinstance(instance, float) and instance.is_integer()
        )
    if expected == "number":
        return isinstance(instance, (int, float)) and not isinstance(instance, bool)
    if expected == "string":
        return isinstance(instance, str)
    if expected == "array":
        return isinstance(instance, list)
    if expected == "object":
        return isinstance(instance, dict)
    raise ValueError(f"Unsupported JSON Schema type {expected!r}")


def resolve_ref(root: dict[str, Any], ref: str) -> dict[str, Any]:
    if not ref.startswith("#/"):
        raise ValueError(f"Only local JSON Pointer $ref is supported, got {ref!r}")
    node: Any = root
    for segment in ref[2:].split("/"):
        token = segment.replace("~1", "/").replace("~0", "~")
        if not isinstance(node, dict) or token not in node:
            raise ValueError(f"Unresolved $ref {ref!r}")
        node = node[token]
    if not isinstance(node, dict):
        raise ValueError(f"$ref {ref!r} does not target a schema object")
    return node


def check_schema_structure(schema: dict[str, Any]) -> None:
    if schema.get("$schema") != EXPECTED_META_SCHEMA:
        raise AssertionError(f"Expected $schema {EXPECTED_META_SCHEMA!r}, got {schema.get('$schema')!r}")
    if schema.get("$id") != EXPECTED_SCHEMA_ID:
        raise AssertionError(f"Expected $id {EXPECTED_SCHEMA_ID!r}, got {schema.get('$id')!r}")

    def walk(node: Any, location: str) -> None:
        if not isinstance(node, dict):
            return
        unknown = set(node.keys()) - ALLOWED_SCHEMA_KEYWORDS
        if unknown:
            raise AssertionError(f"Unsupported schema keyword(s) at {location}: {sorted(unknown)}")
        if "$ref" in node:
            resolve_ref(schema, node["$ref"])
        if "pattern" in node:
            re.compile(node["pattern"])
        for map_key in ("$defs", "properties", "patternProperties"):
            if map_key in node:
                for key, subschema in node[map_key].items():
                    if map_key == "patternProperties":
                        re.compile(key)
                    walk(subschema, f"{location}.{map_key}.{key}")
        for sub_key in ("additionalProperties", "propertyNames", "items", "not"):
            if sub_key in node and isinstance(node[sub_key], dict):
                walk(node[sub_key], f"{location}.{sub_key}")
        for list_key in ("oneOf", "anyOf", "allOf"):
            if list_key in node:
                for idx, subschema in enumerate(node[list_key]):
                    walk(subschema, f"{location}.{list_key}[{idx}]")

    walk(schema, "$")


def validate_stdlib(schema: dict[str, Any], instance: Any, root: dict[str, Any], path: str = "$") -> list[str]:
    errors: list[str] = []

    if "$ref" in schema:
        errors.extend(validate_stdlib(resolve_ref(root, schema["$ref"]), instance, root, path))

    if "type" in schema:
        expected = schema["type"]
        types = [expected] if isinstance(expected, str) else expected
        if not any(matches_type(instance, item) for item in types):
            errors.append(f"{path}: expected type {expected!r}")

    if "const" in schema and not json_equal(instance, schema["const"]):
        errors.append(f"{path}: expected const {schema['const']!r}")

    if "enum" in schema and not any(json_equal(instance, item) for item in schema["enum"]):
        errors.append(f"{path}: value {instance!r} not in enum {schema['enum']!r}")

    if "allOf" in schema:
        for sub in schema["allOf"]:
            errors.extend(validate_stdlib(sub, instance, root, path))

    if "anyOf" in schema:
        if not any(not validate_stdlib(sub, instance, root, path) for sub in schema["anyOf"]):
            errors.append(f"{path}: failed all anyOf branches")

    if "oneOf" in schema:
        matches = sum(1 for sub in schema["oneOf"] if not validate_stdlib(sub, instance, root, path))
        if matches != 1:
            errors.append(f"{path}: expected exactly 1 oneOf match, got {matches}")

    if "not" in schema:
        if not validate_stdlib(schema["not"], instance, root, path):
            errors.append(f"{path}: matched disallowed 'not' schema")

    if isinstance(instance, str):
        if "minLength" in schema and len(instance) < schema["minLength"]:
            errors.append(f"{path}: length {len(instance)} < minLength {schema['minLength']}")
        if "maxLength" in schema and len(instance) > schema["maxLength"]:
            errors.append(f"{path}: length {len(instance)} > maxLength {schema['maxLength']}")
        if "pattern" in schema and re.search(schema["pattern"], instance) is None:
            errors.append(f"{path}: string {instance!r} does not match pattern")

    if isinstance(instance, (int, float)) and not isinstance(instance, bool):
        if "minimum" in schema and instance < schema["minimum"]:
            errors.append(f"{path}: {instance} < minimum {schema['minimum']}")
        if "maximum" in schema and instance > schema["maximum"]:
            errors.append(f"{path}: {instance} > maximum {schema['maximum']}")

    if isinstance(instance, list):
        if "minItems" in schema and len(instance) < schema["minItems"]:
            errors.append(f"{path}: length {len(instance)} < minItems {schema['minItems']}")
        if "maxItems" in schema and len(instance) > schema["maxItems"]:
            errors.append(f"{path}: length {len(instance)} > maxItems {schema['maxItems']}")
        if schema.get("uniqueItems"):
            for i in range(len(instance)):
                for j in range(i + 1, len(instance)):
                    if json_equal(instance[i], instance[j]):
                        errors.append(f"{path}: duplicate array item at index {j}")
                        break
        if "items" in schema and isinstance(schema["items"], dict):
            for idx, item in enumerate(instance):
                errors.extend(validate_stdlib(schema["items"], item, root, f"{path}[{idx}]"))

    if isinstance(instance, dict):
        if "minProperties" in schema and len(instance) < schema["minProperties"]:
            errors.append(f"{path}: property count {len(instance)} < minProperties {schema['minProperties']}")
        if "maxProperties" in schema and len(instance) > schema["maxProperties"]:
            errors.append(f"{path}: property count {len(instance)} > maxProperties {schema['maxProperties']}")
        for req in schema.get("required", []):
            if req not in instance:
                errors.append(f"{path}: missing required property {req!r}")
        if "propertyNames" in schema:
            for key in instance:
                errors.extend(validate_stdlib(schema["propertyNames"], key, root, f"{path}.<key:{key}>"))
        props = schema.get("properties", {})
        pattern_props = schema.get("patternProperties", {})
        addl = schema.get("additionalProperties", True)
        for key, value in instance.items():
            matched = False
            if key in props:
                matched = True
                errors.extend(validate_stdlib(props[key], value, root, f"{path}.{key}"))
            for pat, subschema in pattern_props.items():
                if re.search(pat, key) is not None:
                    matched = True
                    errors.extend(validate_stdlib(subschema, value, root, f"{path}.{key}"))
            if not matched:
                if addl is False:
                    errors.append(f"{path}: unexpected property {key!r}")
                elif isinstance(addl, dict):
                    errors.extend(validate_stdlib(addl, value, root, f"{path}.{key}"))

    return errors


def validate_html_examples(schema: dict[str, Any], js_validator: Any) -> tuple[int, list[str]]:
    count = 0
    failures: list[str] = []
    for html_path in LANDING_HTML_FILES:
        if not html_path.is_file():
            failures.append(f"Missing HTML page for example validation: {html_path.relative_to(REPO_ROOT)}")
            continue
        text = html_path.read_text(encoding="utf-8")
        if "\u2014" in text or "\u2015" in text:
            failures.append(f"Disallowed em-dash or horizontal bar found in {html_path.relative_to(REPO_ROOT)}")
        matches = list(PRE_EXAMPLE_RE.finditer(text))
        if not matches:
            failures.append(f"No <pre data-validate-profile> examples found in {html_path.relative_to(REPO_ROOT)}")
        for idx, match in enumerate(matches, start=1):
            count += 1
            raw_inner = html.unescape(TAG_RE.sub("", match.group(1))).strip()
            label = f"{html_path.relative_to(REPO_ROOT)}#example-{idx}"
            try:
                payload = parse_json_no_duplicates(raw_inner, label)
            except Exception as exc:
                failures.append(f"HTML example failed JSON parse ({label}): {exc}")
                continue
            stdlib_errors = validate_stdlib(schema, payload, schema)
            if stdlib_errors:
                failures.append(f"HTML example rejected by stdlib validator ({label}): {stdlib_errors[0]}")
            if js_validator is not None:
                js_errors = list(js_validator.iter_errors(payload))
                if js_errors:
                    failures.append(f"HTML example rejected by jsonschema ({label}): {js_errors[0].message}")
    return count, failures


def main() -> int:
    parser = argparse.ArgumentParser(description="Validate Mirror v1 JSON Schema, docs, and corpus.")
    parser.add_argument(
        "--require-jsonschema",
        action="store_true",
        help="Fail if python3-jsonschema (Draft202012Validator) is not installed.",
    )
    parser.add_argument(
        "--skip-docs-check",
        action="store_true",
        help="Skip HTML example validation and sync-schema-docs --check (for early bootstrap).",
    )
    args = parser.parse_args()

    for path in (CANONICAL_SCHEMA, PUBLISHED_SCHEMA):
        if not path.is_file() or path.stat().st_size == 0:
            raise SystemExit(f"Missing or empty schema file: {path}")

    canonical_bytes = CANONICAL_SCHEMA.read_bytes()
    published_bytes = PUBLISHED_SCHEMA.read_bytes()
    if canonical_bytes != published_bytes:
        raise SystemExit(
            f"Published schema {PUBLISHED_SCHEMA} is not byte-identical to {CANONICAL_SCHEMA}."
        )

    schema = load_json_no_duplicates(CANONICAL_SCHEMA)
    check_schema_structure(schema)

    js_validator = None
    try:
        from jsonschema import Draft202012Validator  # type: ignore[import-not-found]
    except ImportError:
        if args.require_jsonschema:
            raise SystemExit(
                "jsonschema.Draft202012Validator is required (--require-jsonschema) but not installed."
            )
    else:
        Draft202012Validator.check_schema(schema)
        js_validator = Draft202012Validator(schema)

    valid_files = sorted((FIXTURES_ROOT / "valid").glob("*.json"))
    invalid_files = sorted((FIXTURES_ROOT / "invalid").glob("*.json"))
    if not valid_files:
        raise SystemExit(f"No valid fixtures found under {FIXTURES_ROOT / 'valid'}")
    if not invalid_files:
        raise SystemExit(f"No invalid fixtures found under {FIXTURES_ROOT / 'invalid'}")

    failures: list[str] = []

    for fixture in valid_files:
        payload = load_json_no_duplicates(fixture)
        stdlib_errors = validate_stdlib(schema, payload, schema)
        if stdlib_errors:
            failures.append(f"VALID fixture rejected by stdlib validator ({fixture.relative_to(REPO_ROOT)}): {stdlib_errors[0]}")
        if js_validator is not None:
            js_errors = list(js_validator.iter_errors(payload))
            if js_errors:
                failures.append(
                    f"VALID fixture rejected by jsonschema ({fixture.relative_to(REPO_ROOT)}): {js_errors[0].message}"
                )

    for fixture in invalid_files:
        payload = load_json_no_duplicates(fixture)
        stdlib_errors = validate_stdlib(schema, payload, schema)
        if not stdlib_errors:
            failures.append(f"INVALID fixture accepted by stdlib validator ({fixture.relative_to(REPO_ROOT)})")
        if js_validator is not None:
            js_errors = list(js_validator.iter_errors(payload))
            if not js_errors:
                failures.append(f"INVALID fixture accepted by jsonschema ({fixture.relative_to(REPO_ROOT)})")

    html_example_count = 0
    if not args.skip_docs_check:
        html_example_count, html_failures = validate_html_examples(schema, js_validator)
        failures.extend(html_failures)
        sync_proc = subprocess.run(
            [sys.executable, str(SYNC_SCRIPT), "--check"],
            capture_output=True,
            text=True,
        )
        if sync_proc.returncode != 0:
            failures.append(sync_proc.stderr.strip() or sync_proc.stdout.strip() or "sync-schema-docs.py --check failed")

    if failures:
        for msg in failures:
            print(msg, file=sys.stderr)
        return 1

    engine = "stdlib + jsonschema Draft202012Validator" if js_validator is not None else "stdlib Draft 2020-12"
    print(
        f"Schema validation passed ({engine}): "
        f"{len(valid_files)} valid fixtures accepted, {len(invalid_files)} invalid fixtures rejected, "
        f"{html_example_count} HTML example(s) validated, and docs/schema parity verified."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
