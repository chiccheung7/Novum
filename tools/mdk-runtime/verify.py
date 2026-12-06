#!/usr/bin/env python3
"""Check isolated FFmpeg inputs, native exports, dependencies, and ELF layout.

This is a packaging/ABI check; it does not establish MDK playback compatibility.
The separate Android smoke executable exercises demuxing and software decoding.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import zipfile

COMMIT = "464fc8c2ed53648b9ede81555921e3995d32bbe5"
SOURCE_SHA = "a83944df2ba0758a6fa23e9a9fd1d7ed5fb8ca6771e164eef064f77cf1d2a0bb"
NDK_VERSION = "28.2.13676358"
MDK_SDK_VERSION = "0.40.1"
MDK_SDK_ARCHIVE_SHA = "80079993f308bcd0afb5b34421e9f4034dcefb6d901d0f31e23b8508d694630f"
# These are the unmodified libraries from the checksum-pinned Android SDK.
# The SDK is optional at verification time; its identity is never caller supplied.
MDK_SDK_LIBRARIES = {
    "armeabi-v7a/libmdk.so": "8ef4b4c346d62171201c5c23d98f3f8f24322f754598e863ebca8f6eb0a89d36",
    "armeabi-v7a/libffmpeg.so": "06aed29cf38a73e0223c9f5f096360c31b581245583378e0b36cfb0a8f7eaf94",
    "arm64-v8a/libmdk.so": "ffeb45982f60204a73bb1d683b8b389bc88a45553681eae8ad042cc3f796274a",
    "arm64-v8a/libffmpeg.so": "c8ecbe630dee514e54b515c9e68c6431b92a5998e0070778c4c9e051d5c267f6",
}
PUBLIC_API = re.compile(rb"(?:av|avio|avsubtitle|avutil|avcodec|avformat|avfilter|swr|sws|swresample|swscale)_[a-zA-Z0-9_]+")
RECIPE_FILES = ("build.sh", "prepare_merge.py", "smoke.c", "vendor/mklibffmpeg.sh", "vendor/libffmpegres.rc.in", "vendor/LICENSE.avbuild")


def require(value, message):
    if not value:
        raise ValueError(message)


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def reference_sdk():
    return {"version": MDK_SDK_VERSION, "archive_sha256": MDK_SDK_ARCHIVE_SHA,
        "libraries": dict(MDK_SDK_LIBRARIES)}


def verify_sdk(sdk):
    if sdk is not None:
        for name, expected in MDK_SDK_LIBRARIES.items():
            require(sha(sdk / "lib" / name) == expected, f"Unreviewed reference MDK SDK library: {name}")


def verify_cache(previous, recipes, work, abis, verification_sha):
    require(previous.get("recipe_sources") == recipes and previous.get("ndk") == NDK_VERSION and
        previous.get("source_archive_sha256") == SOURCE_SHA and previous.get("ffmpeg_commit") == COMMIT and
        previous.get("verification_tool_sha256") == verification_sha and previous.get("reference_sdk") == reference_sdk(),
        "Build/verification input fingerprint changed")
    require(previous.get("api") == 24 and previous.get("external_tls") is False and
        previous.get("license") == "LGPL-2.1-or-later", "Runtime policy changed")
    for abi in abis:
        record = previous["abis"][abi]
        out = work / "output" / abi
        for filename, key in (("lib/libffmpeg.so", "sha256"), ("config.h", "config_h_sha256"),
            ("config_components.h", "config_components_h_sha256"), ("config.mak", "config_mak_sha256"),
            ("mdk-ffmpeg-smoke", "smoke_sha256")):
            require(sha(out / filename) == record[key], f"Cached output changed: {abi}/{filename}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work", required=True, type=Path)
    parser.add_argument("--ndk", required=True, type=Path)
    parser.add_argument("--sdk", type=Path, help="Optional unmodified MDK SDK for diagnostic symbol comparison")
    parser.add_argument("--source-bundle", type=Path, help="Write the source archive, exact recipes and ABI configs to a standalone ZIP")
    parser.add_argument("--abis", nargs="+", choices=("armeabi-v7a", "arm64-v8a"), default=("armeabi-v7a", "arm64-v8a"))
    parser.add_argument("--cache-valid", action="store_true", help="Only accept prior outputs whose recipe/config/artifact hashes still match")
    args = parser.parse_args()
    toolchains = args.ndk / "toolchains/llvm/prebuilt"
    host = next((toolchains / name for name in ("windows-x86_64", "linux-x86_64", "darwin-x86_64") if (toolchains / name).exists()), None)
    require(host, "NDK host toolchain not found")
    suffix = ".exe" if host.name.startswith("windows") else ""
    readelf = host / "bin" / ("llvm-readelf" + suffix)
    nm = host / "bin" / ("llvm-nm" + suffix)
    def run(tool, *argv):
        return subprocess.check_output([str(tool), *map(str, argv)], text=True, encoding="utf-8")
    def exports(path):
        return {line.split()[-1].split("@")[0] for line in run(nm, "--dynamic", "--defined-only", path).splitlines() if line.strip()}

    require(f"Pkg.Revision = {NDK_VERSION}" in (args.ndk / "source.properties").read_text(), "NDK version mismatch")
    archive = args.work / f"ffmpeg-{COMMIT}.tar.gz"
    require(sha(archive) == SOURCE_SHA, "Source archive mismatch")
    here = Path(__file__).resolve().parent
    recipes = {name: sha(here / name) for name in RECIPE_FILES}
    verify_sdk(args.sdk)
    if args.cache_valid:
        previous_path = args.work / "runtime-verification.json"
        if not previous_path.exists() and len(args.abis) == 1:
            previous_path = args.work / f"runtime-verification-{args.abis[0]}.json"
        previous = json.loads(previous_path.read_text())
        verify_cache(previous, recipes, args.work, args.abis, sha(Path(__file__)))
        print("Verified runtime build cache: " + ", ".join(args.abis))
        return
    manifest = {"ffmpeg_commit": COMMIT, "source_archive_sha256": SOURCE_SHA,
        "ndk": NDK_VERSION, "api": 24, "external_tls": False,
        "license": "LGPL-2.1-or-later", "mdk_playback_validated": False,
        "recipe_sources": recipes, "verification_tool_sha256": sha(Path(__file__)),
        "reference_sdk": reference_sdk(), "abis": {}}
    for abi in args.abis:
        out = args.work / "output" / abi
        library = out / "lib/libffmpeg.so"
        config = (out / "config.h").read_text() + (out / "config_components.h").read_text()
        enabled = dict(re.findall(r"^#define (CONFIG_\w+) (\d+)$", config, re.M))
        for name in ("GPL", "VERSION3", "NONFREE", "OPENSSL", "GNUTLS", "MBEDTLS", "LIBTLS", "TLS_PROTOCOL", "HTTPS_PROTOCOL"):
            require(enabled.get("CONFIG_" + name, "0") == "0", f"Unexpected {name}: {abi}")
        for name in ("NETWORK", "HTTP_PROTOCOL", "TCP_PROTOCOL", "FILE_PROTOCOL", "CRYPTO_PROTOCOL", "HLS_DEMUXER", "H264_DECODER", "HEVC_DECODER", "AAC_DECODER", "DCA_DECODER", "TRUEHD_DECODER", "MEDIACODEC", "ZLIB", "PNG_DECODER", "PNG_ENCODER"):
            require(enabled.get("CONFIG_" + name) == "1", f"Missing {name}: {abi}")
        content = library.read_bytes()
        require(not re.search(rb"wolfSSL|wolfssl/|--enable-wolfssl|--enable-gpl|--enable-nonfree", content), f"Unexpected dependency strings: {abi}")
        dynamic = run(readelf, "--dynamic", library)
        require(re.search(r"\(SONAME\).*\[libffmpeg.so\]", dynamic), f"Wrong SONAME: {abi}")
        dependencies = re.findall(r"\(NEEDED\).*\[(.*?)\]", dynamic)
        require(set(dependencies) <= {"libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so", "libmediandk.so", "libz.so"}, f"Unexpected dependencies: {dependencies}")
        headers = run(readelf, "--program-headers", "--wide", library)
        aligns = [int(line.split()[-1], 16) for line in headers.splitlines() if line.strip().startswith("LOAD ")]
        require(aligns and min(aligns) >= 16384, f"Insufficient ELF LOAD alignment: {abi}")
        expected_machine = "ARM" if abi == "armeabi-v7a" else "AArch64"
        for binary in (library, out / "mdk-ffmpeg-smoke"):
            file_header = run(readelf, "--file-header", binary)
            require(re.search(r"Machine:\s+" + expected_machine + r"\s*$", file_header, re.M),
                f"Wrong ELF machine: {binary}")
        symbols = exports(library)
        require({"avutil_version", "avcodec_version", "avformat_version", "avcodec_configuration", "avformat_open_input", "avcodec_send_packet", "avcodec_receive_frame", "av_jni_set_java_vm"} <= symbols, f"Missing core API: {abi}")
        versions = run(readelf, "--version-info", library)
        require("LIBFFMPEG" in versions, f"Missing LIBFFMPEG symbol version: {abi}")
        (out / "exports.txt").write_text("\n".join(sorted(symbols)) + "\n", encoding="utf-8")
        record = {"path": str(library.resolve()), "sha256": sha(library), "bytes": len(content),
            "smoke_sha256": sha(out / "mdk-ffmpeg-smoke"), "zlib": True,
            "config_h_sha256": sha(out / "config.h"), "config_components_h_sha256": sha(out / "config_components.h"),
            "config_mak_sha256": sha(out / "config.mak"),
            "minimum_elf_load_alignment": min(aligns), "needed": dependencies, "exports": len(symbols)}
        if args.sdk:
            original = args.sdk / "lib" / abi / "libffmpeg.so"
            mdk = args.sdk / "lib" / abi / "libmdk.so"
            old = exports(original)
            lookup = {s.decode() for s in PUBLIC_API.findall(mdk.read_bytes())}
            present_lookups = lookup & old
            missing = sorted(present_lookups - symbols)
            record.update(reference_exports=len(old), missing_reference_exports=sorted(old - symbols),
                reference_present_lookup_candidates=len(present_lookups), missing_reference_lookup_candidates=missing)
            # The scan is diagnostic: strings may include optional/legacy APIs.
            # Keep the exact differences in the receipt for real MDK validation.
        manifest["abis"][abi] = record
    filename = "runtime-verification.json" if len(args.abis) == 2 else f"runtime-verification-{args.abis[0]}.json"
    path = args.work / filename
    path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    if args.source_bundle:
        files = {f"source/{archive.name}": archive}
        for name in ("README.md", "build.sh", "prepare_merge.py", "verify.py", "test_verify.py", "smoke.c", "vendor/mklibffmpeg.sh", "vendor/libffmpegres.rc.in", "vendor/LICENSE.avbuild"):
            files[f"tools/mdk-runtime/{name}"] = here / name
        for abi in manifest["abis"]:
            for name in ("config.h", "config_components.h", "config.mak", "COPYING.LGPLv2.1", "LICENSE.md", "exports.txt"):
                files[f"configuration/{abi}/{name}"] = args.work / "output" / abi / name
        files["runtime-verification.json"] = path
        args.source_bundle.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(args.source_bundle, "w", compression=zipfile.ZIP_DEFLATED) as bundle:
            for name, source in sorted(files.items()):
                info = zipfile.ZipInfo(name, (2026, 10, 25, 2, 23, 2))
                info.compress_type = zipfile.ZIP_STORED if name.endswith(".tar.gz") else zipfile.ZIP_DEFLATED
                info.external_attr = 0o100644 << 16
                bundle.writestr(info, source.read_bytes())
        print(json.dumps({"source_bundle": str(args.source_bundle), "sha256": sha(args.source_bundle)}))
    print(json.dumps({"verification": str(path), "abis": manifest["abis"]}, indent=2))


if __name__ == "__main__":
    main()
