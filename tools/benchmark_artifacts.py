#!/usr/bin/env python3
"""Prepare and verify local benchmark artifacts. Device access requires restore-formal.

No credentials, APKs, traces, device addresses or test results belong in Git.
Signing passwords are read by apksigner from environment variables.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile

METHODS = (
    "coldStartupTiming", "dpadScrollFrameTiming", "resumeRowColdImageScroll",
    "resumeRowFirstScroll", "detailReturnFrameTiming",
)
PACKAGE = "com.novum.tv"


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def sha256(path):
    with Path(path).open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def run(*command, **kwargs):
    return subprocess.run(list(map(str, command)), check=True, capture_output=True,
                          text=True, timeout=180, **kwargs).stdout


def write_report(path, report):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def signature_entry(name):
    return name.startswith("META-INF/") and (
        name == "META-INF/MANIFEST.MF" or name.upper().endswith((".SF", ".RSA", ".DSA", ".EC"))
    )


def apk_entries(apk):
    names = apk.namelist()
    require(len(names) == len(set(names)), "APK contains duplicate ZIP entries")
    require(apk.testzip() is None, "APK failed ZIP integrity validation")
    require("AndroidManifest.xml" in names, "APK manifest is missing")
    return {n for n in names if not signature_entry(n)}


def compare_payload(formal, profileable):
    with zipfile.ZipFile(formal) as original, zipfile.ZipFile(profileable) as measured:
        expected = apk_entries(original) - {"AndroidManifest.xml"}
        actual = apk_entries(measured) - {"AndroidManifest.xml"}
        require(expected == actual, "APK payload file lists differ")
        changed = [n for n in sorted(expected) if original.read(n) != measured.read(n)]
        require(not changed, "APK payload changed: " + ", ".join(changed))
        require(any(n.endswith(".dex") for n in expected), "APK has no DEX payload")
        return {n: hashlib.sha256(original.read(n)).hexdigest() for n in sorted(expected)}


def normalize_manifest(text):
    return re.sub(r" \(line=\d+\)", "", text).strip()


def verify_manifest(formal, profileable):
    """Compare aapt2 xmltree output, accepting exactly one shell=true child."""
    require(not re.search(r"^\s*E: profileable(?:\s|$)", formal, re.M), "Formal APK is profileable")
    lines = profileable.splitlines()
    indices = [i for i, line in enumerate(lines) if re.match(r"^\s*E: profileable(?:\s|$)", line)]
    require(len(indices) == 1, "Expected exactly one profileable declaration")
    i = indices[0]
    require(i + 1 < len(lines), "Missing profileable shell attribute")
    indent = len(lines[i]) - len(lines[i].lstrip())
    attribute = lines[i + 1]
    require(len(attribute) - len(attribute.lstrip()) == indent + 2, "Unexpected profileable structure")
    require(re.fullmatch(r"\s*A: http://schemas.android.com/apk/res/android:shell\(0x[0-9a-f]+\)=true", attribute),
            "profileable must contain android:shell=true")
    filtered = "\n".join(lines[:i] + lines[i + 2:])
    require(normalize_manifest(formal) == normalize_manifest(filtered), "Manifest differs beyond profileable")


def manifest(aapt2, apk):
    return run(aapt2, "dump", "xmltree", "--file", "AndroidManifest.xml", apk)


def apk_identity(aapt2, apk):
    badging = run(aapt2, "dump", "badging", apk)
    match = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']*)'", badging, re.M)
    require(match is not None, "Cannot read APK identity")
    require("application-debuggable" not in badging, "Target APK is debuggable")
    package, code, version = match.groups()
    require(package == PACKAGE, "Unexpected application package")
    return dict(packageName=package, versionCode=int(code), versionName=version)


def certificate(apksigner, apk):
    result = run(apksigner, "verify", "--verbose", "--print-certs", apk)
    digests = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", result, re.M)
    require(len(digests) == 1, "Expected one APK signing certificate")
    return digests[0]


def verify_target(formal, profileable, aapt2, apksigner):
    identity = apk_identity(aapt2, formal)
    require(identity == apk_identity(aapt2, profileable), "APK versions differ")
    verify_manifest(manifest(aapt2, formal), manifest(aapt2, profileable))
    cert = certificate(apksigner, formal)
    require(cert == certificate(apksigner, profileable), "Signing certificates differ")
    payload = compare_payload(formal, profileable)
    return dict(**identity, formalSha256=sha256(formal), targetSha256=sha256(profileable),
                signingCertificateSha256=cert, onlyManifestDifference="profileable android:shell=true",
                identicalPayloadFiles=len(payload), payloadSha256=payload)


def prepare_target(args):
    formal, template, output = map(Path, (args.formal, args.template, args.output))
    require(output.resolve() not in {formal.resolve(), template.resolve()}, "Output would overwrite an input APK")
    require(apk_identity(args.aapt2, formal) == apk_identity(args.aapt2, template), "Template version differs")
    verify_manifest(manifest(args.aapt2, formal), manifest(args.aapt2, template))
    require(bool(os.environ.get(args.store_password_env)), "Keystore password environment variable is empty")
    require(bool(os.environ.get(args.key_password_env)), "Key password environment variable is empty")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as directory:
        raw, aligned, signed = (Path(directory) / n for n in ("raw.apk", "aligned.apk", "signed.apk"))
        with zipfile.ZipFile(formal) as source, zipfile.ZipFile(template) as benchmark, zipfile.ZipFile(raw, "w") as target:
            apk_entries(source)
            apk_entries(benchmark)
            for info in source.infolist():
                if not signature_entry(info.filename):
                    data = benchmark.read(info.filename) if info.filename == "AndroidManifest.xml" else source.read(info.filename)
                    target.writestr(info, data)
        run(args.zipalign, "-f", "-P", "16", "4", raw, aligned)
        run(args.apksigner, "sign", "--ks", args.keystore, "--ks-key-alias", args.key_alias,
            "--ks-pass", "env:" + args.store_password_env, "--key-pass", "env:" + args.key_password_env,
            "--v4-signing-enabled", "false", "--out", signed, aligned)
        run(args.zipalign, "-c", "-P", "16", "4", signed)
        report = verify_target(formal, signed, args.aapt2, args.apksigner)
        signed.replace(output)
    return report


def finite_number(value):
    return isinstance(value, (float, int)) and not isinstance(value, bool) and math.isfinite(value)


def finite_nonnegative(value):
    return finite_number(value) and value >= 0


def verify_results(data, directory, target, methods=METHODS, iterations=5):
    require(isinstance(iterations, int) and iterations > 0, "Iterations must be positive")
    methods = tuple(methods)
    require(methods and len(methods) == len(set(methods)), "Expected methods must be unique")
    records = data.get("benchmarks", [])
    names = [b["name"] for b in records]
    require(len(names) == len(set(names)), "Duplicate benchmark methods")
    require(set(names) == set(methods), "Missing or unexpected benchmark methods")
    directory = Path(directory).resolve()
    traces = {}
    for record in records:
        name = record["name"]
        require(record.get("repeatIterations") == iterations, "Wrong iteration count for " + name)
        metrics, sampled = record.get("metrics", {}), record.get("sampledMetrics", {})
        require(metrics or sampled, "No metrics for " + name)
        for category, nested in ((metrics, False), (sampled, True)):
            for label, metric in category.items():
                runs = metric.get("runs", [])
                require(len(runs) == iterations, "Missing metric runs for " + name + "/" + label)
                # A negative overrun means the frame finished before its deadline.
                valid_number = finite_number if label == "frameOverrunMs" else finite_nonnegative
                require(all(isinstance(r, list) and r and all(valid_number(x) for x in r) for r in runs)
                        if nested else all(valid_number(r) for r in runs), "Invalid metric values")
        outputs = [o for o in record.get("profilerOutputs", []) if o.get("type") == "PerfettoTrace"]
        require(len(outputs) == iterations, "Wrong trace count for " + name)
        for index, trace in enumerate(outputs):
            filename = trace["filename"]
            require(Path(filename).name == filename and "/" not in filename and "\\" not in filename,
                    "Trace filename must be a local basename")
            require(re.fullmatch(r"StartupBenchmark_" + re.escape(name) + r"_iter[0-9]{3}_.+\.perfetto-trace", filename),
                    "Unexpected trace filename")
            require(f"_iter{index:03}_" in filename, "Missing or duplicate trace iteration")
            require(filename not in traces, "Duplicate trace reference")
            path = directory / filename
            require(path.resolve().parent == directory, "Trace resolves outside the results directory")
            require(path.is_file() and path.stat().st_size > 10_000, "Missing or truncated trace " + filename)
            traces[filename] = sha256(path)
        if name == "coldStartupTiming":
            require("timeToInitialDisplayMs" in metrics, "Startup timing is missing")
            if "detailReturnFrameTiming" in methods:
                require({"timeToFullDisplayMs", "homeFirstFocusFirstMs"} <= metrics.keys(),
                        "Content-ready or first-focus timing is missing")
        else:
            require("frameDurationCpuMs" in sampled, "CPU frame timing is missing for " + name)
            if name == "detailReturnFrameTiming":
                require("detailReturnFocusFirstMs" in metrics, "Detail return focus timing is missing")
    require(set(traces) == {p.name for p in directory.glob("*.perfetto-trace")}, "Unexpected trace files in results directory")
    return dict(context=data.get("context"), targetSha256=sha256(target), compilationMode="Ignore",
                results={b["name"]: {k: b.get(k, {}) for k in ("repeatIterations", "metrics", "sampledMetrics")} for b in records},
                traces=traces)


def installed_identity(text):
    fields = {"uid": r"^\s*userId=([0-9]+)\s*$", "firstInstallTime": r"^\s*firstInstallTime=(.+)$",
              "versionCode": r"^\s*versionCode=([0-9]+)\s"}
    result = {}
    for key, pattern in fields.items():
        matches = re.findall(pattern, text, re.M)
        require(len(matches) == 1, "Cannot uniquely read installed " + key)
        result[key] = int(matches[0]) if key != "firstInstallTime" else matches[0].strip()
    return result


def verify_data_identity(before, after):
    require(before["uid"] == after["uid"], "Application UID changed")
    require(before["firstInstallTime"] == after["firstInstallTime"], "First installation time changed")


def restore_formal(args):
    """The only subcommand that contacts a device. Never clears data or permits downgrades."""
    apk = Path(args.formal)
    require("E: profileable" not in manifest(args.aapt2, apk), "Restoration APK is profileable")
    identity = apk_identity(args.aapt2, apk)
    cert = certificate(args.apksigner, apk)

    def adb(*command):
        return run(args.adb, "-s", args.serial, *command)

    def pull_installed(destination):
        paths = adb("shell", "pm", "path", PACKAGE).strip().splitlines()
        require(len(paths) == 1 and paths[0].startswith("package:/"), "Expected one installed base APK")
        adb("pull", paths[0][len("package:"):].strip(), destination)

    before = installed_identity(adb("shell", "dumpsys", "package", PACKAGE))
    require(identity["versionCode"] >= before["versionCode"], "Formal APK would downgrade the installed app")
    with tempfile.TemporaryDirectory() as directory:
        installed = Path(directory) / "installed.apk"
        pull_installed(installed)
        require(certificate(args.apksigner, installed) == cert, "Installed signing certificate differs")
        if args.tv_host:
            env = dict(os.environ, ADB_PATH=str(args.adb), TV_SERIAL=args.serial, TV_PKG=PACKAGE,
                       TV_AUTO_CONFIRM="1" if args.auto_confirm else "0")
            run(sys.executable, Path(__file__).parent / "tcast/tcast_push.py", args.tv_host, apk.resolve(), env=env)
        else:
            run(args.adb, "-s", args.serial, "install", "-r", apk.resolve())
        after = installed_identity(adb("shell", "dumpsys", "package", PACKAGE))
        verify_data_identity(before, after)
        require(after["versionCode"] == identity["versionCode"], "Restored version code differs")
        pull_installed(installed)
        require(sha256(apk) == sha256(installed), "Installed APK bytes differ from the formal APK")
    return dict(**identity, formalSha256=sha256(apk), signingCertificateSha256=cert,
                installedApkMatches=True, uidPreserved=True, firstInstallTimePreserved=True)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    prepare = commands.add_parser("profileable", help="Create a local measurement APK from a signed formal APK")
    prepare.add_argument("--template", type=Path, required=True)
    prepare.add_argument("--output", type=Path, required=True)
    prepare.add_argument("--zipalign", type=Path, required=True)
    prepare.add_argument("--keystore", type=Path, required=True)
    prepare.add_argument("--key-alias", required=True)
    prepare.add_argument("--store-password-env", default="NOVUM_KS_PASSWORD")
    prepare.add_argument("--key-password-env", default="NOVUM_KEY_PASSWORD")
    compare = commands.add_parser("verify-target", help="Check manifest, all payload files and signing certificate")
    compare.add_argument("--target", type=Path, required=True)
    restore = commands.add_parser("restore-formal", help="Install a formal APK on the specified device and verify data identity")
    restore.add_argument("--serial", required=True)
    restore.add_argument("--adb", type=Path, required=True)
    restore.add_argument("--tv-host", help="Use T-Cast instead of adb install")
    restore.add_argument("--auto-confirm", action="store_true", help="Confirm the expected T-Cast installer prompt")
    for command in (prepare, compare, restore):
        command.add_argument("--formal", type=Path, required=True)
        command.add_argument("--aapt2", type=Path, required=True)
        command.add_argument("--apksigner", type=Path, required=True)
        command.add_argument("--report", type=Path, required=True)
    results = commands.add_parser("verify-results", help="Validate JSON metrics and every per-iteration trace")
    results.add_argument("--data", type=Path, required=True)
    results.add_argument("--traces", type=Path, required=True)
    results.add_argument("--target", type=Path, required=True)
    results.add_argument("--methods", nargs="+", default=METHODS)
    results.add_argument("--iterations", type=int, default=5)
    results.add_argument("--report", type=Path, required=True)
    args = parser.parse_args(argv)
    try:
        inputs = [getattr(args, name, None) for name in ("formal", "template", "output", "target", "data")]
        if args.command == "verify-results":
            inputs.extend(args.traces.glob("*.perfetto-trace"))
        require(all(args.report.resolve() != p.resolve() and not (
                    args.report.exists() and p.exists() and args.report.samefile(p))
                    for p in inputs if p is not None),
                "Report would overwrite an input or output artifact")
        if args.command == "profileable":
            report = prepare_target(args)
        elif args.command == "verify-target":
            report = verify_target(args.formal, args.target, args.aapt2, args.apksigner)
        elif args.command == "restore-formal":
            report = restore_formal(args)
        else:
            report = verify_results(json.loads(args.data.read_text()), args.traces, args.target, args.methods, args.iterations)
        write_report(args.report, report)
    except (OSError, ValueError, KeyError, TypeError, zipfile.BadZipFile, subprocess.SubprocessError) as error:
        # Subprocess output is deliberately omitted. It can contain local configuration.
        print(type(error).__name__ + ": " + str(error), file=sys.stderr)
        return 1
    print("Verified " + args.command + ", report saved locally")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
