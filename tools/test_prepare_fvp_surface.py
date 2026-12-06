"""Pinned source-patch and executable Java lifetime-fence regressions."""
import difflib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location("prepare_fvp_surface", Path(__file__).with_name("prepare-fvp-surface.py"))
PREPARE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(PREPARE)


class SourcePatchTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="novum-fvp-surface-test-")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.source = self.root / "hosted/pub.dev/fvp-fixture"
        self.source.mkdir(parents=True)
        stamps = self.root / "hosted-hashes/pub.dev"
        stamps.mkdir(parents=True)
        (stamps / "fvp-fixture.sha256").write_text("fixed-archive", encoding="utf-8")
        self.before = {"a.dart": b"first\nold a\nlast\n", "new.java": b""}
        self.after = {"a.dart": b"first\nnew a\nlast\n", "new.java": b"new file\n"}
        lines = []
        files = {}
        for name, before in self.before.items():
            after = self.after[name]
            if before:
                (self.source / name).write_bytes(before)
            lines.extend(difflib.unified_diff(before.decode().splitlines(True), after.decode().splitlines(True),
                fromfile="a/" + name if before else "/dev/null", tofile="b/" + name))
            files[name] = dict(original_sha256=PREPARE.digest(before) if before else None,
                               patched_sha256=PREPARE.digest(after))
        self.patch = self.root / "source.patch"
        self.patch.write_bytes("".join(lines).encode("utf-8"))
        self.manifest = self.root / "source.json"
        self.metadata = dict(package="fvp-fixture", archive_sha256="fixed-archive", files=files,
                             patch_sha256=PREPARE.digest(self.patch.read_bytes()))
        self.manifest.write_text(json.dumps(self.metadata), encoding="utf-8")
        for name, value in (("PATCH", self.patch), ("MANIFEST", self.manifest)):
            started = patch.object(PREPARE, name, value)
            started.start()
            self.addCleanup(started.stop)

    def test_exact_patch_and_idempotent_reapplication(self):
        receipt = self.root / "receipt.json"
        PREPARE.prepare(self.root, receipt)
        for name, data in self.after.items():
            self.assertEqual(data, (self.source / name).read_bytes())
        first = receipt.read_bytes()
        PREPARE.prepare(self.root, receipt)
        self.assertEqual(first, receipt.read_bytes())

    def test_unknown_source_is_rejected_before_any_writes(self):
        (self.source / "new.java").write_bytes(b"unreviewed local edit")
        with self.assertRaisesRegex(ValueError, "Unreviewed FVP source edit"):
            PREPARE.prepare(self.root)
        self.assertEqual(self.before["a.dart"], (self.source / "a.dart").read_bytes())

    def test_partial_patch_and_unknown_archive_are_rejected(self):
        (self.source / "a.dart").write_bytes(self.after["a.dart"])
        with self.assertRaisesRegex(ValueError, "partially patched"):
            PREPARE.prepare(self.root)
        (self.root / "hosted-hashes/pub.dev/fvp-fixture.sha256").write_text("other", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "pub archive"):
            PREPARE.prepare(self.root)

    def test_patch_and_expected_output_tampering_are_rejected(self):
        with self.subTest("patch"):
            self.patch.write_bytes(self.patch.read_bytes() + b"tamper")
            with self.assertRaisesRegex(ValueError, "patch hash"):
                PREPARE.prepare(self.root)
        with self.subTest("output"):
            self.metadata["patch_sha256"] = PREPARE.digest(self.patch.read_bytes()[:-6])
            self.patch.write_bytes(self.patch.read_bytes()[:-6])
            self.metadata["files"]["new.java"]["patched_sha256"] = "wrong"
            self.manifest.write_text(json.dumps(self.metadata), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "output hash"):
                PREPARE.prepare(self.root)
        self.assertEqual(self.before["a.dart"], (self.source / "a.dart").read_bytes())
        self.assertFalse((self.source / "new.java").exists())

    def test_exact_hunks_reject_fuzzy_offsets_and_path_changes(self):
        patch_content = self.patch.read_bytes()
        with self.assertRaisesRegex(ValueError, "context mismatch"):
            PREPARE.apply_exact_patch(patch_content, {"a.dart": b"first\nchanged\nlast\n", "new.java": b""})
        with self.assertRaisesRegex(ValueError, "path"):
            PREPARE.apply_exact_patch(patch_content.replace(b"+++ b/a.dart", b"+++ b/../a.dart"), self.before)

    def install_previous_patch(self):
        previous = {"a.dart": b"first\nprevious a\nlast\n", "new.java": b"previous file\n"}
        lines = []
        for name, data in previous.items():
            (self.source / name).write_bytes(data)
            lines.extend(difflib.unified_diff(data.decode().splitlines(True),
                self.after[name].decode().splitlines(True), fromfile="a/" + name, tofile="b/" + name))
        upgrade = self.root / "upgrade.patch"
        upgrade.write_bytes("".join(lines).encode("utf-8"))
        self.metadata["previous_files"] = {name: PREPARE.digest(data) for name, data in previous.items()}
        self.metadata["upgrade_patch_sha256"] = PREPARE.digest(upgrade.read_bytes())
        self.manifest.write_text(json.dumps(self.metadata), encoding="utf-8")
        started = patch.object(PREPARE, "UPGRADE", upgrade)
        started.start()
        self.addCleanup(started.stop)
        return previous, upgrade

    def test_previous_reviewed_patch_upgrades_and_reapplies_idempotently(self):
        self.install_previous_patch()
        receipt = self.root / "receipt.json"
        PREPARE.prepare(self.root, receipt)
        for name, data in self.after.items():
            self.assertEqual(data, (self.source / name).read_bytes())
        first = receipt.read_bytes()
        PREPARE.prepare(self.root, receipt)
        self.assertEqual(first, receipt.read_bytes())
        result = json.loads(first)
        self.assertIn("tools/patches/fvp-surface-ready-upgrade.patch", result["recipe_sources"])

    def test_upgrade_preserves_unchanged_pinned_files_and_reapplies(self):
        previous, upgrade = self.install_previous_patch()
        # A new reviewed adapter change leaves the other pinned files intact.
        # Identity headers still bind each file into the coherent source set.
        name = "new.java"
        previous[name] = self.after[name]
        (self.source / name).write_bytes(previous[name])
        lines = list(difflib.unified_diff(previous["a.dart"].decode().splitlines(True),
            self.after["a.dart"].decode().splitlines(True), fromfile="a/a.dart", tofile="b/a.dart"))
        lines.extend(["--- a/new.java\n", "+++ b/new.java\n"])
        upgrade.write_bytes("".join(lines).encode("utf-8"))
        self.metadata["previous_files"][name] = PREPARE.digest(previous[name])
        self.metadata["upgrade_patch_sha256"] = PREPARE.digest(upgrade.read_bytes())
        self.manifest.write_text(json.dumps(self.metadata), encoding="utf-8")
        receipt = self.root / "receipt.json"
        PREPARE.prepare(self.root, receipt)
        self.assertEqual(self.after["a.dart"], (self.source / "a.dart").read_bytes())
        self.assertEqual(previous[name], (self.source / name).read_bytes())
        first = receipt.read_bytes()
        PREPARE.prepare(self.root, receipt)
        self.assertEqual(first, receipt.read_bytes())

    def test_mixed_previous_and_current_sources_are_rejected_without_writes(self):
        previous, _ = self.install_previous_patch()
        (self.source / "a.dart").write_bytes(self.after["a.dart"])
        with self.assertRaisesRegex(ValueError, "partially patched"):
            PREPARE.prepare(self.root)
        self.assertEqual(previous["new.java"], (self.source / "new.java").read_bytes())

    def test_upgrade_tampering_and_bad_output_leave_previous_sources_intact(self):
        previous, upgrade = self.install_previous_patch()
        reviewed = upgrade.read_bytes()
        upgrade.write_bytes(reviewed + b"tamper")
        with self.assertRaisesRegex(ValueError, "upgrade patch hash"):
            PREPARE.prepare(self.root)
        upgrade.write_bytes(reviewed)
        self.metadata["files"]["new.java"]["patched_sha256"] = "wrong"
        self.manifest.write_text(json.dumps(self.metadata), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "output hash"):
            PREPARE.prepare(self.root)
        for name, data in previous.items():
            self.assertEqual(data, (self.source / name).read_bytes())


class JavaLifecycleTests(unittest.TestCase):
    def test_surface_retirement_fences_existing_late_and_reentrant_views(self):
        java_home = Path(os.environ.get("JAVA_HOME", ""))
        suffix = ".exe" if os.name == "nt" else ""
        javac = str(java_home / "bin" / ("javac" + suffix)) if java_home.joinpath("bin", "javac" + suffix).is_file() else shutil.which("javac")
        java = str(java_home / "bin" / ("java" + suffix)) if java_home.joinpath("bin", "java" + suffix).is_file() else shutil.which("java")
        self.assertTrue(javac and java, "JDK required for executable Surface lifetime regression")
        # Compile and exercise the actual new Java helper from the reviewed
        # production patch, rather than a second implementation of its policy.
        content = PREPARE.PATCH.read_bytes()
        name = "android/src/main/java/com/mediadevkit/fvp/FvpSurfaceRegistry.java"
        section = content[content.index(b"--- /dev/null\n+++ b/" + name.encode()):]
        section = section.split(b"\n--- ", 1)[0] + b"\n" if b"\n--- " in section else section
        source = PREPARE.apply_exact_patch(section, {name: b""})[name]
        metadata = json.loads(PREPARE.MANIFEST.read_text(encoding="utf-8"))
        self.assertEqual(metadata["files"][name]["patched_sha256"], PREPARE.digest(source))
        self.assertIn(b"surfaceId = FvpSurfaceRegistry.nextSurfaceId();", content)
        self.assertNotIn(b"+        surfaceId = -1000L - viewId;", content)
        with tempfile.TemporaryDirectory(prefix="novum-fvp-java-test-") as directory:
            root = Path(directory)
            (root / "FvpSurfaceRegistry.java").write_bytes(source)
            (root / "LifecycleMain.java").write_text(JAVA_TEST, encoding="utf-8")
            subprocess.run([javac, "-d", str(root), str(root / "FvpSurfaceRegistry.java"), str(root / "LifecycleMain.java")], check=True, capture_output=True, timeout=30)
            result = subprocess.run([java, "-cp", str(root), "com.mediadevkit.fvp.LifecycleMain"], check=True, capture_output=True, text=True, timeout=10)
            self.assertIn("surface lifecycle passed", result.stdout)


JAVA_TEST = r"""
package com.mediadevkit.fvp;
public final class LifecycleMain {
    static final class Surface implements FvpSurfaceRegistry.Entry {
        int retired;
        Runnable action;
        @Override public void retire() { retired++; if (action != null) action.run(); }
    }
    static void check(boolean value) { if (!value) throw new AssertionError(); }
    public static void main(String[] args) {
        FvpSurfaceRegistry registry = new FvpSurfaceRegistry();
        // Engine-local Flutter view IDs can restart at zero, but JNI keys must
        // remain unique even when the preceding engine disposes afterwards.
        long oldSurfaceId = FvpSurfaceRegistry.nextSurfaceId();
        FvpSurfaceRegistry nextEngine = new FvpSurfaceRegistry();
        long newSurfaceId = FvpSurfaceRegistry.nextSurfaceId();
        check(oldSurfaceId < 0 && newSurfaceId < oldSurfaceId);
        java.util.Map<Long, String> nativePlayers = new java.util.HashMap<>();
        nativePlayers.put(oldSurfaceId, "old engine");
        nativePlayers.put(newSurfaceId, "new engine");
        nextEngine.close();
        nativePlayers.remove(oldSurfaceId);
        check("new engine".equals(nativePlayers.get(newSurfaceId)));
        check(FvpSurfaceRegistry.nextSurfaceId() < newSurfaceId);
        Surface original = new Surface(), sibling = new Surface(), other = new Surface();
        registry.track(1, 100, original);
        registry.track(2, 100, sibling);
        registry.track(3, 101, other);
        Surface reentrant = new Surface();
        original.action = () -> registry.track(4, 100, reentrant);
        registry.retire(100);
        check(original.retired == 1 && sibling.retired == 1 && other.retired == 0 && reentrant.retired == 1);
        registry.retire(100);
        check(original.retired == 1 && sibling.retired == 1);
        Surface late = new Surface();
        registry.track(5, 100, late);
        check(late.retired == 1);
        // A native pointer may be recycled, but independent lifetime 102 is live.
        Surface replacement = new Surface();
        registry.track(6, 102, replacement);
        final int[] signals = {0};
        final boolean[] success = {false};
        FvpSurfaceRegistry.ReadyCallback ready = value -> { signals[0]++; success[0] = value; };
        registry.awaitReady(102, ready);
        check(signals[0] == 0);
        // Wrong view and stale lifetime cannot acknowledge a new player.
        registry.surfaceReady(999, 102, true);
        registry.surfaceReady(6, 100, true);
        check(signals[0] == 0);
        registry.surfaceReady(6, 102, true);
        check(signals[0] == 1 && success[0]);
        registry.awaitReady(102, ready);
        check(signals[0] == 2 && success[0]);
        registry.surfaceReady(6, 102, false);
        registry.awaitReady(102, ready);
        check(signals[0] == 2);
        registry.cancelWait(102, ready);
        registry.surfaceReady(6, 102, true);
        check(signals[0] == 2);
        Surface cancelled = new Surface();
        registry.track(8, 104, cancelled);
        registry.awaitReady(104, ready);
        registry.retire(104);
        check(signals[0] == 3 && !success[0] && cancelled.retired == 1);
        registry.surfaceReady(8, 104, true);
        check(signals[0] == 3);
        registry.awaitReady(104, ready);
        check(signals[0] == 4 && !success[0]);
        // A wait started before a view exists resolves when that token binds.
        Surface createdLater = new Surface();
        registry.awaitReady(105, ready);
        registry.track(9, 105, createdLater);
        registry.surfaceReady(9, 105, true);
        check(signals[0] == 5 && success[0]);
        registry.awaitReady(106, ready);
        registry.close();
        check(signals[0] == 6 && !success[0]);
        check(other.retired == 1 && replacement.retired == 1);
        registry.close();
        check(other.retired == 1 && replacement.retired == 1);
        Surface afterDetach = new Surface();
        registry.track(7, 103, afterDetach);
        check(afterDetach.retired == 1);
        System.out.println("surface lifecycle passed");
    }
}
"""


if __name__ == "__main__":
    unittest.main()
