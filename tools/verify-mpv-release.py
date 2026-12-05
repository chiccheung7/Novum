#!/usr/bin/env python3
"""Verify the pinned FongMi MPV 1.1.9 cohort and JNI definitions in a release APK.

  python tools/verify-mpv-release.py app.apk --upstream-aar mpvlib-fongmi-1.1.9.aar
  python tools/verify-mpv-release.py split.apk --upstream-aar upstream.aar \
      --abi armeabi-v7a --llvm-bin /path/to/ndk/llvm/bin --json report.json

Default: exactly arm64-v8a + armeabi-v7a. Repeat --abi for explicit splits or
the x86_64 test build. Only the Python standard library is required. If AGP
stripped the AAR libraries, supply the SAME llvm-strip used by that build.
Static artifact checks do not prove device loading, playback, TV performance,
ZIP/page alignment of other libraries, or long-term Android ABI compatibility.
"""

from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import io
import json
from pathlib import Path
import re
import struct
import subprocess
import sys
import tempfile
import zipfile
import zlib


AAR_SHA256 = "53d7a08481576b9796f9b99bbd98da157eed2b8d31aedce80b14ac24113302f2"
COHORT = {"libmpv.so", "libplayer.so", "libffmpeg.so", "libc++_shared.so"}
ABIS = {"arm64-v8a": (64, 183), "armeabi-v7a": (32, 40), "x86_64": (64, 62)}
MPV = "Lis/xyz/mpv/MPVLib;"
NODE = "Lis/xyz/mpv/MPVNode;"
STATIC, NATIVE, ABSTRACT = 0x0008, 0x0100, 0x0400
JNI_FLAGS = STATIC | NATIVE | ABSTRACT
LEGACY_LIB = re.compile(
    r"lib(?:vlc[^/]*|avcodec|avdevice|avfilter|avformat|avutil|swresample|swscale|postproc)"
    r"(?:[-.][^/]*)?\.so(?:\.[^/]*)?$", re.I)


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def class_abi(data: bytes) -> dict:
    """Read field/method definitions and flags from an upstream JVM class."""
    if data[:4] != b"\xca\xfe\xba\xbe":
        raise ValueError("Invalid Java class file")
    pos = 8

    def u2() -> int:
        nonlocal pos
        value, = struct.unpack_from(">H", data, pos)
        pos += 2
        return value

    pool = {}
    count, index = u2(), 1
    while index < count:
        tag = data[pos]
        pos += 1
        if tag == 1:
            size = u2()
            pool[index] = data[pos:pos + size].decode("utf-8", errors="replace")
            pos += size
        elif tag == 7:
            pool[index] = u2()
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            pos += 4
        elif tag in (5, 6):
            pos += 8
            index += 1
        elif tag in (8, 16, 19, 20):
            pos += 2
        elif tag == 15:
            pos += 3
        else:
            raise ValueError(f"Unsupported class constant-pool tag {tag}")
        index += 1
    flags, name, superclass = u2(), u2(), u2()
    interfaces = u2()
    pos += 2 * interfaces

    def members() -> dict:
        nonlocal pos
        result = {}
        for _ in range(u2()):
            access, member, descriptor = u2(), str(pool[u2()]), str(pool[u2()])
            result[member, descriptor] = access
            for _ in range(u2()):
                u2()
                size, = struct.unpack_from(">I", data, pos)
                pos += 4 + size
        return result

    return {"name": "L" + str(pool[pool[name]]) + ";", "flags": flags,
            "super": "L" + str(pool[pool[superclass]]) + ";" if superclass else None,
            "fields": members(), "methods": members()}


def dex_abi(data: bytes) -> dict:
    """Read class_data definitions, NOT string references or method_ids alone."""
    if not re.fullmatch(rb"dex\n0(?:35|37|38|39|40)\x00", data[:8]):
        raise ValueError("Unsupported DEX header (expected standalone DEX 035-040)")
    if len(data) < 112 or struct.unpack_from("<III", data, 32) != (len(data), 112, 0x12345678):
        raise ValueError("Invalid DEX size/header/endianness")
    if data[12:32] != hashlib.sha1(data[32:]).digest() or struct.unpack_from("<I", data, 8)[0] != zlib.adler32(data[12:]) & 0xffffffff:
        raise ValueError("DEX signature/checksum mismatch")

    def uleb(pos: int) -> tuple[int, int]:
        value = 0
        for shift in range(0, 35, 7):
            byte = data[pos]
            pos += 1
            value |= (byte & 127) << shift
            if not byte & 128:
                return value, pos
        raise ValueError("Invalid DEX ULEB128")

    sc, so, tc, to, pc, po, fc, fo, mc, mo, cc, co = struct.unpack_from("<12I", data, 56)
    strings = []
    for i in range(sc):
        offset, = struct.unpack_from("<I", data, so + 4 * i)
        _, offset = uleb(offset)
        strings.append(data[offset:data.index(b"\0", offset)].decode("utf-8", errors="replace"))
    types = [strings[struct.unpack_from("<I", data, to + 4 * i)[0]] for i in range(tc)]
    protos = []
    for i in range(pc):
        _, returns, parameters = struct.unpack_from("<III", data, po + 12 * i)
        args = []
        if parameters:
            count, = struct.unpack_from("<I", data, parameters)
            args = [types[struct.unpack_from("<H", data, parameters + 4 + 2 * j)[0]] for j in range(count)]
        protos.append("(" + "".join(args) + ")" + types[returns])
    fields, methods = [], []
    for i in range(fc):
        owner, signature, name = struct.unpack_from("<HHI", data, fo + 8 * i)
        fields.append((owner, strings[name], types[signature]))
    for i in range(mc):
        owner, signature, name = struct.unpack_from("<HHI", data, mo + 8 * i)
        methods.append((owner, strings[name], protos[signature]))
    result = {}
    for i in range(cc):
        cls, flags, superclass, _, _, _, class_data, _ = struct.unpack_from("<8I", data, co + 32 * i)
        name = types[cls]
        if not name.startswith(("Lis/xyz/mpv/", "Lorg/videolan/")):
            continue
        if name in result:
            raise ValueError(f"Duplicate DEX class: {name}")
        defined = {"flags": flags, "super": types[superclass] if superclass != 0xffffffff else None,
                   "fields": {}, "methods": {}}
        if class_data:
            pos, counts = class_data, []
            for _ in range(4):
                count, pos = uleb(pos)
                counts.append(count)
            for group, count in enumerate(counts):
                index = 0
                for _ in range(count):
                    delta, pos = uleb(pos)
                    access, pos = uleb(pos)
                    index += delta
                    entries, kind = (fields, "fields") if group < 2 else (methods, "methods")
                    owner, member, descriptor = entries[index]
                    if owner != cls or (member, descriptor) in defined[kind]:
                        raise ValueError(f"Invalid/duplicate DEX member owner: {name}->{member}")
                    if group >= 2:
                        code, pos = uleb(pos)
                        if not access & (NATIVE | ABSTRACT) and not code:
                            raise ValueError(f"DEX concrete method has no code: {name}->{member}")
                    defined[kind][member, descriptor] = access
        result[name] = defined
    return result


def jni_contract(aar: zipfile.ZipFile) -> dict:
    """Pinned producer's native methods plus reflection cache/Node/Stream contract."""
    with zipfile.ZipFile(io.BytesIO(aar.read("classes.jar"))) as jar:
        upstream = {c["name"]: c for name in jar.namelist()
                    if name.startswith("is/xyz/mpv/") and name.endswith(".class")
                    for c in [class_abi(jar.read(name))]}
    wanted = {MPV: {"fields": {}, "methods": {
        member: flags for member, flags in upstream[MPV]["methods"].items() if flags & NATIVE}},
        NODE: {"fields": {}, "methods": {}}}
    callbacks = {
        "event": ["(I" + NODE + ")V"],
        "eventProperty": ["(Ljava/lang/String;" + value + ")V" for value in ("", "J", "Z", "D", "Ljava/lang/String;", NODE)],
        "eventCommandReply": ["(JIJ)V"], "eventEndFile": ["(IILjava/lang/String;)V"],
        "logMessage": ["(Ljava/lang/String;ILjava/lang/String;)V"],
        "openStream": ["(Ljava/lang/String;)Lis/xyz/mpv/MPVLib$Stream;"],
    }
    for name, descriptors in callbacks.items():
        for descriptor in descriptors:
            wanted[MPV]["methods"][name, descriptor] = STATIC
    for suffix, value in {"StringNode": "Ljava/lang/String;", "BooleanNode": "Z", "IntNode": "J",
                          "DoubleNode": "D", "ByteArrayNode": "[B", "ArrayNode": "[" + NODE,
                          "MapNode": "Ljava/util/Map;"}.items():
        wanted[NODE[:-1] + "$" + suffix + ";"] = {
            "fields": {("value", value): 0}, "methods": {("<init>", "(" + value + ")V"): 0}}
    none = NODE[:-1] + "$None;"
    wanted[none] = {"fields": {("INSTANCE", none): STATIC}, "methods": {}}
    stream = "Lis/xyz/mpv/MPVLib$Stream;"
    wanted[stream] = {"fields": {}, "methods": {
        (name, descriptor): ABSTRACT for name, descriptor in (
            ("read", "(Ljava/nio/ByteBuffer;)I"), ("seek", "(J)J"),
            ("size", "()J"), ("cancel", "()V"), ("close", "()V"))}}
    if not wanted[MPV]["methods"].get(("destroyNative", "()I"), 0) & NATIVE:
        raise ValueError("Pinned AAR lacks destroyNative(): Int")
    for name, contract in wanted.items():
        reference = upstream[name]
        contract["super"] = reference["super"]
        contract["flags"] = reference["flags"]
        for kind in ("fields", "methods"):
            for member, flags in contract[kind].items():
                if reference[kind].get(member, -1) & JNI_FLAGS != flags & JNI_FLAGS:
                    raise ValueError(f"Pinned AAR contract mismatch: {name}->{member}")
    return wanted


def verify_dex(apk: zipfile.ZipFile, contract: dict, issues: list[str]) -> dict:
    actual, files = {}, sorted(n for n in apk.namelist() if re.fullmatch(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex", n))
    if not files:
        issues.append("APK has no classes*.dex")
    for filename in files:
        found = dex_abi(apk.read(filename))
        duplicate = actual.keys() & found.keys()
        if duplicate:
            issues.append(f"Duplicate DEX classes across files: {sorted(duplicate)}")
        actual.update(found)
    for name in actual:
        if name.startswith("Lorg/videolan/"):
            issues.append(f"Legacy VideoLAN class remains: {name}")
    for name, expected in contract.items():
        if name not in actual:
            issues.append(f"Missing JNI class definition: {name}")
            continue
        candidate = actual[name]
        if candidate["super"] != expected["super"] or (candidate["flags"] ^ expected["flags"]) & (0x0200 | ABSTRACT):
            issues.append(f"JNI class superclass/interface/abstract mismatch: {name}")
        for kind in ("fields", "methods"):
            for (member, descriptor), flags in expected[kind].items():
                found = candidate[kind].get((member, descriptor))
                if found is None or (found ^ flags) & JNI_FLAGS:
                    issues.append(f"Missing or wrong JNI {kind[:-1]} flags: {name}->{member}{descriptor}")
    if MPV in actual:
        unexpected = {member for member, flags in actual[MPV]["methods"].items() if flags & NATIVE} - contract[MPV]["methods"].keys()
        issues.extend(f"Unexpected legacy/unpaired native method: {MPV}->{name}{descriptor}"
                      for name, descriptor in sorted(unexpected))
    return {"files": files, "required_classes": len(contract),
            "required_methods": sum(len(c["methods"]) for c in contract.values()),
            "definition_check": "class_data definitions, descriptors, native/static/abstract flags and superclass"}


def elf_loads(data: bytes, abi: str, name: str) -> dict:
    """Check ELF machine and PT_LOAD alignment, allowing audited ARMv7 exceptions."""
    if len(data) < 64 or data[:4] != b"\x7fELF" or data[4] not in (1, 2) or data[5:7] != b"\x01\x01":
        raise ValueError(f"{name}: invalid little-endian ELF")
    bits, machine = 32 if data[4] == 1 else 64, struct.unpack_from("<H", data, 18)[0]
    if (bits, machine) != ABIS[abi] or struct.unpack_from("<H", data, 16)[0] != 3:
        raise ValueError(f"{name}: wrong ELF machine/class/type for {abi}")
    offset, = struct.unpack_from("<Q" if bits == 64 else "<I", data, 32 if bits == 64 else 28)
    size, count = struct.unpack_from("<HH", data, 54 if bits == 64 else 42)
    minimum = 4096 if abi == "armeabi-v7a" and name in {"libplayer.so", "libc++_shared.so"} else 16384
    if not count or count == 0xffff or size < (56 if bits == 64 else 32) or offset + size * count > len(data):
        raise ValueError(f"{name}: invalid ELF program header table")
    loads = []
    for i in range(count):
        values = struct.unpack_from("<IIQQQQQQ" if bits == 64 else "<IIIIIIII", data, offset + size * i)
        if bits == 64:
            kind, _, file_offset, address, _, file_size, memory_size, alignment = values
        else:
            kind, file_offset, address, _, file_size, memory_size, _, alignment = values
        if kind != 1:
            continue
        if (alignment < minimum or alignment & (alignment - 1) or
                file_offset % alignment != address % alignment or file_size > memory_size or
                file_offset + file_size > len(data)):
            raise ValueError(f"{name}: invalid PT_LOAD or alignment below {minimum}")
        loads.append(alignment)
    if not loads:
        raise ValueError(f"{name}: no PT_LOAD segments")
    return {"bits": bits, "machine": machine, "pt_load_alignments": loads,
            "minimum_required": minimum, "all_loads_16k": all(a >= 16384 for a in loads)}


def stripped(data: bytes, tool: Path, directory: Path, name: str) -> bytes:
    source, output = directory / (name + ".in"), directory / (name + ".out")
    source.write_bytes(data)
    result = subprocess.run([str(tool), "--strip-unneeded", "-o", str(output), str(source)],
                            capture_output=True, text=True, errors="replace", timeout=120)
    if result.returncode:
        raise ValueError(f"llvm-strip failed for {name}: {result.stderr.strip()[:600]}")
    return output.read_bytes()


def verify_native(apk: zipfile.ZipFile, upstream: zipfile.ZipFile, abis: set[str],
                  tool: Path | None, issues: list[str]) -> list[dict]:
    entries = [n for n in apk.namelist() if n.startswith("lib/") and not n.endswith("/")]
    packaged_abis = {n.split("/")[1] for n in entries}
    if packaged_abis != abis:
        issues.append(f"Packaged ABIs {sorted(packaged_abis)} != requested {sorted(abis)}")
    for path in apk.namelist():
        if LEGACY_LIB.fullmatch(path.rsplit("/", 1)[-1]):
            issues.append(f"Legacy VLC/split FFmpeg library remains: {path}")
    results = []
    with tempfile.TemporaryDirectory(prefix="verify-mpv-") as directory:
        for abi in sorted(abis):
            expected = {n.rsplit("/", 1)[-1] for n in upstream.namelist()
                        if n.startswith(f"jni/{abi}/") and n.endswith(".so")}
            if expected != COHORT:
                raise ValueError(f"Upstream {abi} is not the audited four-library cohort")
            for name in sorted(COHORT):
                path = f"lib/{abi}/{name}"
                if path not in apk.namelist():
                    issues.append(f"Missing cohort library: {path}")
                    continue
                source, actual = upstream.read(f"jni/{abi}/{name}"), apk.read(path)
                row = {"path": path, "sha256": sha256(actual), "upstream_sha256": sha256(source)}
                try:
                    row["elf"] = elf_loads(actual, abi, name)
                except ValueError as error:
                    issues.append(f"{path}: {error}")
                row["comparison"] = "raw-exact" if source == actual else "mismatch"
                if source != actual and tool:
                    left = stripped(source, tool, Path(directory), "upstream")
                    right = stripped(actual, tool, Path(directory), "packaged")
                    row.update(stripped_upstream_sha256=sha256(left), stripped_packaged_sha256=sha256(right))
                    if left == right:
                        row["comparison"] = "llvm-strip-unneeded-exact"
                if row["comparison"] == "mismatch":
                    issues.append(f"Native bytes differ from pinned cohort: {path}" +
                                  (" (supply build's --llvm-bin if AGP stripped symbols)" if not tool else " (even after identical strip)"))
                results.append(row)
    return results


def checked_zip(path: Path) -> zipfile.ZipFile:
    archive = zipfile.ZipFile(path)
    try:
        duplicates = [name for name, count in Counter(archive.namelist()).items() if count > 1]
        if duplicates:
            raise ValueError(f"Duplicate ZIP entries in {path.name}: {duplicates}")
        bad = archive.testzip()
        if bad:
            raise ValueError(f"ZIP CRC mismatch in {path.name}: {bad}")
        return archive
    except Exception:
        archive.close()
        raise


def verify(apk: Path, aar: Path, abis: set[str], tool: Path | None) -> dict:
    digest = hashlib.sha256()
    with aar.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    actual_sha = digest.hexdigest()
    if actual_sha != AAR_SHA256:
        raise ValueError(f"Unreviewed upstream AAR SHA256: {actual_sha}; expected {AAR_SHA256}")
    issues = []
    with checked_zip(aar) as upstream, checked_zip(apk) as packaged:
        contract = jni_contract(upstream)
        dex = verify_dex(packaged, contract, issues)
        natives = verify_native(packaged, upstream, abis, tool, issues)
    return {"ok": not issues, "apk": str(apk), "upstream_aar": str(aar), "upstream_sha256": actual_sha,
            "requested_abis": sorted(abis), "x86_64_test_only": "x86_64" in abis,
            "zip_crc": "all APK/AAR entries checked", "dex": dex, "native": natives, "issues": issues,
            "llvm_strip": str(tool) if tool else None,
            "scope": "Static pinned-cohort/JNI gate only. ARMv7 libplayer/libc++ may use 4K PT_LOAD; "
                     "64-bit MPV cohort requires >=16K PT_LOAD. No APK ZIP alignment, other-library 16K, "
                     "device-loader, playback, TV performance or long-term ABI claim."}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--upstream-aar", required=True, type=Path)
    parser.add_argument("--abi", action="append", choices=tuple(ABIS), help="Repeat for explicit APK ABIs; default: both ARM ABIs")
    parser.add_argument("--llvm-bin", type=Path, help="Directory containing build's llvm-strip[.exe], or that executable")
    parser.add_argument("--json", type=Path, help="Write the complete machine-readable report")
    args = parser.parse_args()
    try:
        tool = args.llvm_bin
        if tool and tool.is_dir():
            tool = next((tool / name for name in ("llvm-strip.exe", "llvm-strip") if (tool / name).is_file()), tool / "llvm-strip")
        if tool and not tool.is_file():
            raise ValueError("--llvm-bin must identify an existing llvm-strip executable or directory")
        report = verify(args.apk, args.upstream_aar, set(args.abi or ("arm64-v8a", "armeabi-v7a")), tool)
    except (ValueError, KeyError, IndexError, OSError, struct.error, zipfile.BadZipFile, subprocess.SubprocessError) as error:
        report = {"ok": False, "apk": str(args.apk), "issues": [str(error)]}
    if args.json:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(f"{'PASS' if report['ok'] else 'FAIL'}: static FongMi MPV 1.1.9 cohort/JNI gate")
    for issue in report["issues"]:
        print("  " + issue)
    if report["ok"]:
        print(f"  {len(report['native'])} cohort libraries; {report['dex']['required_methods']} JNI methods; all ZIP CRCs checked")
        print("  " + report["scope"])
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
