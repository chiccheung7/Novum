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
