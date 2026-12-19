#!/usr/bin/env python3
"""Synchronize and verify Mirror v1 JSON Schema against landing/docs reference artifacts."""

from __future__ import annotations

import argparse
import html
import json
import re
import sys
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parent.parent
CANONICAL_SCHEMA = REPO_ROOT / "docs/knowledge/schema/mirror-profile.v1.json"
PUBLISHED_SCHEMA = REPO_ROOT / "landing/schema/mirror-profile.v1.json"
REFERENCE_META = REPO_ROOT / "docs/knowledge/schema/reference-meta.json"
DOCS_HTML = REPO_ROOT / "landing/docs/index.html"
DOCS_JSON = REPO_ROOT / "landing/docs/schema-reference.json"

BEGIN_MARKER = "<!-- BEGIN:SCHEMA_REFERENCE -->"
END_MARKER = "<!-- END:SCHEMA_REFERENCE -->"


def resolve_ref(root: dict[str, Any], node: dict[str, Any]) -> dict[str, Any]:
    seen: set[str] = set()
    cur = node
    while "$ref" in cur:
        ref = cur["$ref"]
        if ref in seen or not ref.startswith("#/"):
            break
        seen.add(ref)
        target: Any = root
        for seg in ref[2:].split("/"):
            target = target[seg.replace("~1", "/").replace("~0", "~")]
        merged = dict(target)
        for k, v in cur.items():
            if k != "$ref":
                merged[k] = v
        cur = merged
    return cur


def describe_type_and_bounds(root: dict[str, Any], raw_node: dict[str, Any]) -> tuple[str, list[str], str]:
    node = resolve_ref(root, raw_node)
    if "const" in node:
        return f"integer ({node['const']})", [str(node["const"])], f"exact integer {node['const']}"
    if "enum" in node:
        enum_vals = [str(v) for v in node["enum"]]
        t = node.get("type", "string")
        return f"{t} enum", enum_vals, ""
    if "oneOf" in node:
        branches = [resolve_ref(root, b) for b in node["oneOf"]]
        types = []
        for b in branches:
            bt = b.get("type")
            if bt and bt not in types:
                types.append(bt)
        type_label = " | ".join(types) if types else "union"
        return type_label, [], ""
    if "allOf" in node:
        merged: dict[str, Any] = {}
        for part in node["allOf"]:
            merged.update(resolve_ref(root, part))
        return describe_type_and_bounds(root, merged)

    t = node.get("type", "object")
    bounds: list[str] = []
    if "minLength" in node or "maxLength" in node:
        lo = node.get("minLength", 0)
        hi = node.get("maxLength")
        bounds.append(f"{lo}..{hi} chars" if hi is not None else f">= {lo} chars")
    if "minimum" in node or "maximum" in node:
        lo = node.get("minimum")
        hi = node.get("maximum")
        if lo is not None and hi is not None:
            bounds.append(f"{lo}..{hi}")
    if "minItems" in node or "maxItems" in node:
        lo = node.get("minItems", 0)
        hi = node.get("maxItems")
        bounds.append(f"{lo}..{hi} items" if hi is not None else f">= {lo} items")
    if "maxProperties" in node:
        bounds.append(f"max {node['maxProperties']} keys")
    if node.get("uniqueItems"):
        bounds.append("unique")
    return str(t), [], ", ".join(bounds)


def extract_schema_paths(schema: dict[str, Any]) -> dict[str, dict[str, Any]]:
    """Walk Mirror v1 schema properties and return canonical documentation paths."""
    found: dict[str, dict[str, Any]] = {}

    def record(path: str, node: dict[str, Any]) -> None:
        t_label, enum_vals, bounds = describe_type_and_bounds(schema, node)
        resolved = resolve_ref(schema, node)
        found[path] = {
            "path": path,
            "type": t_label,
            "enum": enum_vals,
            "bounds": bounds,
            "schemaDescription": resolved.get("description", ""),
        }

    def walk_object(prefix: str, raw_node: dict[str, Any], stop_recurse: bool = False) -> None:
        node = resolve_ref(schema, raw_node)
        props = node.get("properties", {})
        for key, prop_schema in props.items():
            path = f"{prefix}.{key}" if prefix else key
            resolved = resolve_ref(schema, prop_schema)
            record(path, prop_schema)
            if stop_recurse:
                continue
            if path == "items":
                item_cfg = resolve_ref(schema, resolved["additionalProperties"])
                for ik, ischema in item_cfg.get("properties", {}).items():
                    ipath = f"items.<targetId>.{ik}"
                    record(ipath, ischema)
                    if ik == "thumbnail":
                        thumb_resolved = resolve_ref(schema, ischema)
                        for branch in thumb_resolved.get("oneOf", []):
                            bres = resolve_ref(schema, branch)
                            if bres.get("type") == "object":
                                for tk, tschema in bres.get("properties", {}).items():
                                    record(f"{ipath}.{tk}", tschema)
                continue
            if path == "devices":
                overlay_schema = resolve_ref(schema, resolved["items"])
                for ok, oschema in overlay_schema.get("properties", {}).items():
                    opath = f"devices[].{ok}"
                    record(opath, oschema)
                    if ok == "match":
                        walk_object(opath, oschema, stop_recurse=True)
                continue
            if resolved.get("type") == "object" and "properties" in resolved:
                # For schedule[].set.screenRest, screenRest fields are already documented under screenRest.*
                if path == "schedule[].set.screenRest":
                    continue
                walk_object(path, resolved)
            elif resolved.get("type") == "array" and isinstance(resolved.get("items"), dict):
                item_resolved = resolve_ref(schema, resolved["items"])
                if item_resolved.get("type") == "object" and "properties" in item_resolved:
                    walk_object(f"{path}[]", item_resolved)

    walk_object("", schema)
    return found


def anchor_for_path(path: str) -> str:
    slug = re.sub(r"[^a-z0-9]+", "-", path.lower()).strip("-")
    return f"key-{slug}"


def build_reference_data(schema: dict[str, Any], meta: dict[str, Any]) -> dict[str, Any]:
    extracted = extract_schema_paths(schema)
    meta_keys: dict[str, Any] = meta["keys"]

    missing_in_meta = sorted(set(extracted.keys()) - set(meta_keys.keys()))
    stale_in_meta = sorted(set(meta_keys.keys()) - set(extracted.keys()))
    if missing_in_meta or stale_in_meta:
        parts = []
        if missing_in_meta:
            parts.append(f"Undocumented schema keys missing from reference-meta.json: {missing_in_meta}")
        if stale_in_meta:
            parts.append(f"Stale keys in reference-meta.json not in schema: {stale_in_meta}")
        raise SystemExit("\n".join(parts))

    groups_out: list[dict[str, Any]] = []
    for group in meta["groups"]:
        gid = group["id"]
        entries: list[dict[str, Any]] = []
        for path, m in meta_keys.items():
            if m["group"] != gid:
                continue
            s = extracted[path]
            entries.append(
                {
                    "id": anchor_for_path(path),
                    "path": path,
                    "group": gid,
                    "type": s["type"],
                    "enum": s["enum"],
                    "bounds": s["bounds"],
                    "default": m["default"],
                    "merge": m["merge"],
                    "editable": m["editable"],
                    "summary": m["summary"],
                    "example": m["example"],
                }
            )
        groups_out.append(
            {
                "id": gid,
                "title": group["title"],
                "summary": group["summary"],
                "keys": entries,
            }
        )

    return {
        "schemaId": schema["$id"],
        "version": 1,
        "keyCount": len(extracted),
        "groups": groups_out,
    }


def render_reference_html(ref_data: dict[str, Any]) -> str:
    lines: list[str] = []
    for group in ref_data["groups"]:
        gid = html.escape(group["id"])
        gtitle = html.escape(group["title"])
        gsummary = html.escape(group["summary"])
        lines.append(f'          <section class="ref-group" id="ref-{gid}" data-ref-group="{gid}">')
        lines.append(f'            <header class="ref-group-head">')
        lines.append(f'              <h3>{gtitle}</h3>')
        lines.append(f'              <p>{gsummary}</p>')
        lines.append(f'            </header>')
        lines.append(f'            <div class="ref-cards">')
        for entry in group["keys"]:
            eid = html.escape(entry["id"])
            epath = html.escape(entry["path"])
            etype = html.escape(entry["type"])
            edefault = html.escape(entry["default"])
            emerge = html.escape(entry["merge"])
            eedit = html.escape(entry["editable"])
            esummary = html.escape(entry["summary"])
            eexample = html.escape(entry["example"])
            search_blob = html.escape(
                f"{entry['path']} {entry['type']} {' '.join(entry['enum'])} {entry['summary']} {entry['merge']}".lower()
            )
            lines.append(
                f'              <article class="ref-card" id="{eid}" data-key-path="{epath}" data-search="{search_blob}">'
            )
            lines.append(f'                <div class="ref-card-top">')
            lines.append(f'                  <a class="ref-key" href="#{eid}"><code>{epath}</code></a>')
            lines.append(f'                  <div class="ref-badges">')
            lines.append(f'                    <span class="badge badge-type">{etype}</span>')
            lines.append(f'                    <span class="badge badge-merge">{emerge}</span>')
            lines.append(f'                    <span class="badge badge-edit">{eedit}</span>')
            lines.append(f'                  </div>')
            lines.append(f'                </div>')
            lines.append(f'                <p class="ref-summary">{esummary}</p>')
            lines.append(f'                <dl class="ref-facts">')
            lines.append(f'                  <div><dt>Default</dt><dd><code>{edefault}</code></dd></div>')
            if entry["enum"]:
                enum_html = " ".join(f"<code>{html.escape(v)}</code>" for v in entry["enum"])
                lines.append(f'                  <div><dt>Allowed values</dt><dd class="ref-enum">{enum_html}</dd></div>')
            if entry["bounds"]:
                lines.append(
                    f'                  <div><dt>Bounds</dt><dd><code>{html.escape(entry["bounds"])}</code></dd></div>'
                )
            lines.append(f'                </dl>')
            lines.append(f'                <pre class="ref-example"><code>{eexample}</code></pre>')
            lines.append(f'              </article>')
        lines.append(f'            </div>')
        lines.append(f'          </section>')
    return "\n".join(lines)


def inject_html(existing: str, rendered_cards: str) -> str:
    if BEGIN_MARKER not in existing or END_MARKER not in existing:
        raise SystemExit(f"{DOCS_HTML} is missing {BEGIN_MARKER} / {END_MARKER} markers.")
    before, rest = existing.split(BEGIN_MARKER, 1)
    _, after = rest.split(END_MARKER, 1)
    return f"{before}{BEGIN_MARKER}\n{rendered_cards}\n          {END_MARKER}{after}"


def main() -> int:
    parser = argparse.ArgumentParser(description="Sync or check Mirror v1 schema docs.")
    parser.add_argument("--check", action="store_true", help="Verify parity without modifying files.")
    args = parser.parse_args()

    canonical_bytes = CANONICAL_SCHEMA.read_bytes()
    schema = json.loads(canonical_bytes.decode("utf-8"))
    meta = json.loads(REFERENCE_META.read_text(encoding="utf-8"))
    ref_data = build_reference_data(schema, meta)
    json_payload = json.dumps(ref_data, indent=2) + "\n"
    rendered_html = render_reference_html(ref_data)

    for label, text in (("reference-meta.json", REFERENCE_META.read_text(encoding="utf-8")), ("schema-reference.json", json_payload)):
        if "\u2014" in text or "\u2015" in text:
            raise SystemExit(f"Disallowed em-dash or horizontal bar found in {label}.")

    if args.check:
        errors: list[str] = []
        if not PUBLISHED_SCHEMA.is_file() or PUBLISHED_SCHEMA.read_bytes() != canonical_bytes:
            errors.append(f"{PUBLISHED_SCHEMA.relative_to(REPO_ROOT)} is out of sync with {CANONICAL_SCHEMA.relative_to(REPO_ROOT)}.")
        if not DOCS_JSON.is_file() or DOCS_JSON.read_text(encoding="utf-8") != json_payload:
            errors.append(f"{DOCS_JSON.relative_to(REPO_ROOT)} is out of sync. Run: python3 scripts/sync-schema-docs.py")
        if not DOCS_HTML.is_file():
            errors.append(f"Missing {DOCS_HTML.relative_to(REPO_ROOT)}.")
        else:
            current_html = DOCS_HTML.read_text(encoding="utf-8")
            expected_html = inject_html(current_html, rendered_html)
            if current_html != expected_html:
                errors.append(f"{DOCS_HTML.relative_to(REPO_ROOT)} reference cards are out of sync. Run: python3 scripts/sync-schema-docs.py")
        if errors:
            for e in errors:
                print(e, file=sys.stderr)
            return 1
        print(f"Schema docs parity passed: {ref_data['keyCount']} documented keys match mirror-profile.v1.json 100%.")
        return 0

    PUBLISHED_SCHEMA.parent.mkdir(parents=True, exist_ok=True)
    PUBLISHED_SCHEMA.write_bytes(canonical_bytes)
    DOCS_JSON.parent.mkdir(parents=True, exist_ok=True)
    DOCS_JSON.write_text(json_payload, encoding="utf-8")
    if DOCS_HTML.is_file():
        current_html = DOCS_HTML.read_text(encoding="utf-8")
        DOCS_HTML.write_text(inject_html(current_html, rendered_html), encoding="utf-8")
    print(f"Synced {ref_data['keyCount']} schema keys into {DOCS_JSON.relative_to(REPO_ROOT)} and {DOCS_HTML.relative_to(REPO_ROOT)}.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
