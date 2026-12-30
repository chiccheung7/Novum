#!/usr/bin/env python3
"""Prepare pinned libass native sources and the current Novum Media3 adapter.

Python 3.11+, standard library only. Every input archive/AAR is SHA-256 pinned.
The package expands all upstream git submodules, including FreeType's dlg.
It also snapshots local adapter sources/configuration; it never builds or publishes binaries.
"""

from __future__ import annotations

import argparse
import copy
import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import posixpath
import tarfile
import urllib.request


REPO = Path(__file__).resolve().parent.parent
PINS = REPO / "tools/libass/sources.json"
PREFIX = "Novum-libass-source-0.5.1"


def sha256(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def fetch(url: str, path: Path, expected: str, offline: bool) -> Path:
    if path.is_file():
        if sha256(path) != expected:
            raise ValueError(f"Cached input hash mismatch: {path.name}")
        return path
    if offline:
        raise FileNotFoundError(f"Offline input missing: {path}")
    if not url.startswith(("https://codeload.github.com/", "https://repo.maven.apache.org/")):
        raise ValueError("Unexpected download endpoint")
    path.parent.mkdir(parents=True, exist_ok=True)
    partial = path.with_suffix(path.suffix + ".partial")
    try:
        request = urllib.request.Request(url, headers={"User-Agent": "Novum-source-bundle/0.5.1"})
        with urllib.request.urlopen(request, timeout=120) as source, partial.open("xb") as dest:
            while block := source.read(1024 * 1024):
                dest.write(block)
        if sha256(partial) != expected:
            raise ValueError(f"Downloaded input hash mismatch: {path.name}")
        partial.replace(path)
    finally:
        if partial.exists():
            partial.unlink()
    return path


def safe_path(name: str) -> PurePosixPath:
    path = PurePosixPath(name)
    if path.is_absolute() or ".." in path.parts or "\\" in name:
        raise ValueError(f"Unsafe archive path: {name}")
    return path


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache-dir", type=Path, default=REPO / "build/libass-source-cache")
    parser.add_argument("--output", type=Path, default=REPO / "build/Novum-libass-source-0.5.1.tar.gz")
    parser.add_argument("--aar", type=Path, help="Already downloaded ass-kt-0.5.1.aar to verify")
    parser.add_argument("--offline", action="store_true", help="Use verified cached inputs only")
    args = parser.parse_args()
    pins = json.loads(PINS.read_text(encoding="utf-8"))
    output = args.output.resolve()
    checksum_file = output.with_name(output.name + ".sha256")
    if output.exists() or checksum_file.exists():
        raise FileExistsError("Refusing to overwrite an existing source bundle/checksum")
    aar_spec = pins["aar"]
    aar = args.aar or args.cache_dir / "ass-kt-0.5.1.aar"
    if args.aar:
        if sha256(aar) != aar_spec["sha256"]:
            raise ValueError("Input AAR is not the reviewed ass-kt:0.5.1 binary")
    else:
        fetch(aar_spec["url"], aar, aar_spec["sha256"], args.offline)
    inputs = []
    for spec in pins["sources"]:
        commit = spec["commit"]
        if len(commit) != 40 or any(c not in "0123456789abcdef" for c in commit):
            raise ValueError("Source must be pinned to a full Git commit")
        archive = fetch(
            f"https://codeload.github.com/{spec['repository']}/tar.gz/{commit}",
            args.cache_dir / spec["archive"], spec["sha256"], args.offline,
        )
        inputs.append((spec, archive))
        print(f"Verified source: {spec['name']} {commit[:12]}")
    output.parent.mkdir(parents=True, exist_ok=True)
    hashes: dict[str, str] = {}
    names: set[str] = set()

    def add_bytes(tar: tarfile.TarFile, name: str, data: bytes, mode: int = 0o644) -> None:
        safe_path(name)
        if name in names:
            raise ValueError(f"Duplicate bundle file: {name}")
        names.add(name)
        entry = tarfile.TarInfo(f"{PREFIX}/{name}")
        entry.size, entry.mode, entry.mtime = len(data), mode, 0
        tar.addfile(entry, io.BytesIO(data))
        hashes[name] = hashlib.sha256(data).hexdigest()

    try:
        # No extraction occurs on the host. Each source archive is mapped into
        # its original submodule location, retaining upstream file modes/links.
        with tarfile.open(output, "w:gz", format=tarfile.PAX_FORMAT) as target:
            for spec, archive in inputs:
                with tarfile.open(archive, "r:gz") as source:
                    root = f"{spec['repository'].split('/')[-1]}-{spec['commit']}"
                    for member in source:
                        path = safe_path(member.name)
                        if not path.parts or path.parts[0] != root:
                            raise ValueError(f"Unexpected source archive root: {member.name}")
                        relative = str(PurePosixPath(*path.parts[1:]))
                        if relative == ".":
                            continue
                        name = f"{spec['destination']}/{relative}"
                        if member.isfile():
                            stream = source.extractfile(member)
                            if stream is None:
                                raise ValueError(f"Unreadable source file: {name}")
                            add_bytes(target, name, stream.read(), member.mode)
                        elif member.isdir():
                            # Tar readers create parent directories automatically.
                            continue
                        elif member.issym():
                            resolved = posixpath.normpath(posixpath.join(posixpath.dirname(relative), member.linkname))
                            safe_path(resolved)
                            if name in names:
                                raise ValueError(f"Duplicate bundle link: {name}")
                            names.add(name)
                            link = copy.copy(member)
                            link.name = f"{PREFIX}/{name}"
                            link.uid = link.gid = link.mtime = 0
                            link.uname = link.gname = ""
                            link.pax_headers = {}
                            target.addfile(link)
                        else:
                            raise ValueError(f"Unsupported source entry: {member.name}")
            add_bytes(target, "SOURCE-PINS.json", PINS.read_bytes())
            add_bytes(target, "rebuild-native.sh", (REPO / "tools/libass/rebuild-native.sh").read_bytes(), 0o755)
            add_bytes(target, "prepare-libass-source.py", Path(__file__).read_bytes(), 0o755)
            add_bytes(target, "NOVUM-LIBASS.md", (REPO / "docs/libass.md").read_bytes())
            add_bytes(target, "NOVUM-NOTICE", (REPO / "NOTICE").read_bytes())
            add_bytes(target, "NOVUM-LICENSE", (REPO / "LICENSE").read_bytes())
            adapter = REPO / "libass-media"
            for name in ("build.gradle.kts", "consumer-rules.pro", "LICENSE", "UPSTREAM"):
                add_bytes(target, f"novum/libass-media/{name}", (adapter / name).read_bytes())
            excluded = {"build", ".gradle", ".kotlin", ".idea", "local.properties", "keystore.properties", "signing.properties"}
            for source in sorted((adapter / "src").rglob("*")):
                relative = source.relative_to(adapter)
                if any(part in excluded for part in relative.parts):
                    continue
                if source.is_symlink():
                    raise ValueError(f"Unexpected local adapter symlink: {relative}")
                if source.is_file():
                    add_bytes(target, f"novum/libass-media/{relative.as_posix()}", source.read_bytes())
            add_bytes(target, "novum/gradle/libs.versions.toml", (REPO / "gradle/libs.versions.toml").read_bytes())
            add_bytes(target, "novum/gradle/android-library.gradle", (REPO / "gradle/android-library.gradle").read_bytes())
            for licence in sorted((REPO / "docs/licenses").glob("*")):
                if licence.is_file():
                    add_bytes(target, f"licenses/{licence.name}", licence.read_bytes())
            lines = "".join(f"{digest}  {name}\n" for name, digest in sorted(hashes.items()))
            add_bytes(target, "SHA256SUMS", lines.encode("utf-8"))
        # Re-read every regular member, including the generated manifest.
        with tarfile.open(output, "r:gz") as verify:
            for member in verify:
                if member.isfile():
                    name = member.name.removeprefix(PREFIX + "/")
                    stream = verify.extractfile(member)
                    if stream is None or hashlib.sha256(stream.read()).hexdigest() != hashes[name]:
                        raise ValueError(f"Bundle read-back failed: {name}")
        digest = sha256(output)
        checksum_file.write_text(f"{digest}  {output.name}\n", encoding="utf-8", newline="\n")
        print(json.dumps({"bundle": str(output), "sha256": digest, "regular_files": len(hashes), "aar_sha256": aar_spec["sha256"]}))
    except BaseException:
        if output.exists():
            output.unlink()
        raise


if __name__ == "__main__":
    main()
