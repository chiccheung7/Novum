#!/usr/bin/env python3
"""Apply the reviewed FVP SurfaceView lifetime fence to the locked pub source.

An Android platform view borrows its native player's API. Readiness and retirement
are acknowledged on Android's main thread under independent lifetime tokens.
Unknown package revisions or local edits fail before any file is modified.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parent.parent
PATCH = ROOT / "tools/patches/fvp-surface-lifecycle.patch"
MANIFEST = ROOT / "tools/patches/fvp-surface-lifecycle.json"
UPGRADE = ROOT / "tools/patches/fvp-surface-ready-upgrade.patch"


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def apply_exact_patch(patch: bytes, originals: dict[str, bytes]) -> dict[str, bytes]:
    """Apply unified hunks at their exact source positions; no fuzz or search."""
    lines = patch.decode("utf-8").splitlines(keepends=True)
    outputs = {}
    cursor = 0
    while cursor < len(lines):
        if not lines[cursor].startswith("--- "):
            raise ValueError("Invalid patch file header")
        before_name = lines[cursor][4:].strip()
        cursor += 1
        if cursor >= len(lines) or not lines[cursor].startswith("+++ b/"):
            raise ValueError("Invalid patch output header")
        name = lines[cursor][6:].strip()
        cursor += 1
        if name not in originals or name in outputs or before_name not in ("a/" + name, "/dev/null"):
            raise ValueError("Unexpected patch path")
        original = originals[name].decode("utf-8").splitlines(keepends=True)
        consumed = 0
        output = []
        while cursor < len(lines) and lines[cursor].startswith("@@ "):
            match = re.fullmatch(r"@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@\n", lines[cursor])
            if not match:
                raise ValueError("Invalid patch hunk")
            old_start, old_count, new_start, new_count = match.groups()
            old_start = max(0, int(old_start) - 1)
            old_count, new_count = int(old_count or 1), int(new_count or 1)
            if old_start < consumed or old_start > len(original):
                raise ValueError("Patch hunk offset mismatch")
            output.extend(original[consumed:old_start])
            consumed = old_start
            if len(output) != max(0, int(new_start) - 1):
                raise ValueError("Patch output offset mismatch")
            cursor += 1
            removed = added = 0
            while cursor < len(lines) and lines[cursor][:1] in (" ", "+", "-"):
                if lines[cursor].startswith("--- "):
                    break
                marker, body = lines[cursor][0], lines[cursor][1:]
                if marker in (" ", "-"):
                    if consumed >= len(original) or original[consumed] != body:
                        raise ValueError("Patch source context mismatch")
                    consumed += 1
                    removed += 1
                if marker in (" ", "+"):
                    output.append(body)
                    added += 1
                cursor += 1
            if (removed, added) != (old_count, new_count):
                raise ValueError("Patch hunk line count mismatch")
        output.extend(original[consumed:])
        outputs[name] = "".join(output).encode("utf-8")
    if set(outputs) != set(originals):
        raise ValueError("Patch does not cover every pinned source file")
    return outputs


def prepare(pub_cache: Path, receipt: Path | None = None) -> dict:
    metadata = json.loads(MANIFEST.read_text(encoding="utf-8"))
    package = metadata["package"]
    stamp = pub_cache / "hosted-hashes/pub.dev" / f"{package}.sha256"
    if stamp.read_text(encoding="utf-8").strip() != metadata["archive_sha256"]:
        raise ValueError("Unreviewed FVP pub archive")
    patch = PATCH.read_bytes()
    if digest(patch) != metadata["patch_sha256"]:
        raise ValueError("FVP SurfaceView patch hash mismatch")
    upgrade = None
    if "upgrade_patch_sha256" in metadata:
        upgrade = UPGRADE.read_bytes()
        if digest(upgrade) != metadata["upgrade_patch_sha256"]:
            raise ValueError("FVP SurfaceView upgrade patch hash mismatch")
    source = pub_cache / "hosted/pub.dev" / package
    files = {}
    actuals = {}
    for name, expected in metadata["files"].items():
        path = source / name
        data = path.read_bytes() if path.exists() else b""
        actual = digest(data) if path.exists() else None
        accepted = (expected["original_sha256"], expected["patched_sha256"],
                    metadata.get("previous_files", {}).get(name, "not-accepted"))
        if actual not in accepted:
            raise ValueError(f"Unreviewed FVP source edit: {name}")
        files[name] = data
        actuals[name] = actual
    # Treat a partially patched package as unexpected rather than guessing how
    # an interrupted edit occurred. A coherent previous patch may be upgraded
    # only with its own exact hashes/hunks, never by accepting arbitrary edits.
    original = {name: value["original_sha256"] for name, value in metadata["files"].items()}
    patched = {name: value["patched_sha256"] for name, value in metadata["files"].items()}
    if actuals == patched:
        pending = {}
    elif actuals == original:
        pending = apply_exact_patch(patch, files)
    elif actuals == metadata.get("previous_files"):
        if upgrade is None:
            raise ValueError("Missing FVP SurfaceView upgrade patch")
        pending = apply_exact_patch(upgrade, files)
    else:
        raise ValueError("FVP source is only partially patched")
    if pending:
        for name, data in pending.items():
            if digest(data) != metadata["files"][name]["patched_sha256"]:
                raise ValueError(f"FVP patch output hash mismatch: {name}")
        for name, data in pending.items():
            (source / name).write_bytes(data)
    recipe_names = ["tools/prepare-fvp-surface.py", "tools/patches/fvp-surface-lifecycle.patch",
                    "tools/patches/fvp-surface-lifecycle.json"]
    if "upgrade_patch_sha256" in metadata:
        # Bind the upgrade input in every receipt, including clean builds.
        recipe_names.append("tools/patches/fvp-surface-ready-upgrade.patch")
    result = dict(metadata, strategy="await token-bound Android Surface readiness and retirement acknowledgements",
                  recipe_sources={name: digest((ROOT / name).read_bytes()) for name in recipe_names})
    if receipt is not None:
        receipt.parent.mkdir(parents=True, exist_ok=True)
        receipt.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--pub-cache", required=True, type=Path)
    args = parser.parse_args()
    prepare(args.pub_cache, ROOT / ".gradle/fvp-validation/fvp-surface-source-patch.json")
    print("FVP SurfaceView lifetime source patch verified")


if __name__ == "__main__":
    main()
