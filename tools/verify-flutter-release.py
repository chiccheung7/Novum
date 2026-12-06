#!/usr/bin/env python3
"""Check Flutter's reflection and plugin entry points in the final minified APK.

This reads DEX class definitions and executable method references, rather than
trusting source annotations, keep-rule text, or strings left in an APK. Run it
on each release split with that build's R8 mapping. Device playback is separate.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
import zipfile


REGISTRANT = "io.flutter.plugins.GeneratedPluginRegistrant"
ENGINE = "io.flutter.embedding.engine.FlutterEngine"
PLUGIN = "io.flutter.embedding.engine.plugins.FlutterPlugin"
REGISTRY = "io.flutter.embedding.engine.FlutterEngineConnectionRegistry"
PLUGINS = (
    "com.mediadevkit.fvp.FvpPlugin",
    "com.github.dart_lang.jni.JniPlugin",
    "com.github.dart_lang.jni_flutter.JniFlutterPlugin",
    "io.flutter.plugins.videoplayer.VideoPlayerPlugin",
)


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def descriptor(name: str) -> str:
    return "L" + name.replace(".", "/") + ";"


class Dex:
    """Only the standard DEX tables needed to resolve actual method bodies."""

    def __init__(self, data: bytes):
        self.data = data
        require(len(data) >= 112 and data[:8] in {
            b"dex\n035\x00", b"dex\n037\x00", b"dex\n038\x00", b"dex\n039\x00", b"dex\n040\x00"},
                "Expected a standard DEX file")
        # DEX 041 uses a container header/layout; fail until explicitly supported.
        require(self.u32(32) == len(data) and self.u32(36) == 112 and self.u32(40) == 0x12345678,
                "Invalid DEX size, header, or byte order")
        self.strings = []
        count, offset = self.pair(56)
        for index in range(count):
            start, _ = self.uleb(self.u32(offset + 4 * index))
            end = data.index(0, start)
            self.strings.append(data[start:end].decode("utf-8", errors="replace"))
        count, offset = self.pair(64)
        self.types = [self.strings[self.u32(offset + 4 * index)] for index in range(count)]
        self.protos = []
        count, offset = self.pair(72)
        for index in range(count):
            at = offset + 12 * index
            parameters = self.u32(at + 8)
            args = [] if not parameters else [self.types[self.u16(parameters + 4 + 2 * i)]
                                             for i in range(self.u32(parameters))]
            self.protos.append("(" + "".join(args) + ")" + self.types[self.u32(at + 4)])
        count, offset = self.pair(88)
        self.references = []
        for index in range(count):
            at = offset + 8 * index
            self.references.append((self.types[self.u16(at)], self.strings[self.u32(at + 4)],
                                    self.protos[self.u16(at + 2)]))
        self.classes = {}
        count, offset = self.pair(96)
        for index in range(count):
            at = offset + 32 * index
            name, class_data = self.types[self.u32(at)], self.u32(at + 24)
            methods = {}
            self.classes[name] = methods
            if not class_data:
                continue
            counts = []
            for _ in range(4):
                class_data, value = self.uleb(class_data)
                counts.append(value)
            for _ in range(counts[0] + counts[1]):
                class_data, _ = self.uleb(class_data)
                class_data, _ = self.uleb(class_data)
            for size in counts[2:]:
                method_index = 0
                for _ in range(size):
                    class_data, delta = self.uleb(class_data)
                    class_data, flags = self.uleb(class_data)
                    class_data, code = self.uleb(class_data)
                    method_index += delta
                    owner, method, proto = self.references[method_index]
                    require(owner == name, "DEX method belongs to another class")
                    methods[(method, proto)] = (flags, code)

    def u16(self, offset: int) -> int:
        require(0 <= offset <= len(self.data) - 2, "DEX read is outside file bounds")
        return struct.unpack_from("<H", self.data, offset)[0]

    def u32(self, offset: int) -> int:
        require(0 <= offset <= len(self.data) - 4, "DEX read is outside file bounds")
        return struct.unpack_from("<I", self.data, offset)[0]

    def pair(self, offset: int) -> tuple[int, int]:
        return self.u32(offset), self.u32(offset + 4)

    def uleb(self, offset: int) -> tuple[int, int]:
        result = 0
        for shift in range(0, 35, 7):
            require(0 <= offset < len(self.data), "Truncated DEX ULEB128")
            value = self.data[offset]
            require(shift != 28 or value <= 15, "Overflowed DEX ULEB128")
            offset += 1
            result |= (value & 127) << shift
            if not value & 128:
                return offset, result
        raise ValueError("Invalid DEX ULEB128")

    def code_units(self, code: int):
        require(code > 0, "Plugin registrant has no executable method body")
        require(code % 4 == 0 and code + 16 <= len(self.data), "Invalid DEX code item")
        count = self.u32(code + 12)
        require(count <= (len(self.data) - code - 16) // 2, "Truncated DEX method body")
        return struct.unpack_from(f"<{count}H", self.data, code + 16)

    def registrations(self, code: int, add_methods: set) -> dict:
        """Trace typed allocations into real registry.add calls in reachable blocks.

        R8 can inline an empty FvpPlugin constructor into Object.<init>, so a
        constructor method reference alone is neither necessary nor sufficient.
        Keep this deliberately conservative: allocation, initialization, and add
        must remain in one straight-line basic block of the generated entry.
        """
        units = self.code_units(code)
        decoded = {at: (op, width) for at, op, width in instructions(units)}
        successors, block_starts = {}, {0}
        for at, (op, width) in decoded.items():
            after = at + width
            next_at = [after] if after < len(units) else []
            if op in (0x28, 0x29, 0x2a):
                if op == 0x28:
                    relative = struct.unpack("b", bytes([units[at] >> 8]))[0]
                elif op == 0x29:
                    relative = struct.unpack("<h", struct.pack("<H", units[at + 1]))[0]
                else:
                    relative = struct.unpack("<i", struct.pack("<HH", *units[at + 1:at + 3]))[0]
                next_at = [at + relative]
                block_starts.update(next_at + [after])
            elif 0x32 <= op <= 0x3d:
                relative = struct.unpack("<h", struct.pack("<H", units[at + 1]))[0]
                next_at += [at + relative]
                block_starts.update(next_at)
            elif op in (0x2b, 0x2c):
                raise ValueError("Review switch-based generated plugin registration before auditing")
            elif op in (0x0e, 0x0f, 0x10, 0x11, 0x27):
                next_at = []
                block_starts.add(after)
            require(all(target in decoded for target in next_at), "Invalid DEX branch target")
            successors[at] = next_at
        reachable, pending = set(), [0]
        while pending:
            at = pending.pop()
            require(at in decoded, "Empty or invalid registrant code")
            if at not in reachable:
                reachable.add(at)
                pending.extend(successors[at])
        registers, registered = {}, {}
        for at, (op, _) in decoded.items():
            if at not in reachable:
                continue
            if at in block_starts:
                registers = {}
            word = units[at]
            if op == 0x22:  # new-instance vAA, type@BBBB
                registers[word >> 8] = (self.types[units[at + 1]], at, False)
            elif op in (0x07, 0x08, 0x09):  # move-object and its wider register forms
                if op == 0x07:
                    dest, source = word >> 8 & 15, word >> 12
                elif op == 0x08:
                    dest, source = word >> 8, units[at + 1]
                else:
                    dest, source = units[at + 1], units[at + 2]
                value = registers.get(source)
                registers.pop(dest, None)
                if value is not None:
                    registers[dest] = value
            elif op in (*range(0x6e, 0x73), *range(0x74, 0x79)):
                method = self.references[units[at + 1]]
                if op >= 0x74:
                    args = list(range(units[at + 2], units[at + 2] + (word >> 8)))
                else:
                    packed = units[at + 2]
                    args = [(packed >> shift) & 15 for shift in (0, 4, 8, 12)] + [(word >> 8) & 15]
                    args = args[:word >> 12]
                if method[1] == "<init>" and args:
                    allocation = registers.get(args[0])
                    if allocation is not None:
                        for reg, value in list(registers.items()):
                            if value[:2] == allocation[:2]:
                                registers[reg] = (*value[:2], True)
                if method in add_methods:
                    require(len(args) == 2, "Unexpected registry.add calling convention")
                    allocation = registers.get(args[1])
                    if allocation is not None and allocation[2]:
                        registered.setdefault(allocation[0], []).append({
                            "allocationOffset": allocation[1], "addOffset": at,
                            "addMethod": "".join(method)})
            else:
                # Kill overwritten values. Wide writes also clobber the next
                # register; conservatively kill both for other destination ops.
                dest = None
                if op in (0x01, 0x04, 0x12, 0x20, 0x21, 0x23) or 0x52 <= op <= 0x58 or \
                        0x7b <= op <= 0x8f or 0xb0 <= op <= 0xd7:
                    dest = word >> 8 & 15
                elif op in (0x02, 0x05) or 0x0a <= op <= 0x0d or 0x13 <= op <= 0x1c or \
                        0x2d <= op <= 0x31 or 0x44 <= op <= 0x4a or 0x60 <= op <= 0x66 or \
                        0x90 <= op <= 0xaf or 0xd8 <= op <= 0xe2:
                    dest = word >> 8
                elif op in (0x03, 0x06):
                    dest = units[at + 1]
                if dest is not None:
                    registers.pop(dest, None)
                    registers.pop(dest + 1, None)
        return registered


def instructions(units):
    """Decode instruction boundaries; operands must never count as invocations."""
    widths = {**{op: 1 for op in range(0x00, 0x13)},
              0x02: 2, 0x03: 3, 0x05: 2, 0x06: 3, 0x08: 2, 0x09: 3,
              0x13: 2, 0x14: 3, 0x15: 2, 0x16: 2, 0x17: 3, 0x18: 5, 0x19: 2,
              0x1a: 2, 0x1b: 3, 0x1c: 2, 0x1d: 1, 0x1e: 1, 0x1f: 2,
              0x20: 2, 0x21: 1, 0x22: 2, 0x23: 2, 0x24: 3, 0x25: 3,
              0x26: 3, 0x27: 1, 0x28: 1, 0x29: 2, 0x2a: 3, 0x2b: 3, 0x2c: 3,
              **{op: 2 for op in range(0x2d, 0x3e)},
              **{op: 2 for op in range(0x44, 0x6e)},
              **{op: 3 for op in (*range(0x6e, 0x73), *range(0x74, 0x79))},
              **{op: 1 for op in range(0x7b, 0x90)},
              **{op: 2 for op in range(0x90, 0xb0)},
              **{op: 1 for op in range(0xb0, 0xd0)},
              **{op: 2 for op in range(0xd0, 0xe3)},
              0xfa: 4, 0xfb: 4, 0xfc: 3, 0xfd: 3, 0xfe: 2, 0xff: 2}
    at = 0
    while at < len(units):
        opcode = units[at] & 255
        if opcode == 0 and units[at] != 0:
            require(at + 2 <= len(units), "Truncated DEX payload")
            kind, size = units[at], units[at + 1]
            if kind == 0x100:
                width = 4 + 2 * size
            elif kind == 0x200:
                width = 2 + 4 * size
            elif kind == 0x300:
                require(at + 4 <= len(units), "Truncated DEX array payload")
                require(size in (1, 2, 4, 8), "Invalid DEX array element width")
                elements = units[at + 2] | units[at + 3] << 16
                width = 4 + (size * elements + 1) // 2
            else:
                raise ValueError("Unknown DEX payload")
        else:
            width = widths.get(opcode)
            require(width is not None, f"Unsupported DEX opcode 0x{opcode:02x}")
        require(at + width <= len(units), "Truncated DEX instruction")
        yield at, opcode, width
        at += width


def registry_add_methods(mapping: str, plugin_type: str) -> set:
    current_original, current_residual = "", ""
    found = set()
    for line in mapping.splitlines():
        header = re.fullmatch(r"(\S+) -> (\S+):", line)
        if header:
            current_original, current_residual = header.groups()
            continue
        # R8 may move this method into a merged class with another original
        # owner; its qualified original signature remains in that class block.
        signature = re.fullmatch(r"\s+(?:\d+:\d+:)?void ((?:[\w.$]+\.)?add)\(" +
                                 re.escape(PLUGIN) + r"\)(?::\d+(?::\d+)?)? -> (\S+)", line)
        if signature and (signature[1] == REGISTRY + ".add" or
                          signature[1] == "add" and current_original == REGISTRY):
            found.add((descriptor(current_residual), signature[2], "(" + plugin_type + ")V"))
    require(bool(found), "R8 mapping is missing executable Flutter registry.add")
    return found


def audit(apk: Path, mapping: Path) -> dict:
    mapping_text = mapping.read_text(encoding="utf-8")
    names = dict(re.findall(r"^(\S+) -> (\S+):$", mapping_text, re.MULTILINE))
    require(all(name in names for name in (REGISTRANT, ENGINE, PLUGIN, *PLUGINS)),
            "R8 mapping is missing a Flutter registrant, engine, or required plugin")
    require(names[REGISTRANT] == REGISTRANT, "Flutter reflection entry class was renamed")
    classes = {}
    with zipfile.ZipFile(apk) as archive:
        for name in archive.namelist():
            if re.fullmatch(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex", name):
                dex = Dex(archive.read(name))
                for owner, methods in dex.classes.items():
                    require(owner not in classes, "Duplicate DEX class definition")
                    classes[owner] = (dex, methods)
    require(bool(classes), "APK contains no DEX class definitions")
    owner = descriptor(REGISTRANT)
    require(owner in classes, "Flutter reflection entry class is absent from APK")
    dex, methods = classes[owner]
    signature = "(" + descriptor(names[ENGINE]) + ")V"
    flags, code = methods.get(("registerWith", signature), (0, 0))
    require(flags & 9 == 9 and flags & 0x500 == 0,
            "Exact public static registerWith(FlutterEngine) entry is absent from APK")
    add_methods = registry_add_methods(mapping_text, descriptor(names[PLUGIN]))
    require(all(owner in classes and (name, proto) in classes[owner][1]
                for owner, name, proto in add_methods), "Mapped registry.add method is absent from APK")
    registrations = dex.registrations(code, add_methods)
    for plugin in PLUGINS:
        target = descriptor(names[plugin])
        require(target in classes, f"Required Flutter plugin is absent: {plugin}")
        require(target in registrations,
                f"Registrant does not allocate and register required plugin: {plugin}")
    fvp_methods = classes[descriptor(names[PLUGINS[0]])][1]
    for method, signature in (("nativeSetSurface", "(JJLandroid/view/Surface;IIZ)V"),
                              ("nativeSetSurfaceSize", "(JII)V")):
        flags, _ = fvp_methods.get((method, signature), (0, 0))
        require(flags & 0x108 == 0x108, f"FVP JNI entry is absent or renamed: {method}")
    return {"passed": True, "apk": str(apk.resolve()),
            "apkSha256": hashlib.sha256(apk.read_bytes()).hexdigest(),
            "mappingSha256": hashlib.sha256(mapping.read_bytes()).hexdigest(),
            "registrant": REGISTRANT, "plugins": list(PLUGINS),
            "registrationGraph": registrations,
            "limitation": "Static minified-APK contract; real-device playback is a separate check."}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--mapping", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        receipt = audit(args.apk, args.mapping)
    except (ValueError, KeyError, IndexError, OSError, struct.error, zipfile.BadZipFile) as error:
        parser.exit(1, f"Flutter release entry-point audit failed: {error}\n")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    print("Flutter release entry-point audit passed: exact registrant and four executable plugin registrations")


if __name__ == "__main__":
    main()
