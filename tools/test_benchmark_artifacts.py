"""Offline benchmark tooling tests. No Android SDK, signing keys or device is accessed."""
import argparse
import copy
import importlib.util
import json
import os
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch
import zipfile

SPEC = importlib.util.spec_from_file_location("benchmark_artifacts", Path(__file__).with_name("benchmark_artifacts.py"))
B = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(B)
FORMAL = """E: manifest (line=1)
  E: application (line=8)
    A: http://schemas.android.com/apk/res/android:label(0x01010001)=@0x7f010000
    E: activity (line=12)
"""
PROFILE = FORMAL.replace("    E: activity (line=12)", """    E: profileable (line=11)
      A: http://schemas.android.com/apk/res/android:shell(0x01010594)=true
    E: activity (line=14)""")


def package_state(version=72, uid=10001, installed="2026-12-25 12:00:00"):
    return f"  userId={uid}\n  versionCode={version} minSdk=24\n  firstInstallTime={installed}\n"


class BenchmarkArtifactTests(unittest.TestCase):
    def setUp(self):
        self.directory = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.formal = self.directory / "formal.apk"
        self.profile = self.directory / "profile.apk"
        self.apk(self.formal)
        self.apk(self.profile, manifest=b"profile")

    def apk(self, path, **changes):
        contents = {"AndroidManifest.xml": b"formal", "classes.dex": b"formal DEX",
                    "lib/armeabi-v7a/fixture.so": b"native", "res/raw/content": b"resource",
                    "META-INF/CERT.RSA": b"signature", "META-INF/androidx.fixture.version": b"1.0"}
        if "manifest" in changes:
            contents["AndroidManifest.xml"] = changes.pop("manifest")
        contents.update(changes)
        with zipfile.ZipFile(path, "w") as apk:
            for name, data in contents.items():
                apk.writestr(name, data)

    def result_fixture(self):
        trace_dir = self.directory / "traces"
        trace_dir.mkdir(exist_ok=True)
        records = []
        for name in B.METHODS:
            metrics = {"frameCount": {"runs": [100, 101]}}
            sampled = {"frameDurationCpuMs": {"runs": [[10.0, 30.0], [11.0, 20.0]]}}
            if name == "coldStartupTiming":
                metrics = {key: {"runs": [400.0, 410.0]} for key in (
                    "timeToInitialDisplayMs", "timeToFullDisplayMs", "homeFirstFocusFirstMs")}
                sampled = {}
            if name == "detailReturnFrameTiming":
                metrics["detailReturnFocusFirstMs"] = {"runs": [300.0, 310.0]}
            outputs = []
            for i in range(2):
                filename = f"StartupBenchmark_{name}_iter{i:03}_test.perfetto-trace"
                (trace_dir / filename).write_bytes(b"trace" * 2100)
                outputs.append(dict(type="PerfettoTrace", filename=filename))
            records.append(dict(name=name, repeatIterations=2, metrics=metrics,
                                sampledMetrics=sampled, profilerOutputs=outputs))
        return dict(context={"compilationMode": "run-from-apk"}, benchmarks=records), trace_dir

    def verify(self, data, directory):
        return B.verify_results(data, directory, self.formal, iterations=2)

    def test_all_payload_files_are_compared_and_only_jar_signatures_are_ignored(self):
        report = B.compare_payload(self.formal, self.profile)
        self.assertEqual(4, len(report))
        self.assertIn("META-INF/androidx.fixture.version", report)
        self.assertNotIn("META-INF/CERT.RSA", report)
        self.assertNotIn("AndroidManifest.xml", report)

    def test_changed_dex_native_resources_and_metadata_are_rejected(self):
        for name in ("classes.dex", "lib/armeabi-v7a/fixture.so", "res/raw/content", "META-INF/androidx.fixture.version"):
            with self.subTest(name=name):
                self.apk(self.profile, **{name: b"changed"})
                with self.assertRaisesRegex(ValueError, "payload changed"):
                    B.compare_payload(self.formal, self.profile)

    def test_added_and_duplicate_zip_entries_are_rejected(self):
        self.apk(self.profile, **{"new": b"unexpected"})
        with self.assertRaisesRegex(ValueError, "file lists"):
            B.compare_payload(self.formal, self.profile)
        self.apk(self.profile)
        import warnings
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with zipfile.ZipFile(self.profile, "a") as apk:
                apk.writestr("classes.dex", b"duplicate")
        with self.assertRaisesRegex(ValueError, "duplicate"):
            B.compare_payload(self.formal, self.profile)

    def test_manifest_accepts_only_the_profileable_shell_declaration_and_line_numbers(self):
        B.verify_manifest(FORMAL, PROFILE)
        B.verify_manifest(FORMAL.replace("line=8", "line=9"), PROFILE)
        for changed in (PROFILE.replace("=true", "=false"), PROFILE + PROFILE,
                        PROFILE.replace("@0x7f010000", "@0x7f010001"),
                        PROFILE.replace("    E: activity", "      E: extra\n    E: activity")):
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                B.verify_manifest(FORMAL, changed)
        with self.assertRaisesRegex(ValueError, "Formal APK is profileable"):
            B.verify_manifest(PROFILE, PROFILE)

    def test_all_five_methods_have_two_samples_and_matching_traces(self):
        data, directory = self.result_fixture()
        result = self.verify(data, directory)
        self.assertEqual(10, len(result["traces"]))
        self.assertEqual("Ignore", result["compilationMode"])
        self.assertEqual(data["context"], result["context"])
        self.assertEqual(B.sha256(self.formal), result["targetSha256"])

    def test_missing_or_duplicate_methods_and_wrong_iteration_counts_are_rejected(self):
        data, directory = self.result_fixture()
        for records in (data["benchmarks"][:-1], data["benchmarks"] + data["benchmarks"][:1]):
            with self.assertRaises(ValueError):
                self.verify(dict(benchmarks=records), directory)
        data["benchmarks"][0]["repeatIterations"] = 5
        with self.assertRaisesRegex(ValueError, "iteration"):
            self.verify(data, directory)

    def test_ready_focus_and_return_metrics_cannot_be_silently_omitted(self):
        data, directory = self.result_fixture()
        for index, key in ((0, "timeToFullDisplayMs"), (0, "homeFirstFocusFirstMs"), (-1, "detailReturnFocusFirstMs")):
            changed = copy.deepcopy(data)
            del changed["benchmarks"][index]["metrics"][key]
            with self.subTest(key=key), self.assertRaises(ValueError):
                self.verify(changed, directory)

    def test_invalid_or_incomplete_metric_runs_are_rejected(self):
        data, directory = self.result_fixture()
        for runs in ([1], [float("nan"), 1], [-1, 1], [True, 1], [float("inf"), 1]):
            changed = copy.deepcopy(data)
            changed["benchmarks"][0]["metrics"]["timeToInitialDisplayMs"]["runs"] = runs
            with self.subTest(runs=runs), self.assertRaises(ValueError):
                self.verify(changed, directory)
        for runs in ([[], [1]], [[1], [float("nan")]], [1, 2]):
            changed = copy.deepcopy(data)
            changed["benchmarks"][1]["sampledMetrics"]["frameDurationCpuMs"]["runs"] = runs
            with self.subTest(runs=runs), self.assertRaises(ValueError):
                self.verify(changed, directory)

    def test_negative_frame_overruns_are_valid_without_relaxing_other_metrics(self):
        data, directory = self.result_fixture()
        overruns = [[-6.0, 3.0], [-2.0, 4.0]]
        data["benchmarks"][1]["sampledMetrics"]["frameOverrunMs"] = {"runs": overruns}
        result = self.verify(data, directory)
        self.assertEqual(overruns, result["results"][B.METHODS[1]]["sampledMetrics"]["frameOverrunMs"]["runs"])
        data["benchmarks"][1]["sampledMetrics"]["frameDurationCpuMs"]["runs"][0][0] = -1.0
        with self.assertRaisesRegex(ValueError, "Invalid metric values"):
            self.verify(data, directory)

    def test_nonfinite_and_boolean_frame_overruns_are_rejected(self):
        data, directory = self.result_fixture()
        for invalid in (float("nan"), float("inf"), -float("inf"), True, False):
            changed = copy.deepcopy(data)
            changed["benchmarks"][1]["sampledMetrics"]["frameOverrunMs"] = {"runs": [[invalid], [-2.0]]}
            with self.subTest(invalid=invalid), self.assertRaisesRegex(ValueError, "Invalid metric values"):
                self.verify(changed, directory)

    def test_missing_truncated_duplicate_or_external_traces_are_rejected(self):
        data, directory = self.result_fixture()
        record = data["benchmarks"][0]
        filename = record["profilerOutputs"][0]["filename"]
        path = directory / filename
        original = path.read_bytes()
        path.write_bytes(b"short")
        with self.assertRaisesRegex(ValueError, "truncated"):
            self.verify(data, directory)
        path.unlink()
        with self.assertRaisesRegex(ValueError, "Missing"):
            self.verify(data, directory)
        external = self.directory / "external.perfetto-trace"
        external.write_bytes(original)
        path.symlink_to(external)
        with self.assertRaisesRegex(ValueError, "outside"):
            self.verify(data, directory)
        path.unlink()
        path.write_bytes(original)
        record["profilerOutputs"][1] = record["profilerOutputs"][0]
        with self.assertRaisesRegex(ValueError, "iteration"):
            self.verify(data, directory)

    def test_trace_path_traversal_and_unexpected_traces_are_rejected(self):
        data, directory = self.result_fixture()
        filename = data["benchmarks"][0]["profilerOutputs"][0]["filename"]
        for bad in ("../" + filename, "folder\\" + filename):
            data["benchmarks"][0]["profilerOutputs"][0]["filename"] = bad
            with self.assertRaisesRegex(ValueError, "basename"):
                self.verify(data, directory)
        data["benchmarks"][0]["profilerOutputs"][0]["filename"] = filename
        (directory / "old.perfetto-trace").write_bytes(b"x" * 11000)
        with self.assertRaisesRegex(ValueError, "Unexpected trace"):
            self.verify(data, directory)

    def test_legacy_four_method_results_remain_explicitly_verifiable(self):
        data, directory = self.result_fixture()
        removed = data["benchmarks"].pop()
        for output in removed["profilerOutputs"]:
            (directory / output["filename"]).unlink()
        data["benchmarks"][0]["metrics"].pop("timeToFullDisplayMs")
        data["benchmarks"][0]["metrics"].pop("homeFirstFocusFirstMs")
        result = B.verify_results(data, directory, self.formal, methods=B.METHODS[:-1], iterations=2)
        self.assertEqual(8, len(result["traces"]))

    def test_installed_identity_requires_one_uid_version_and_installation_date(self):
        self.assertEqual(dict(uid=10001, versionCode=72, firstInstallTime="2026-12-25 12:00:00"),
                         B.installed_identity(package_state()))
        for text in ("", package_state() + "  userId=10002\n"):
            with self.assertRaises(ValueError):
                B.installed_identity(text)
        for after in (B.installed_identity(package_state(uid=10002)),
                      B.installed_identity(package_state(installed="2026-12-29 12:00:00"))):
            with self.assertRaises(ValueError):
                B.verify_data_identity(B.installed_identity(package_state()), after)

    def restore_args(self):
        return argparse.Namespace(formal=self.formal, aapt2=Path("aapt2"), apksigner=Path("apksigner"),
                                  adb=Path("adb"), serial="fixture-device", tv_host=None, auto_confirm=False)

    def mock_restore(self, before=71, after=72):
        states = iter([package_state(before), package_state(after)])
        commands = []
        def execute(*command, **kwargs):
            commands.append(tuple(map(str, command)))
            if "dumpsys" in command:
                return next(states)
            if "path" in command:
                return "package:/data/app/fixture/base.apk\n"
            if "pull" in command:
                shutil.copyfile(self.formal, command[-1])
            return "Success\n"
        self.enterContext(patch.object(B, "manifest", return_value=FORMAL))
        self.enterContext(patch.object(B, "apk_identity", return_value=dict(packageName=B.PACKAGE, versionCode=72, versionName="0.4.12")))
        self.enterContext(patch.object(B, "certificate", return_value="c" * 64))
        self.enterContext(patch.object(B, "run", side_effect=execute))
        return commands

    def test_formal_restore_verifies_exact_apk_and_data_identity_without_clearing_or_launching(self):
        commands = self.mock_restore()
        result = B.restore_formal(self.restore_args())
        self.assertTrue(result["installedApkMatches"])
        self.assertTrue(result["uidPreserved"])
        self.assertTrue(any("install" in c and "-r" in c for c in commands))
        self.assertFalse(any(x in ("uninstall", "clear", "-d", "force-stop", "start") for c in commands for x in c))
        self.assertTrue(all(c[1:3] == ("-s", "fixture-device") for c in commands))

    def test_formal_restore_rejects_downgrade_before_attempting_install(self):
        commands = self.mock_restore(before=73)
        with self.assertRaisesRegex(ValueError, "downgrade"):
            B.restore_formal(self.restore_args())
        self.assertFalse(any("install" in c for c in commands))

    def test_formal_restore_rejects_changed_version_after_install(self):
        self.mock_restore(after=71)
        with self.assertRaisesRegex(ValueError, "version code"):
            B.restore_formal(self.restore_args())

    def test_signing_creates_a_target_from_formal_payload_without_using_template_dex(self):
        self.apk(self.profile, manifest=b"profile", **{"classes.dex": b"independently compiled template DEX"})
        output = self.directory / "signed.apk"
        args = argparse.Namespace(formal=self.formal, template=self.profile, output=output,
                                  aapt2="aapt2", apksigner="apksigner", zipalign="zipalign", keystore="local.jks",
                                  key_alias="local", store_password_env="FIXTURE_STORE", key_password_env="FIXTURE_KEY")
        commands = []
        def execute(*command, **kwargs):
            commands.append(command)
            if command[0] == "zipalign" and "-f" in command:
                shutil.copyfile(command[-2], command[-1])
            if command[0] == "apksigner" and "sign" in command:
                shutil.copyfile(command[-1], command[command.index("--out") + 1])
            return ""
        with patch.dict(os.environ, FIXTURE_STORE="fixture-secret-one", FIXTURE_KEY="fixture-secret-two"), \
                patch.object(B, "run", side_effect=execute), \
                patch.object(B, "apk_identity", return_value=dict(versionCode=72)), \
                patch.object(B, "manifest", side_effect=lambda _, p: FORMAL if p == self.formal else PROFILE), \
                patch.object(B, "certificate", return_value="c" * 64):
            report = B.prepare_target(args)
        self.assertEqual(4, report["identicalPayloadFiles"])
        self.assertEqual(B.sha256(output), report["targetSha256"])
        self.assertEqual(4, len(B.compare_payload(self.formal, output)))
        self.assertNotIn("fixture-secret", str(commands))
        self.assertIn("env:FIXTURE_STORE", str(commands))

    def test_a_report_cannot_overwrite_an_apk(self):
        with patch.object(B, "verify_target") as verify:
            self.assertEqual(1, B.main(["verify-target", "--formal", str(self.formal),
                "--target", str(self.profile), "--aapt2", "aapt2", "--apksigner", "apksigner",
                "--report", str(self.formal)]))
        verify.assert_not_called()
        with zipfile.ZipFile(self.formal) as apk:
            self.assertEqual(b"formal DEX", apk.read("classes.dex"))

    def test_a_report_cannot_overwrite_any_trace_through_paths_or_links(self):
        data, directory = self.result_fixture()
        source = self.directory / "data.json"
        source.write_text(json.dumps(data))
        trace = directory / data["benchmarks"][0]["profilerOutputs"][0]["filename"]
        original = trace.read_bytes()
        symlink = self.directory / "linked-report.json"
        symlink.symlink_to(trace)
        hardlink = self.directory / "hardlinked-report.json"
        os.link(trace, hardlink)
        linked_directory = self.directory / "linked-traces"
        linked_directory.symlink_to(directory, target_is_directory=True)
        extra_trace = directory / "unreferenced.perfetto-trace"
        extra_trace.write_bytes(original)
        for report in (trace, symlink, hardlink, linked_directory / trace.name, extra_trace):
            with self.subTest(report=report), patch.object(B, "verify_results") as verify:
                self.assertEqual(1, B.main(["verify-results", "--data", str(source),
                    "--traces", str(directory), "--target", str(self.formal), "--iterations", "2",
                    "--report", str(report)]))
                verify.assert_not_called()
                self.assertEqual(original, report.read_bytes())
                self.assertEqual(original, trace.read_bytes())

    def test_offline_result_verification_never_invokes_a_subprocess(self):
        data, directory = self.result_fixture()
        source, report = self.directory / "data.json", self.directory / "report.json"
        source.write_text(json.dumps(data))
        with patch.object(B, "run") as execute:
            self.assertEqual(0, B.main(["verify-results", "--data", str(source), "--traces", str(directory),
                                        "--target", str(self.formal), "--iterations", "2", "--report", str(report)]))
        execute.assert_not_called()
        self.assertEqual(10, len(json.loads(report.read_text())["traces"]))
