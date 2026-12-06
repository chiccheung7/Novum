#!/usr/bin/env python3
"""Audit the installed ARM native cohort and its explicit shared-library providers.

Requires the same NDK used to build FVP. This checks native packaging and link
contracts; real-device subtitle rendering and playback remain separate checks.
"""
from __future__ import annotations

import argparse
import hashlib
import importlib.util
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
    "libandroidx.graphics.path.so", "libapp.so", "libass.so", "libasskt.so",
    "libc++_shared.so", "libdartjni.so", "libdatastore_shared_counter.so",
    "libffmpeg.so", "libffmpegJNI.so", "libflutter.so", "libfvp.so", "libmdk.so",
}
RUNTIME_SYMBOL = re.compile(
    r"^(?:_ZNK?St|_ZSt|_Z(?:TV|TI|TS)St|_Z(?:nw|na|dl|da)|__cxa|__gxx|_Unwind)"
)
# These are supplied by Android libc, not by the C++ shared runtime.
LIBC_CXX = {"__cxa_atexit", "__cxa_finalize", "__cxa_thread_atexit_impl"}

# All public ass_* exports of the libass bundled in pinned MDK SDK 0.40.1.
# That duplicate is excluded during FVP construction; retain its C API contract.
MDK_LIBASS_API = set("""
ass_add_font ass_alloc_event ass_alloc_style ass_clear_fonts ass_configure_prune
ass_flush_events ass_fonts_update ass_free ass_free_event ass_free_style
ass_free_track ass_get_available_font_providers ass_library_done ass_library_init
ass_library_version ass_malloc ass_new_track ass_process_chunk ass_process_codec_private
ass_process_data ass_process_force_style ass_prune_events ass_read_file ass_read_memory
ass_read_styles ass_render_frame ass_renderer_done ass_renderer_init ass_set_aspect_ratio
ass_set_cache_limits ass_set_check_readorder ass_set_extract_fonts ass_set_font_scale
ass_set_fonts ass_set_fonts_dir ass_set_frame_size ass_set_hinting ass_set_line_position
ass_set_line_spacing ass_set_margins ass_set_message_cb ass_set_pixel_aspect
ass_set_selective_style_override ass_set_selective_style_override_enabled ass_set_shaper
ass_set_storage_size ass_set_style_overrides ass_set_use_margins ass_step_sub ass_track_set_feature
""".split())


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


def native_cohort(entries: dict[str, bytes]) -> str:
    inventory = "".join(f"{name}={sha(data)}\n" for name, data in sorted(entries.items())
                        if name.rsplit("/", 1)[-1] in {"libmdk.so", "libffmpeg.so"})
    return sha(inventory.encode())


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
            "Use the pinned FVP NDK " + NDK_VERSION)
    require(nm.is_file() and strip.is_file(), "NDK llvm-nm / llvm-strip are required")
    require(sha(args.ass_aar.read_bytes()) == ASS_AAR, "Unreviewed ass-kt AAR")
    ass, fvp = read_archive(args.ass_aar), read_archive(args.fvp_aar)
    spec = importlib.util.spec_from_file_location("novum_runtime_packaging", ROOT / "tools/mdk-runtime/package-fvp.py")
    packaging = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(packaging)
    runtime_receipt = packaging.validate_packaged(packaging.read_entries(args.fvp_aar))
    require(not any(name.endswith("/libass.so") for name in fvp), "Rebuild FVP without its duplicate libass")
    module, dart_jni, ffmpeg = map(read_archive, (args.module_aar, args.dart_jni_aar, args.ffmpeg_aar))
    apk = read_archive(args.apk)
    prefix = f"lib/{args.abi}/"
    require(set(apk) == {prefix + name for name in EXPECTED_LIBRARIES}, "Unexpected APK native library/ABI inventory")

    # These provider choices match the checksum-guarded Gradle transforms.
    providers = {
        "libass.so": (ass, "ass-kt 0.5.1 / libass 0.17.4"),
        "libasskt.so": (ass, "ass-kt 0.5.1 JNI"),
        "libc++_shared.so": (fvp, "FVP / NDK 28.2.13676358"),
        "libfvp.so": (fvp, "FVP 0.40.0"),
        "libmdk.so": (fvp, "MDK 0.40.1"),
        "libffmpeg.so": (fvp, "Novum LGPL FFmpeg 464fc8c / MDK runtime"),
        "libdartjni.so": (dart_jni, "Flutter JNI plugin"),
        "libapp.so": (module, "Novum Flutter module"),
        "libffmpegJNI.so": (ffmpeg, "Novum Media3 FFmpeg extension"),
    }
    receipt = {"apk": str(args.apk.resolve()), "apkSha256": sha(args.apk.read_bytes()),
               "abi": args.abi, "mdkRedistributedCohortSha256": native_cohort(fvp),
               "mdkUnchangedSdkCohortSha256": packaging.UNCHANGED_COHORT,
               "mdkFfmpegRuntime": runtime_receipt, "libraries": {}}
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
                        == stripped_digest(strip, temp / "actual.so", data), f"Wrong native provider: {name}")
                detail["provider"] = owner
            receipt["libraries"][name] = detail
            (temp / name).write_bytes(data)

        triple = "aarch64-linux-android" if args.abi == "arm64-v8a" else "arm-linux-androideabi"
        ndk_runtime = toolchain / f"sysroot/usr/lib/{triple}/libc++_shared.so"
        require(stripped_digest(strip, temp / "ndk-runtime.so", ndk_runtime.read_bytes())
                == stripped_digest(strip, temp / "fvp-runtime.so", fvp[f"jni/{args.abi}/libc++_shared.so"]),
                "FVP runtime does not originate from the pinned NDK")
        receipt["ndk"] = {"version": NDK_VERSION, "runtimeSha256": sha(ndk_runtime.read_bytes())}
        runtime = symbols(nm, temp / "libc++_shared.so", True)
        for name in sorted(EXPECTED_LIBRARIES - {"libc++_shared.so"}):
            required = {s for s in symbols(nm, temp / name, False) if RUNTIME_SYMBOL.match(s)} - LIBC_CXX
            missing = required - runtime
            require(not missing, f"{name}: C++ runtime symbols missing: {sorted(missing)}")
            receipt["libraries"][name]["runtimeSymbolsChecked"] = len(required)

        ass_exports = symbols(nm, temp / "libass.so", True)
        jni_ass = {s for s in symbols(nm, temp / "libasskt.so", False) if s.startswith("ass_")}
        mdk_ass = {s.decode() for s in re.findall(rb"symbol not found: (ass_[A-Za-z0-9_]+)", apk[prefix + "libmdk.so"])}
        mdk_ass_api = MDK_LIBASS_API
        require(bool(jni_ass) and bool(mdk_ass), "Could not discover ASS link contracts")
        require(bool(mdk_ass_api), "Could not discover MDK's original libass API")
        require((jni_ass | mdk_ass | mdk_ass_api) <= ass_exports, "Shared libass does not cover the JNI/MDK C API")
        receipt["assCapi"] = {"jni": sorted(jni_ass), "mdk": sorted(mdk_ass),
                              "mdkOriginalLibraryApi": sorted(mdk_ass_api),
                              "limitation": "Symbol coverage; subtitle rendering must also be verified on device."}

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
    repo = ROOT / "mdk-flutter/build/host/outputs/repo"
    parser.add_argument("--fvp-aar", type=Path, default=repo / "com/mediadevkit/fvp/fvp_release/1.0/fvp_release-1.0.aar")
    parser.add_argument("--module-aar", type=Path, default=repo / "com/novum/tv/novum_mdk_flutter/flutter_release/1.0/flutter_release-1.0.aar")
    parser.add_argument("--dart-jni-aar", type=Path, default=repo / "com/github/dart_lang/jni/jni_release/1.0/jni_release-1.0.aar")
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
