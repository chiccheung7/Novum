"""Run a focused subset of Novum's Android unit tests. Full regression uses Gradle directly."""

import argparse
import os
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[1]


def changed_modules(modules: set[str]) -> set[str]:
    def paths(*args: str) -> set[str]:
        result = subprocess.check_output(["git", *args, "-z"], cwd=ROOT)
        return {os.fsdecode(path) for path in result.split(b"\0") if path}

    try:
        files = paths("diff", "--name-only", "--no-renames", "HEAD")
        files |= paths("ls-files", "--others", "--exclude-standard")
    except (FileNotFoundError, subprocess.CalledProcessError):
        return modules
    if any(
        path.startswith(("gradle/", "core/testing/", "buildSrc/"))
        or path in {"gradle.properties", "settings.gradle.kts", "build.gradle.kts"}
        for path in files
    ):
        return modules
    return {name for name in modules if any(path.startswith(name + "/") for path in files)} or modules


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scope", choices=("quick", "ui"))
    parser.add_argument("modules", nargs="*", help="app, core/data, feature/home, …")
    parser.add_argument("--list", action="store_true", help="show the selection without running Gradle")
    parser.add_argument("--runner", nargs=argparse.REMAINDER, help="command to run instead of the Gradle wrapper")
    args = parser.parse_args()
    modules = {
        path.parent.parent.relative_to(ROOT).as_posix()
        for parent in (ROOT, ROOT / "core", ROOT / "feature")
        for path in parent.glob("*/src/test") if path.is_dir()
    }
    selected = {name.strip(":/").replace(":", "/") for name in args.modules}
    if unknown := selected - modules:
        parser.error("无单测目录或模块名无效: " + ", ".join(sorted(unknown)))
    if not selected:
        selected = changed_modules(modules) if args.scope == "quick" else modules

    tasks = []
    ui = args.scope == "ui"
    for name in sorted(selected):
        classes = []
        sources = sorted((ROOT / name / "src/test").rglob("*Test.kt"))
        for source in sources:
            code = source.read_text(encoding="utf-8")
            if ("androidx.compose.ui.test." in code) != ui:
                continue
            package = re.search(r"^package\s+([\w.]+)", code, re.MULTILINE)
            classes.append(f"{package[1]}.{source.stem}" if package else source.stem)
        if classes:
            print(f"{args.scope}  {name}  {len(classes)} 个测试类", flush=True)
            tasks.append(":" + name.replace("/", ":") + ":testDebugUnitTest")
            # Avoid passing hundreds of redundant arguments to gradlew.bat on Windows.
            if len(classes) != len(sources):
                for test in classes:
                    tasks.extend(["--tests", test])
    if not tasks:
        parser.error("选定模块没有符合条件的测试，请检查模块或切换 quick / ui")
    if args.list:
        return 0
    if ui:
        tasks.insert(0, "-Pnovum.dialogPreviews=true")
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    runner = args.runner or [str(wrapper), "--max-workers=2", "--console=plain"]
    return subprocess.call([*runner, *tasks], cwd=ROOT)


if __name__ == "__main__":
    raise SystemExit(main())
