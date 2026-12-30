"""Check daily Android test selection without starting Gradle or consulting Git."""
import contextlib
import importlib.util
import io
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location("test_scope", Path(__file__).with_name("test-scope.py"))
SCOPE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(SCOPE)


class TestScopeTests(unittest.TestCase):
    def setUp(self):
        directory = self.enterContext(tempfile.TemporaryDirectory())
        root = Path(directory)
        self.enterContext(patch.object(SCOPE, "ROOT", root))
        self.enterContext(patch.object(SCOPE, "changed_modules", return_value={"app"}))
        self.runner = self.enterContext(patch.object(SCOPE.subprocess, "call", return_value=0))
        for module, kind in [("app", "Grid"), ("feature/home", "Home")]:
            tests = root / module / "src/test"
            tests.mkdir(parents=True)
            (tests / f"{kind}ViewModelTest.kt").write_text("package sample\n", encoding="utf-8")
            for name in [kind + "ScreenTest"] + (["DialogMaterialPreviewTest"] if module == "app" else []):
                (tests / f"{name}.kt").write_text(
                    "package sample\nimport androidx.compose.ui.test.onRoot\n", encoding="utf-8",
                )

    def command(self, *args):
        self.runner.reset_mock()
        with patch.object(sys, "argv", ["test-scope", *args, "--runner", "novum", "gradle"]), \
                contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(0, SCOPE.main())
        return self.runner.call_args.args[0][2:] if self.runner.called else []

    def test_explicit_classes_are_grouped_once_under_their_own_tasks(self):
        self.assertEqual([":app:testDebugUnitTest", "--tests", "sample.GridViewModelTest"], self.command("quick"))
        self.assertEqual([
            ":app:testDebugUnitTest", "--tests", "sample.GridViewModelTest",
            ":feature:home:testDebugUnitTest", "--tests", "sample.HomeViewModelTest",
        ], self.command("quick", "--tests", "HomeViewModelTest", "GridViewModelTest", "sample.HomeViewModelTest"))
        self.assertEqual([":app:testDebugUnitTest", "--tests", "sample.GridScreenTest"],
                         self.command("ui", "app", "--tests", "GridScreenTest"))
        self.assertIn("-Pnovum.dialogPreviews=true", self.command("ui", "app"))

    def test_list_and_invalid_selections_never_launch_partial_runs(self):
        self.assertEqual([], self.command("quick", "--tests", "GridViewModelTest", "--list"))
        for other in ("TypoTest", "GridScreenTest", "HomeViewModelTest"):
            with self.subTest(other=other), self.assertRaises(SystemExit) as error:
                self.command("quick", "app", "--tests", "GridViewModelTest", other)
            self.assertEqual(2, error.exception.code)
            self.runner.assert_not_called()


class AffectedScopeTests(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(patch.object(SCOPE, "ROOT", self.root))
        self.runner = self.enterContext(patch.object(SCOPE.subprocess, "call", return_value=0))
        self.dependencies = {
            "app": ['implementation(project(":feature:page"))', 'testImplementation(project(":core:testing"))'],
            "feature/page": ['implementation(project(":core:ui"))', 'testImplementation(project(":core:testing"))'],
            "core/ui": ['implementation(project(":core:base"))', 'testImplementation(project(":core:testing"))'],
            "core/base": [],
            "core/testing": ['api(project(":core:base"))'],
            "libass-media": [],
            "benchmark": [],
        }
        for module, lines in self.dependencies.items():
            folder = self.root / module
            folder.mkdir(parents=True)
            (folder / "build.gradle.kts").write_text("\n".join(lines))
            if module not in {"core/testing", "benchmark"}:
                (folder / "src/test").mkdir(parents=True)
        (self.root / "settings.gradle.kts").write_text("\n".join(
            'include(":' + name.replace("/", ":") + '")' for name in self.dependencies))

    def plan(self, *paths):
        return SCOPE.affected_plan(list(paths), None)

    def test_production_changes_cover_transitive_consumers_in_one_unfiltered_invocation(self):
        plan = self.plan("core/ui/src/main/java/Widget.kt")
        self.assertEqual(["app", "core/ui", "feature/page"], plan["affectedModules"])
        self.assertEqual([":app:testDebugUnitTest", ":core:ui:testDebugUnitTest", ":feature:page:testDebugUnitTest"], plan["gradleArgs"])
        self.assertEqual(["依赖变更 core/ui → feature/page"], plan["moduleReasons"]["feature/page"])
        self.assertEqual([], plan["pythonCommands"])

    def test_feature_changes_cover_app_and_test_only_changes_stay_in_own_module(self):
        self.assertEqual(["app", "feature/page"], self.plan("feature/page/src/main/java/Page.java")["affectedModules"])
        self.assertEqual(["feature/page"], self.plan("feature/page/src/test/java/PageTest.kt")["affectedModules"])
        plan = self.plan("feature/page/src/test/java/PageTest.kt", "core/ui/src/main/java/Widget.kt")
        self.assertIn("app", plan["affectedModules"])

    def test_real_test_dependencies_are_included_and_cycles_terminate(self):
        plan = self.plan("core/base/src/main/java/Base.kt")
        self.assertEqual(["app", "core/base", "core/ui", "feature/page"], plan["affectedModules"])
        self.assertIn("core/testing", plan["moduleReasons"])
        (self.root / "core/base/build.gradle.kts").write_text('testImplementation(project(":core:testing"))')
        self.assertEqual(plan["affectedModules"], self.plan("core/base/src/main/java/Base.kt")["affectedModules"])

    def test_comments_and_string_urls_do_not_create_dependencies(self):
        with (self.root / "core/base/build.gradle.kts").open("a") as stream:
            stream.write('\n// implementation(project(":missing"))\n/* project(variable) */\nval url = "https://host/path"')
        self.assertEqual(set(), SCOPE.module_dependencies()["core/base"])

    def test_docs_tools_and_empty_tree_do_not_run_android(self):
        for files in [(), ("docs/development.md",), ("README.md", ".github/ISSUE_TEMPLATE/bug_report.yml"), ("tools/README.md",), ("core/testing/README.md", "tools/docker/README.md")]:
            with self.subTest(files=files):
                plan = self.plan(*files)
                self.assertEqual([], plan["gradleArgs"])
                self.assertEqual([], plan["pythonCommands"])
        plan = self.plan("tools/test-scope.py", "docs/development.md")
        self.assertEqual([], plan["gradleArgs"])
        self.assertEqual(SCOPE.PYTHON_COMMANDS, plan["pythonCommands"])

    def test_documents_inside_android_assets_are_not_silently_ignored(self):
        self.assertEqual("full", self.plan("app/src/main/assets/help.md")["mode"])
        self.assertEqual(["libass-media"], self.plan("docs/licenses/Expat-MIT.txt")["affectedModules"])

    def test_shared_tests_build_boundaries_and_unknown_paths_fall_back_to_full(self):
        for path in ["core/testing/src/main/java/Fake.kt", "gradle/libs.versions.toml", "app/build.gradle.kts",
                     "gradlew", "compose.yaml", "Dockerfile", "tools/docker/entrypoint.sh",
                     ".github/workflows/ci.yml", "app/proguard-rules.pro", "ffmpeg-decoder/build.sh",
                     "new-source/File.kt", "feature/page/src/main/data.unknown"]:
            with self.subTest(path=path):
                plan = self.plan(path)
                self.assertEqual("full", plan["mode"])
                self.assertEqual(SCOPE.FULL_TASKS, plan["gradleArgs"])
                self.assertEqual(SCOPE.PYTHON_COMMANDS, plan["pythonCommands"])

    def test_unparseable_dependencies_never_produce_partial_selection(self):
        for dependency in ['implementation(project(variable))', 'implementation(projects.core.base)',
                           'implementation(project(":missing"))', 'apply(from = "dependencies.gradle.kts")']:
            with self.subTest(dependency=dependency):
                (self.root / "core/ui/build.gradle.kts").write_text(dependency)
                self.assertEqual("full", self.plan("core/ui/src/main/java/Widget.kt")["mode"])
        (self.root / "settings.gradle.kts").write_text('include(modules)')
        self.assertEqual("full", self.plan("app/src/main/java/Main.kt")["mode"])

    def test_only_reviewed_dependency_free_shared_scripts_are_supported(self):
        for name in SCOPE.SHARED_CONFIGS:
            shared = self.root / name
            shared.parent.mkdir(exist_ok=True)
            shared.write_text('extensions.configure<ExampleExtension> { value = 17 }')
            (self.root / "core/ui/build.gradle.kts").write_text(
                'apply(from = rootProject.file("' + name + '"))\nimplementation(project(":core:base"))')
            self.assertEqual(["app", "core/ui", "feature/page"], self.plan("core/ui/src/main/Widget.kt")["affectedModules"])
            for unsafe in ['dependencies { }', 'project(":app")', 'apply(from = "other.gradle.kts")',
                           "def url = 'https://host'; dependencies { }",
                           "def url = '''https://host'''; dependencies { }"]:
                shared.write_text(unsafe)
                self.assertEqual("full", self.plan("core/ui/src/main/Widget.kt")["mode"])
            shared.unlink()
            self.assertEqual("full", self.plan("core/ui/src/main/Widget.kt")["mode"])
        (self.root / "core/ui/build.gradle.kts").write_text('apply(from = rootProject.file("gradle/unknown.gradle.kts"))')
        self.assertEqual("full", self.plan("core/ui/src/main/Widget.kt")["mode"])

    def test_instrumentation_is_compiled_without_device_execution(self):
        plan = self.plan("feature/page/src/androidTest/java/PageTest.kt")
        self.assertEqual([":feature:page:testDebugUnitTest", ":feature:page:assembleDebugAndroidTest"], plan["gradleArgs"])
        plan = self.plan("benchmark/src/main/java/Navigation.kt")
        self.assertEqual([":app:assembleBenchmark", ":benchmark:assembleBenchmark"], plan["gradleArgs"])
        self.assertFalse(plan["deviceTestsRun"])

    def test_git_base_collection_includes_committed_staged_unstaged_and_untracked_paths(self):
        outputs = [b"a" * 40 + b"\n", b"feature/page/src/main/Old.kt\0feature/page/src/main/New.kt\0", b"docs/new file.md\0"]
        with patch.object(SCOPE.subprocess, "check_output", side_effect=outputs) as git:
            files = SCOPE.changed_files("v0.4.12")
        self.assertEqual(sorted(["feature/page/src/main/Old.kt", "feature/page/src/main/New.kt", "docs/new file.md"]), files)
        self.assertEqual("v0.4.12^{commit}", git.call_args_list[0].args[0][-1])
        self.assertIn("--no-renames", git.call_args_list[1].args[0])
        self.assertIn("a" * 40, git.call_args_list[1].args[0])
        self.assertIn("--exclude-standard", git.call_args_list[2].args[0])

    def test_real_git_diff_combines_committed_index_worktree_deletion_rename_and_new_file(self):
        import subprocess
        def git(*args):
            return subprocess.check_output(["git", "-C", str(self.root), *args], stderr=subprocess.DEVNULL).decode().strip()
        git("init")
        folder = self.root / "feature/page/src/main"
        folder.mkdir()
        names = ["Committed.kt", "Staged.kt", "Unstaged.kt", "Deleted.kt", "Old.kt"]
        for name in names:
            (folder / name).write_text("initial")
        git("add", ".")
        def commit():
            git("-c", "user.name=Test", "-c", "user.email=test@example.invalid", "-c", "commit.gpgsign=false", "commit", "-m", "fixture")
        commit()
        base = git("rev-parse", "HEAD")
        (folder / "Committed.kt").write_text("committed edit")
        git("add", "feature/page/src/main/Committed.kt")
        commit()
        (folder / "Staged.kt").write_text("index edit")
        git("add", "feature/page/src/main/Staged.kt")
        (folder / "Unstaged.kt").write_text("working edit")
        (folder / "Deleted.kt").unlink()
        (folder / "Old.kt").rename(folder / "Renamed.kt")
        (folder / "New.kt").write_text("new file")
        expected = {"feature/page/src/main/" + name for name in names + ["Renamed.kt", "New.kt"]}
        self.assertEqual(expected, set(SCOPE.changed_files(base)))
        self.assertNotIn("feature/page/src/main/Committed.kt", SCOPE.changed_files())

    def test_nested_declared_modules_are_not_lost_by_test_directory_discovery(self):
        module = "feature/group/leaf"
        folder = self.root / module
        (folder / "src/test").mkdir(parents=True)
        (folder / "build.gradle.kts").write_text("")
        with (self.root / "settings.gradle.kts").open("a") as settings:
            settings.write('\ninclude(":feature:group:leaf")')
        self.assertEqual([module], self.plan(module + "/src/main/Leaf.kt")["affectedModules"])

    def test_json_is_a_plan_only_and_invalid_git_base_falls_back_to_full(self):
        import json
        for mode in ["affected", "changed", "full"]:
            with self.subTest(mode=mode), patch.object(SCOPE, "changed_files", return_value=["docs/README.md"]), \
                    patch.object(sys, "argv", ["test-scope", mode, "--json"]), contextlib.redirect_stdout(io.StringIO()) as output:
                self.assertEqual(0, SCOPE.main())
                plan = json.loads(output.getvalue())
                self.assertEqual("full" if mode == "full" else "affected", plan["mode"])
                self.runner.assert_not_called()
        with patch.object(SCOPE, "changed_files", side_effect=OSError("missing Git")), \
                patch.object(sys, "argv", ["test-scope", "affected", "--base", "missing", "--json"]), \
                contextlib.redirect_stdout(io.StringIO()) as output:
            self.assertEqual(0, SCOPE.main())
            self.assertEqual("full", json.loads(output.getvalue())["mode"])
            self.runner.assert_not_called()

    def test_affected_runs_the_whole_selection_in_one_gradle_call(self):
        with patch.object(SCOPE, "changed_files", return_value=["feature/page/src/main/java/Page.kt"]), \
                patch.object(sys, "argv", ["test-scope", "affected", "--runner", "novum", "gradle"]), \
                contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, SCOPE.main())
        self.runner.assert_called_once_with(["novum", "gradle", ":app:testDebugUnitTest", ":feature:page:testDebugUnitTest"], cwd=self.root)
