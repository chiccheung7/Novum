#!/usr/bin/env python3
"""Check LibVLC's Java/JNI ABI in an APK after R8 (standard library only).

Usage:
  python tools/verify-libvlc-release.py app-arm-release.apk --aar libvlc-all-3.7.8.aar

Reads actual class/member definitions from every classes*.dex, not just string
references or an unobfuscated test APK. The complete upstream libvlc Java ABI is
kept intentionally: libvlcjni looks up otherwise unreachable classes/members at
JNI_OnLoad, and a failure makes the upstream LibVLC loader exit the process.
Also checks class names embedded in each packaged libvlcjni.so against the DEX.
This structural gate complements release-device playback tests; it does not run
native code or establish decoder/surface correctness.
"""

from __future__ import annotations

import argparse
import io
import json
from pathlib import Path
import re
import struct
import sys
import zipfile


PREFIX = "Lorg/videolan/libvlc/"


def class_abi(data: bytes) -> tuple[str, set[tuple[str, str]], dict[tuple[str, str], bool]]:
    """Return JVM class descriptor, fields and methods (including native flag)."""
    if data[:4] != b"\xca\xfe\xba\xbe":
        raise ValueError("Invalid Java class file")
    pos = 8

    def u2() -> int:
        nonlocal pos
        value = struct.unpack_from(">H", data, pos)[0]
        pos += 2
        return value

    pool: dict[int, str | int] = {}
    pool_count = u2()
    index = 1
    while index < pool_count:
        tag = data[pos]
        pos += 1
        if tag == 1:
            length = u2()
            pool[index] = data[pos:pos + length].decode("utf-8", errors="replace")
            pos += length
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
            raise ValueError(f"Unsupported Java constant-pool tag {tag}")
        index += 1
    u2()  # access flags
    class_index = u2()
    descriptor = "L" + str(pool[pool[class_index]]) + ";"
    u2()  # superclass
    interface_count = u2()
    pos += 2 * interface_count

    def members() -> dict[tuple[str, str], bool]:
        nonlocal pos
        result = {}
        for _ in range(u2()):
            flags = u2()
            name, signature = str(pool[u2()]), str(pool[u2()])
            result[name, signature] = bool(flags & 0x0100)
            for _ in range(u2()):
                u2()
                length = struct.unpack_from(">I", data, pos)[0]
                pos += 4 + length
        return result

    return descriptor, set(members()), members()


def dex_abi(data: bytes) -> dict[str, tuple[set[tuple[str, str]], dict[tuple[str, str], bool]]]:
    """Read DEX class_data definitions. Referenced-only methods don't count."""
    if not re.fullmatch(rb"dex\n0[34][0-9]\x00", data[:8]):
        raise ValueError("Unsupported or invalid DEX header")
    if struct.unpack_from("<I", data, 40)[0] != 0x12345678:
        raise ValueError("Only little-endian DEX files are supported")

    def uleb(pos: int) -> tuple[int, int]:
        value = 0
        for shift in range(0, 35, 7):
            b = data[pos]
            pos += 1
            value |= (b & 0x7f) << shift
            if not b & 0x80:
                return value, pos
        raise ValueError("Invalid ULEB128")

    string_count, string_off, type_count, type_off, proto_count, proto_off, field_count, field_off, method_count, method_off, class_count, class_off = struct.unpack_from("<12I", data, 56)
    strings = []
    for i in range(string_count):
        p = struct.unpack_from("<I", data, string_off + 4 * i)[0]
        _, p = uleb(p)
        strings.append(data[p:data.index(b"\0", p)].decode("utf-8", errors="replace"))
    types = [strings[struct.unpack_from("<I", data, type_off + 4 * i)[0]] for i in range(type_count)]
    protos = []
    for i in range(proto_count):
        _, return_idx, parameters = struct.unpack_from("<III", data, proto_off + 12 * i)
        args = []
        if parameters:
            count = struct.unpack_from("<I", data, parameters)[0]
            args = [types[struct.unpack_from("<H", data, parameters + 4 + 2 * j)[0]] for j in range(count)]
        protos.append("(" + "".join(args) + ")" + types[return_idx])
    fields = []
    for i in range(field_count):
        _, type_idx, name_idx = struct.unpack_from("<HHI", data, field_off + 8 * i)
        fields.append((strings[name_idx], types[type_idx]))
    methods = []
    for i in range(method_count):
        _, proto_idx, name_idx = struct.unpack_from("<HHI", data, method_off + 8 * i)
        methods.append((strings[name_idx], protos[proto_idx]))
    result = {}
    for i in range(class_count):
        class_idx, _, _, _, _, _, class_data, _ = struct.unpack_from("<8I", data, class_off + 32 * i)
        name = types[class_idx]
        if not name.startswith(PREFIX):
            continue
        defined_fields: set[tuple[str, str]] = set()
        defined_methods: dict[tuple[str, str], bool] = {}
        if class_data:
            pos = class_data
            counts = []
            for _ in range(4):
                count, pos = uleb(pos)
                counts.append(count)
            for count in counts[:2]:
                index = 0
                for _ in range(count):
                    delta, pos = uleb(pos)
                    _, pos = uleb(pos)
                    index += delta
                    defined_fields.add(fields[index])
            for count in counts[2:]:
                index = 0
                for _ in range(count):
                    delta, pos = uleb(pos)
                    flags, pos = uleb(pos)
                    _, pos = uleb(pos)  # code offset
                    index += delta
                    defined_methods[methods[index]] = bool(flags & 0x0100)
        result[name] = defined_fields, defined_methods
    return result


def verify(apk: Path, aar: Path) -> dict:
    expected = {}
    with zipfile.ZipFile(aar) as archive:
        with zipfile.ZipFile(io.BytesIO(archive.read("classes.jar"))) as classes:
            for name in classes.namelist():
                if name.startswith("org/videolan/libvlc/") and name.endswith(".class"):
                    descriptor, fields, methods = class_abi(classes.read(name))
                    expected[descriptor] = fields, methods
    if len(expected) < 16:
        raise ValueError("The AAR does not contain the expected LibVLC Java API")

    actual = {}
    missing_native_classes = []
    native_libraries = []
    with zipfile.ZipFile(apk) as archive:
        dex_files = [n for n in archive.namelist() if re.fullmatch(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex", n)]
        if not dex_files:
            raise ValueError("APK has no classes*.dex")
        for name in dex_files:
            found = dex_abi(archive.read(name))
            duplicate = actual.keys() & found.keys()
            if duplicate:
                raise ValueError(f"Duplicate LibVLC class definitions: {sorted(duplicate)}")
            actual.update(found)
        for name in archive.namelist():
            if re.fullmatch(r"lib/[^/]+/libvlcjni\.so", name):
                native_libraries.append(name)
                descriptors = {"L" + n.decode() + ";" for n in re.findall(rb"org/videolan/libvlc/[A-Za-z0-9_/$]+", archive.read(name))}
                if len(descriptors) < 16:
                    raise ValueError(f"Could not inspect JNI class references in {name}")
                missing_native_classes.extend(f"{name}: {n}" for n in sorted(descriptors - actual.keys()))
        if not native_libraries:
            raise ValueError("APK has no libvlcjni.so")

    missing_classes = sorted(expected.keys() - actual.keys())
    missing_members = []
    changed_native_methods = []
    for name in expected.keys() & actual.keys():
        expected_fields, expected_methods = expected[name]
        actual_fields, actual_methods = actual[name]
        missing_members.extend(f"{name}->{member}:{signature}" for member, signature in sorted(expected_fields - actual_fields))
        # R8 can legally remove/rewrite class initializers; JNI never calls <clinit>.
        missing_members.extend(f"{name}->{member}{signature}" for member, signature in sorted(expected_methods.keys() - actual_methods.keys()) if member != "<clinit>")
        changed_native_methods.extend(f"{name}->{member}{signature}" for (member, signature), native in expected_methods.items() if native and actual_methods.get((member, signature)) is False)
    return {
        "ok": not (missing_classes or missing_members or changed_native_methods or missing_native_classes),
        "apk": str(apk),
        "aar": str(aar),
        "upstream_classes": len(expected),
        "packaged_classes": len(actual),
        "native_libraries": native_libraries,
        "missing_classes": missing_classes,
        "missing_members": sorted(missing_members),
        "changed_native_methods": sorted(changed_native_methods),
        "missing_native_classes": missing_native_classes,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--aar", required=True, type=Path)
    parser.add_argument("--report", type=Path, help="Write the full JSON result, including every ABI mismatch")
    args = parser.parse_args()
    try:
        report = verify(args.apk, args.aar)
    except (ValueError, KeyError, IndexError, OSError, struct.error, zipfile.BadZipFile) as error:
        print(f"FAIL: {error}", file=sys.stderr)
        return 2
    if args.report:
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(f"{'PASS' if report['ok'] else 'FAIL'}: LibVLC Java/JNI ABI; {report['upstream_classes']} upstream classes, {len(report['native_libraries'])} native ABI(s)")
    for key in ("missing_classes", "missing_members", "changed_native_methods", "missing_native_classes"):
        issues = report[key]
        if issues:
            print(f"  {key}: {len(issues)}")
            for issue in issues[:8]:
                print(f"    {issue}")
            if len(issues) > 8:
                print("    ... (use --report for the complete list)")
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
