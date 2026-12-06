#!/usr/bin/env python3
"""Replace the two production FVP FFmpeg libraries and refresh local Maven metadata.

The SDK cache is never modified. Untouched SDK libraries remain checksum-pinned;
the replacement's source/configuration receipt travels inside the generated AAR.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import tempfile
import zipfile

ABIS = ("armeabi-v7a", "arm64-v8a")
ALL_ABIS = (*ABIS, "x86", "x86_64")
FFMPEG_COMMIT = "464fc8c2ed53648b9ede81555921e3995d32bbe5"
SOURCE_SHA = "a83944df2ba0758a6fa23e9a9fd1d7ed5fb8ca6771e164eef064f77cf1d2a0bb"
ORIGINAL_COHORT = "d0e0bdb912f8da5bb3826c4d3c20554e685ff47e82cd2d93a99a84517513f014"
UNCHANGED_COHORT = "b69d1ab9b681f3c83b552e253dc569cc29bb5e8e568f2db3bfee8a6e1dd34f2c"
ORIGINAL_ARM = {
    "armeabi-v7a": "06aed29cf38a73e0223c9f5f096360c31b581245583378e0b36cfb0a8f7eaf94",
    "arm64-v8a": "c8ecbe630dee514e54b515c9e68c6431b92a5998e0070778c4c9e051d5c267f6",
}
PREFIX = "META-INF/novum/mdk-runtime/"
RECEIPT = "META-INF/novum/mdk-runtime.json"
HASHES = ("md5", "sha1", "sha256", "sha512")
CONFIG_FILES = ("config.h", "config_components.h", "config.mak", "COPYING.LGPLv2.1", "LICENSE.md", "exports.txt")
RECIPE_ROOT = Path(__file__).resolve().parent
RECIPE_FILES = ("build.sh", "prepare_merge.py", "smoke.c", "vendor/mklibffmpeg.sh", "vendor/libffmpegres.rc.in", "vendor/LICENSE.avbuild")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(data, algorithm="sha256"):
    return hashlib.new(algorithm, data).hexdigest()


def json_bytes(value):
    return (json.dumps(value, indent=2, sort_keys=True) + "\n").encode()


def validate_recipes(receipt):
    current = {name: digest((RECIPE_ROOT / name).read_bytes()) for name in RECIPE_FILES}
    require(receipt.get("recipe_sources") == current, "Runtime build recipe changed; rebuild and verify both ARM runtimes")


def inventory(entries, production_replacements=False):
    rows = "".join(f"{name}={digest(data)}\n" for name, data in sorted(entries.items())
                   if name.rsplit("/", 1)[-1] in {"libmdk.so", "libffmpeg.so"}
                   and not (production_replacements and name in {f"jni/{abi}/libffmpeg.so" for abi in ABIS}))
    return digest(rows.encode())


def validate_config(entries, abi):
    text = b"\n".join(entries[PREFIX + abi + "/" + name] for name in CONFIG_FILES[:2]).decode()
    flags = dict(re.findall(r"^#define (CONFIG_\w+) (\d+)$", text, re.M))
    for name in ("GPL", "VERSION3", "NONFREE", "OPENSSL", "GNUTLS", "MBEDTLS", "LIBTLS", "TLS_PROTOCOL", "HTTPS_PROTOCOL"):
        require(flags.get("CONFIG_" + name) == "0", f"Unexpected/missing disabled configuration {name}: {abi}")
    for name in ("NETWORK", "HTTP_PROTOCOL", "TCP_PROTOCOL", "FILE_PROTOCOL", "CRYPTO_PROTOCOL", "HLS_DEMUXER", "H264_DECODER", "HEVC_DECODER", "AAC_DECODER", "DCA_DECODER", "TRUEHD_DECODER", "MEDIACODEC", "ZLIB", "PNG_DECODER", "PNG_ENCODER"):
        require(flags.get("CONFIG_" + name) == "1", f"Missing configuration {name}: {abi}")


def validate_packaged(entries):
    """Validate an embedded receipt without trusting local paths or host-specific hashes."""
    native = {name for name in entries if name.endswith(".so")}
    expected = {f"jni/{abi}/{name}" for abi in ALL_ABIS
                for name in ("libc++_shared.so", "libffmpeg.so", "libfvp.so", "libmdk.so")}
    require(native == expected, "Unexpected FVP native inventory, including duplicate ASS")
    require(inventory(entries, True) == UNCHANGED_COHORT, "Unexpected unchanged SDK library cohort")
    require(RECEIPT in entries, "FVP still contains the upstream ARM FFmpeg runtime; run package-fvp.py")
    receipt = json.loads(entries[RECEIPT])
    require(receipt.get("schema") == 1, "Unsupported embedded runtime receipt")
    require(receipt.get("ffmpeg_commit") == FFMPEG_COMMIT and receipt.get("source_archive_sha256") == SOURCE_SHA,
            "Unexpected FFmpeg source")
    require(receipt.get("ndk") == "28.2.13676358" and receipt.get("api") == 24, "Unexpected runtime toolchain")
    require(receipt.get("license") == "LGPL-2.1-or-later" and receipt.get("external_tls") is False,
            "Unexpected runtime license/TLS policy")
    validate_recipes(receipt)
    require(set(receipt.get("abis", {})) == set(ABIS), "Unexpected runtime receipt ABIs")
    for abi in ABIS:
        record = receipt["abis"][abi]
        library = entries[f"jni/{abi}/libffmpeg.so"]
        require(digest(library) == record.get("sha256") and len(library) == record.get("bytes"), f"Replacement mismatch: {abi}")
        require(digest(library) != ORIGINAL_ARM[abi], f"Upstream ARM runtime retained: {abi}")
        require(not re.search(rb"wolfSSL|wolfssl/|--enable-wolfssl|--enable-gpl|--enable-nonfree", library), f"Unexpected dependency: {abi}")
        for name in CONFIG_FILES:
            key = PREFIX + abi + "/" + name
            require(key in entries and digest(entries[key]) == record.get("files", {}).get(name), f"Configuration receipt mismatch: {abi}/{name}")
        validate_config(entries, abi)
    return receipt


def read_entries(archive):
    with zipfile.ZipFile(archive) as source:
        require(len(source.namelist()) == len(set(source.namelist())), "Duplicate AAR entries")
        return {info.filename: source.read(info) for info in source.infolist()}


def prepare_runtime(work):
    source = json.loads((work / "runtime-verification.json").read_text())
    validate_recipes(source)
    receipt = {key: source[key] for key in ("ffmpeg_commit", "source_archive_sha256", "ndk", "api", "external_tls", "license", "recipe_sources")}
    receipt.update(schema=1, mdk_playback_validated=False, abis={})
    additions = {}
    for abi in ABIS:
        output = work / "output" / abi
        data = (output / "lib/libffmpeg.so").read_bytes()
        verified = source["abis"][abi]
        require(digest(data) == verified["sha256"] and len(data) == verified["bytes"], f"Verified runtime changed: {abi}")
        record = {key: verified[key] for key in ("sha256", "bytes", "config_h_sha256", "config_components_h_sha256", "config_mak_sha256", "minimum_elf_load_alignment", "needed", "exports")}
        record["files"] = {}
        for name in CONFIG_FILES:
            content = (output / name).read_bytes()
            additions[PREFIX + abi + "/" + name] = content
            record["files"][name] = digest(content)
        for name, key in (("config.h", "config_h_sha256"), ("config_components.h", "config_components_h_sha256"), ("config.mak", "config_mak_sha256")):
            require(record["files"][name] == record[key], f"Verified configuration changed: {abi}/{name}")
        receipt["abis"][abi] = record
        additions[f"jni/{abi}/libffmpeg.so"] = data
    additions[RECEIPT] = json_bytes(receipt)
    return additions


def updated_module(content, filename, artifact):
    module = json.loads(content)
    count = 0
    for variant in module.get("variants", []):
        for record in variant.get("files", []):
            if record.get("name") == filename and record.get("url") == filename:
                record.update(size=len(artifact), **{algorithm: digest(artifact, algorithm) for algorithm in HASHES})
                count += 1
    require(count >= 2, "FVP Maven module must publish API and runtime AAR variants")
    # Gradle reads this header before other fields; sorted JSON puts "component"
    # first and is rejected even though its values/checksums are otherwise valid.
    # Reorder explicitly so an already affected local module can also be repaired.
    require(isinstance(module.get("formatVersion"), str), "Missing/invalid Maven module formatVersion")
    module = {"formatVersion": module.pop("formatVersion"), **module}
    return (json.dumps(module, indent=2) + "\n").encode()


def refresh_checksums(path):
    content = path.read_bytes()
    for algorithm in HASHES:
        path.with_name(path.name + "." + algorithm).write_text(digest(content, algorithm), encoding="ascii")


def package(archive, work):
    entries = read_entries(archive)
    if RECEIPT in entries:
        validate_packaged(entries)
    else:
        require(inventory(entries) == ORIGINAL_COHORT, "Unreviewed original SDK input; no AAR changed")
    additions = prepare_runtime(work)
    # Configurations from a previous replacement are removed before the new receipt is added.
    changed = {name: data for name, data in entries.items() if not name.startswith(PREFIX) and name != RECEIPT}
    changed.update(additions)
    receipt = validate_packaged(changed)
    module = archive.with_suffix(".module")
    require(module.is_file(), "FVP Maven module metadata is missing")
    with tempfile.TemporaryDirectory(prefix="novum-fvp-", dir=archive.parent) as temporary:
        output = Path(temporary) / archive.name
        with zipfile.ZipFile(archive) as original, zipfile.ZipFile(output, "w") as target:
            metadata = {info.filename: info for info in original.infolist()}
            for name, content in changed.items():
                info = metadata.get(name)
                if info is None:
                    info = zipfile.ZipInfo(name, (2026, 10, 25, 2, 23, 2))
                    info.compress_type = zipfile.ZIP_DEFLATED
                    info.external_attr = 0o100644 << 16
                target.writestr(info, content)
        artifact = output.read_bytes()
        metadata = updated_module(module.read_bytes(), archive.name, artifact)
        output.replace(archive)
        module.write_bytes(metadata)
    refresh_checksums(archive)
    refresh_checksums(module)
    return dict(aar=str(archive), sha256=digest(archive.read_bytes()), runtime=receipt)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fvp-aar", required=True, type=Path)
    parser.add_argument("--runtime-work", required=True, type=Path)
    args = parser.parse_args()
    print(json.dumps(package(args.fvp_aar, args.runtime_work), indent=2))


if __name__ == "__main__":
    main()
