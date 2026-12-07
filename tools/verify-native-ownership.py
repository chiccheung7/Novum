#!/usr/bin/env python3
"""Audit the Media3-only ARM native cohort and its explicit shared-library providers.

This checks native packaging, ELF alignment and C++ runtime/link contracts. Subtitle
rendering and playback performance still require separate device tests.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import struct
import sys
import subprocess
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parents[1]
NDK_VERSION = "28.2.13676358"
ASS_AAR = "1051212faf98ef956e06992b002d43cfdc81b6c60dcd32662e8d3ff52d584d65"
EXPECTED_LIBRARIES = {
    "libandroidx.graphics.path.so", "libass.so", "libasskt.so",
    "libc++_shared.so", "libdatastore_shared_counter.so", "libffmpegJNI.so",
}
RUNTIME_SYMBOL = re.compile(
    r"^(?:_ZNK?St|_ZSt|_Z(?:TV|TI|TS)St|_Z(?:nw|na|dl|da)|__cxa|__gxx|_Unwind)"
)
# These are supplied by Android libc, not by the C++ shared runtime.
LIBC_CXX = {"__cxa_atexit", "__cxa_finalize", "__cxa_thread_atexit_impl"}


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def read_archive(path: Path) -> dict[str, bytes]:
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)), f"Duplicate ZIP entries: {path}")
        return {name: archive.read(name) for name in names if name.endswith(".so")}


def load_alignments(data: bytes, abi: str) -> list[int]:
    require(data[:4] == b"\x7fELF" and data[5] == 1, "Expected little-endian ELF")
    is64 = data[4] == 2
    require(is64 == (abi == "arm64-v8a"), f"Wrong ELF class for {abi}")
    require(struct.unpack_from("<H", data, 18)[0] == (183 if is64 else 40), "Wrong ELF machine")
    phoff = struct.unpack_from("<Q" if is64 else "<I", data, 32 if is64 else 28)[0]
    phsize, phnum = struct.unpack_from("<HH", data, 54 if is64 else 42)
    result = []
    for index in range(phnum):
        at = phoff + index * phsize
        if struct.unpack_from("<I", data, at)[0] == 1:
            result.append(struct.unpack_from("<Q" if is64 else "<I", data, at + (48 if is64 else 28))[0])
    require(bool(result), "ELF has no LOAD segments")
    return result


def symbols(nm: Path, path: Path, defined: bool) -> set[str]:
    output = subprocess.check_output(
        [str(nm), "--dynamic", "--defined-only" if defined else "--undefined-only", str(path)],
        text=True, encoding="utf-8",
    )
    result = set()
    for line in output.splitlines():
        columns = line.split()
        if not columns:
            continue
        # Weak undefined references are optional and are not loader requirements.
        if not defined and columns[-2] != "U":
            continue
        result.add(columns[-1].split("@")[0])
    return result


def stripped_digest(strip: Path, destination: Path, data: bytes) -> str:
    destination.write_bytes(data)
    subprocess.run([str(strip), "--strip-unneeded", str(destination)], check=True, capture_output=True)
    return sha(destination.read_bytes())


def audit(args: argparse.Namespace) -> dict:
    suffix = ".exe" if sys.platform == "win32" else ""
    hosts = list((args.ndk / "toolchains/llvm/prebuilt").glob("*"))
    matches = [host for host in hosts if (host / f"bin/llvm-nm{suffix}").is_file()]
    require(len(matches) == 1, "Expected one native NDK toolchain host")
    toolchain = matches[0]
    bin_dir = toolchain / "bin"
    nm, strip = bin_dir / f"llvm-nm{suffix}", bin_dir / f"llvm-strip{suffix}"
    require(re.search(r"^Pkg.Revision\s*=\s*" + re.escape(NDK_VERSION) + r"$",
                      (args.ndk / "source.properties").read_text(), re.MULTILINE) is not None,
            "Use the pinned native-analysis NDK " + NDK_VERSION)
    require(nm.is_file() and strip.is_file(), "NDK llvm-nm / llvm-strip are required")
    require(sha(args.ass_aar.read_bytes()) == ASS_AAR, "Unreviewed ass-kt AAR")
    ass, ffmpeg = read_archive(args.ass_aar), read_archive(args.ffmpeg_aar)
    apk = read_archive(args.apk)
    prefix = f"lib/{args.abi}/"
    require(set(apk) == {prefix + name for name in EXPECTED_LIBRARIES},
            f"Unexpected APK native library/ABI inventory: {sorted(apk)}")

    # The unchanged, checksum-pinned ass-kt AAR is the sole provider of libass and libc++.
    providers = {
        "libass.so": (ass, "ass-kt 0.5.1 / libass 0.17.4"),
        "libasskt.so": (ass, "ass-kt 0.5.1 JNI"),
        "libc++_shared.so": (ass, "ass-kt 0.5.1 bundled C++ runtime"),
        "libffmpegJNI.so": (ffmpeg, "Media3 FFmpeg 1.11.1 extension"),
    }
    receipt = {"apk": str(args.apk.resolve()), "apkSha256": sha(args.apk.read_bytes()),
               "abi": args.abi, "libraries": {}}
    with tempfile.TemporaryDirectory(prefix="novum-native-audit-") as tmp:
        temp = Path(tmp)
        for name in sorted(EXPECTED_LIBRARIES):
            data = apk[prefix + name]
            alignments = load_alignments(data, args.abi)
            if args.abi == "arm64-v8a":
                require(min(alignments) >= 16384, f"{name}: insufficient ARM64 ELF page alignment")
            detail = {"sha256": sha(data), "loadAlignments": alignments}
            if name in providers:
                entries, owner = providers[name]
                reference = entries[f"jni/{args.abi}/{name}"]
                require(stripped_digest(strip, temp / "reference.so", reference)
                        == stripped_digest(strip, temp / "actual.so", data),
                        f"Wrong native provider: {name}")
                detail["provider"] = owner
            receipt["libraries"][name] = detail
            (temp / name).write_bytes(data)

        runtime = symbols(nm, temp / "libc++_shared.so", True)
        for name in sorted(EXPECTED_LIBRARIES - {"libc++_shared.so"}):
            required = {s for s in symbols(nm, temp / name, False) if RUNTIME_SYMBOL.match(s)} - LIBC_CXX
            missing = required - runtime
            require(not missing, f"{name}: C++ runtime symbols missing: {sorted(missing)}")
            receipt["libraries"][name]["runtimeSymbolsChecked"] = len(required)

        ass_exports = symbols(nm, temp / "libass.so", True)
        jni_ass = {s for s in symbols(nm, temp / "libasskt.so", False) if s.startswith("ass_")}
        require(bool(jni_ass), "Could not discover ass-kt libass link contract")
        require(jni_ass <= ass_exports, "libass.so does not provide all ass-kt JNI symbols")
        receipt["assCapi"] = {"jniRequired": sorted(jni_ass),
                              "limitation": "Symbol coverage; subtitle rendering is verified separately on device."}

    with zipfile.ZipFile(args.apk) as archive, args.apk.open("rb") as raw:
        for name in apk:
            info = archive.getinfo(name)
            require(info.compress_type == zipfile.ZIP_STORED, f"Compressed native library: {name}")
            raw.seek(info.header_offset + 26)
            filename_length, extra_length = struct.unpack("<HH", raw.read(4))
            data_offset = info.header_offset + 30 + filename_length + extra_length
            if args.abi == "arm64-v8a":
                require(data_offset % 16384 == 0, f"Unaligned native ZIP entry: {name}")
    receipt["passed"] = True
    return receipt


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--abi", choices=("armeabi-v7a", "arm64-v8a"), required=True)
    parser.add_argument("--ndk", type=Path, required=True)
    parser.add_argument("--ass-aar", type=Path, default=Path.home() / ".gradle/caches/modules-2/files-2.1/io.github.peerless2012/ass-kt/0.5.1/4f0e04046c1f218ac732fbe9912f6c75ad03924d/ass-kt-0.5.1.aar")
    parser.add_argument("--ffmpeg-aar", type=Path, default=ROOT / "app/libs/media3-ffmpeg-decoder.aar")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        receipt = audit(args)
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"Native ownership audit failed: {error}\n")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    print(f"Native ownership audit passed: {args.abi}; {len(EXPECTED_LIBRARIES)} libraries")


if __name__ == "__main__":
    main()