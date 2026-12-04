#!/usr/bin/env python3
"""Build the pinned, private dav1d static dependency for the FFmpeg extension.

Only Python's standard library is needed. Meson is hash-pinned and unpacked into
the ignored native cache; no pip install or global Python changes are performed.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import time
import urllib.request
import zipfile

DAV1D_VERSION = "1.5.5"
DAV1D_SHA256 = "ca96b1d0ba3f01f55de7231d775892b64994ba061aaeeaaa4f662a390b3abf9e"
MESON_VERSION = "1.12.1"
MESON_SHA256 = "930bc7542cbd9f57009e182fd014eba48cf1a0180a7b9006d2d32d8f168d8b02"
MESON_URL = "https://files.pythonhosted.org/packages/57/99/36cd25f9598eef70db97577440a70a360af505f6f01c2338a18d1556079c/meson-1.12.1-py3-none-any.whl"
MACHINES = {
    "armeabi-v7a": ("arm", "armv7a", "armv7a-linux-androideabi", ["-march=armv7-a", "-mfloat-abi=softfp"]),
    "arm64-v8a": ("aarch64", "aarch64", "aarch64-linux-android", []),
    "x86_64": ("x86_64", "x86_64", "x86_64-linux-android", []),
    "x86": ("x86", "i686", "i686-linux-android", ["-mstackrealign"]),
}


def sha(path):
    h = hashlib.sha256()
    with open(path, "rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


def download(url, path, digest):
    if path.is_file() and sha(path) == digest:
        return
    temporary = path.with_suffix(path.suffix + ".part")
    for attempt in range(3):
        try:
            with urllib.request.urlopen(url, timeout=120) as response, temporary.open("wb") as stream:
                shutil.copyfileobj(response, stream)
            if sha(temporary) != digest:
                raise RuntimeError("Source checksum mismatch: " + path.name)
            temporary.replace(path)
            return
        except Exception:
            temporary.unlink(missing_ok=True)
            if attempt == 2:
                raise
            time.sleep(attempt + 1)


def reset_directory(path, allowed_parent):
    # Keep all generated-directory cleanup inside the dedicated native cache.
    if not path.resolve().is_relative_to(allowed_parent.resolve()) or path.resolve() == allowed_parent.resolve():
        raise RuntimeError("Refusing cleanup outside native cache: " + str(path))
    if path.exists():
        shutil.rmtree(path)
    path.mkdir(parents=True)


def meson_string(value):
    return "'" + str(value).replace("\\", "/").replace("'", "\\'") + "'"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--ndk", type=Path, required=True)
    parser.add_argument("--host", required=True)
    parser.add_argument("--api", type=int, required=True)
    parser.add_argument("--abis", nargs="+", required=True, choices=MACHINES)
    parser.add_argument("--jobs", type=int, default=8)
    args = parser.parse_args()
    if sys.version_info < (3, 10):
        parser.error("Python 3.10+ is required by the pinned Meson version")
    if args.api != 24:
        parser.error("Build for Android API 24, matching this extension's minSdk")
    root = args.root.resolve()
    cache = root / ".gradle/novum-native"
    cache.mkdir(parents=True, exist_ok=True)
    archive = cache / ("dav1d-" + DAV1D_VERSION + ".tar.xz")
    download("https://download.videolan.org/pub/videolan/dav1d/" + DAV1D_VERSION + "/" + archive.name, archive, DAV1D_SHA256)
    wheel = cache / ("meson-" + MESON_VERSION + "-py3-none-any.whl")
    download(MESON_URL, wheel, MESON_SHA256)
    meson = cache / ("meson-" + MESON_VERSION)
    if not (meson / "mesonbuild/mesonmain.py").is_file():
        reset_directory(meson, cache)
        with zipfile.ZipFile(wheel) as source:
            for info in source.infolist():
                if not (meson / info.filename).resolve().is_relative_to(meson.resolve()):
                    raise RuntimeError("Unsafe Meson archive path")
            source.extractall(meson)
    source_root = cache / ("dav1d-source-" + DAV1D_VERSION)
    source_stamp = source_root / ".novum-source-sha256"
    if not source_stamp.is_file() or source_stamp.read_text().strip() != DAV1D_SHA256:
        reset_directory(source_root, cache)
        with tarfile.open(archive) as source:
            for member in source.getmembers():
                if not (source_root / member.name).resolve().is_relative_to(source_root.resolve()) or not (member.isfile() or member.isdir()):
                    raise RuntimeError("Unsafe dav1d archive member")
            # All members were checked above; avoid requiring Python 3.12's filter API.
            source.extractall(source_root)
        source_stamp.write_text(DAV1D_SHA256 + "\n")
    source_dir = source_root / ("dav1d-" + DAV1D_VERSION)
    ndk = args.ndk.resolve()
    toolchain = ndk / "toolchains/llvm/prebuilt" / args.host / "bin"
    suffix = ".exe" if args.host.startswith("windows") else ""
    compiler = toolchain / ("clang" + suffix)
    if not compiler.is_file():
        raise RuntimeError("Missing NDK compiler: " + str(compiler))
    ninja = shutil.which("ninja")
    if not ninja:
        ninja = str(ndk.parent.parent / "cmake/3.22.1/bin" / ("ninja" + suffix))
    if not Path(ninja).is_file():
        raise RuntimeError("Ninja is required (SDK CMake 3.22.1 includes it)")
    env = os.environ.copy()
    env["PYTHONPATH"] = str(meson)
    env["NINJA"] = ninja
    env.pop("CC", None)
    env.pop("CFLAGS", None)
    env.pop("LDFLAGS", None)
    env.pop("PKG_CONFIG_PATH", None)
    env["PKG_CONFIG_LIBDIR"] = str(cache / "empty-pkg-config")
    meson_command = [sys.executable, "-m", "mesonbuild.mesonmain"]
    output_root = root / "ffmpeg-decoder/decoder/src/main/jni" / ("dav1d-" + DAV1D_VERSION) / "android-libs"
    for abi in args.abis:
        family, cpu, target, flags = MACHINES[abi]
        install = output_root / abi
        build = cache / "dav1d-build" / abi
        build.parent.mkdir(parents=True, exist_ok=True)
        install.mkdir(parents=True, exist_ok=True)
        cross_text = "\n".join([
            "[binaries]",
            "c = [" + meson_string(compiler) + ", " + meson_string("--target=" + target + str(args.api)) + "]",
            "ar = " + meson_string(toolchain / ("llvm-ar" + suffix)),
            "strip = " + meson_string(toolchain / ("llvm-strip" + suffix)),
            "[properties]", "needs_exe_wrapper = true", "[host_machine]", "system = 'android'",
            "cpu_family = " + meson_string(family), "cpu = " + meson_string(cpu), "endian = 'little'",
            "[built-in options]", "c_args = [" + ", ".join(meson_string(x) for x in ["-fPIC"] + flags) + "]", "",
        ])
        # The target is Android (POSIX), even when Meson itself runs on Windows.
        # Stage via DESTDIR; a Windows drive prefix is not an Android absolute path.
        options = ["--prefix=/", "--libdir=lib", "--buildtype=release", "--default-library=static",
                   "--wrap-mode=nofallback", "-Db_staticpic=true", "-Dbitdepths=8,16",
                   "-Denable_asm=" + ("true" if family in ("arm", "aarch64") else "false"),
                   "-Denable_tools=false", "-Denable_tests=false", "-Denable_examples=false", "-Denable_docs=false"]
        inputs = {"dav1d": DAV1D_VERSION, "source_sha256": DAV1D_SHA256, "meson": MESON_VERSION,
                  "meson_sha256": MESON_SHA256, "script_sha256": sha(__file__), "abi": abi, "api": args.api,
                  "ndk": (ndk / "source.properties").read_text(), "compiler_sha256": sha(compiler),
                  "cross_file": cross_text, "options": options, "install_root": install.as_posix()}
        fingerprint = hashlib.sha256(json.dumps(inputs, sort_keys=True).encode()).hexdigest()
        manifest = install / ".novum-build-manifest.json"
        stamp = install / ".novum-build-fingerprint"
        if manifest.is_file() and stamp.is_file() and stamp.read_text().strip() == fingerprint:
            recorded = json.loads(manifest.read_text())
            if recorded.get("artifacts") and all((install / p).is_file() and sha(install / p) == digest for p, digest in recorded["artifacts"].items()):
                print("Verified dav1d cache: " + abi + " (" + fingerprint + ")", flush=True)
                continue
        reset_directory(build, cache)
        cross = build / "android-cross.ini"
        cross.write_text(cross_text, encoding="utf-8")
        print("Building dav1d " + DAV1D_VERSION + " " + abi + " (" + fingerprint + ")", flush=True)
        subprocess.run(meson_command + ["setup", str(build), str(source_dir), "--cross-file=" + str(cross)] + options, env=env, check=True)
        subprocess.run(meson_command + ["compile", "-C", str(build), "-j", str(max(1, args.jobs))], env=env, check=True)
        subprocess.run(meson_command + ["install", "-C", str(build), "--no-rebuild", "--destdir=" + str(install)], env=env, check=True)
        # This .pc is consumed only by the host-side cross compiler, not installed on Android.
        pc = install / "lib/pkgconfig/dav1d.pc"
        pc.write_text(pc.read_text(encoding="utf-8").replace("prefix=/\n", "prefix=" + install.as_posix() + "\n"), encoding="utf-8")
        artifacts = [install / "lib/libdav1d.a", install / "lib/pkgconfig/dav1d.pc"] + sorted((install / "include/dav1d").glob("*.h"))
        if len(artifacts) < 5 or not all(p.is_file() and p.stat().st_size for p in artifacts):
            raise RuntimeError("Incomplete dav1d install for " + abi)
        manifest.write_text(json.dumps({"inputs": inputs, "fingerprint": fingerprint,
            "artifacts": {p.relative_to(install).as_posix(): sha(p) for p in artifacts}}, indent=2) + "\n", encoding="utf-8")
        stamp.write_text(fingerprint + "\n", encoding="ascii")


if __name__ == "__main__":
    main()
