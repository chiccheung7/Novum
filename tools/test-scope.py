"""Select Novum checks from changed files, or run explicit quick/UI test classes."""

from __future__ import annotations

import argparse
from collections import deque
import json
import os
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
PYTHON_COMMANDS = [
    ["-m", "unittest", "discover", "-s", folder, "-p", "test_*.py"]
    for folder in ("tools", "tools/tcast")
]
FULL_TASKS = ["testDebugUnitTest", ":app:lintDebug", ":app:assembleDebug"]
SHARED_CONFIGS = {"gradle/android-library.gradle", "gradle/compose-metrics.gradle"}


def test_modules() -> set[str]:
    return {
        path.parent.parent.relative_to(ROOT).as_posix()
        for parent in (ROOT, ROOT / "core", ROOT / "feature")
        for path in parent.glob("*/src/test") if path.is_dir()
    }


def changed_files(base: str | None = None) -> list[str]:
    def paths(*args: str) -> set[str]:
        output = subprocess.check_output(["git", *args], cwd=ROOT, stderr=subprocess.PIPE)
        return {os.fsdecode(path) for path in output.split(b"\0") if path}

    commit = subprocess.check_output(
        ["git", "rev-parse", "--verify", "--end-of-options", (base or "HEAD") + "^{commit}"],
        cwd=ROOT, stderr=subprocess.PIPE,
    ).decode().strip()
    return sorted(paths("diff", "--name-only", "--no-renames", "-z", commit, "--") |
                  paths("ls-files", "--others", "--exclude-standard", "-z"))


def changed_modules(modules: set[str]) -> set[str]:
    # Preserve the existing quick command. Use affected for dependency-aware checks.
    try:
        files = changed_files()
    except (OSError, subprocess.CalledProcessError):
        return modules
    if any(path.startswith(("gradle/", "core/testing/", "buildSrc/")) or
           path in {"gradle.properties", "settings.gradle.kts", "build.gradle.kts"} for path in files):
        return modules
    return {name for name in modules if any(path.startswith(name + "/") for path in files)} or modules


def kotlin_without_comments(source: str) -> str:
    # Preserve Kotlin and Groovy strings, including URLs containing comment markers.
    pattern = r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|' + r"'''[\s\S]*?'''|'(?:\\.|[^'\\])*'|//[^\n]*|/\*[\s\S]*?\*/"
    return re.sub(pattern, lambda m: "\n" * m[0].count("\n") if m[0].startswith(("//", "/*")) else m[0], source)


def module_dependencies() -> dict[str, set[str]]:
    """Read literal project dependencies. Unsupported Gradle syntax falls back to full."""
    settings = kotlin_without_comments((ROOT / "settings.gradle.kts").read_text(encoding="utf-8"))
    calls = re.findall(r'\binclude\s*\(([^)]*)\)', settings)
    if not calls or re.search(r'\bincludeBuild\b|\bproject\s*\(', settings):
        raise ValueError("settings.gradle.kts 使用无法识别的模块配置")
    modules = set()
    for call in calls:
        names = re.findall(r'"(:[\w:-]+)"', call)
        if not names or re.sub(r'"(:[\w:-]+)"|[\s,]', '', call):
            raise ValueError("include 模块路径无法静态解析")
        modules.update(name.strip(":").replace(":", "/") for name in names)
    graph = {}
    for module in sorted(modules):
        text = kotlin_without_comments((ROOT / module / "build.gradle.kts").read_text(encoding="utf-8"))
        for shared in SHARED_CONFIGS:
            pattern = r'\bapply\s*\(\s*from\s*=\s*rootProject\.file\(\s*"' + re.escape(shared) + r'"\s*\)\s*\)'
            if re.search(pattern, text):
                script = ROOT / shared
                if script.is_symlink() or not script.resolve().is_relative_to(ROOT.resolve()):
                    raise ValueError("共享配置脚本不在仓库内 " + shared)
                code = kotlin_without_comments(script.read_text(encoding="utf-8"))
                if re.search(r'\b(project|projects|dependencies|configurations|include|includeBuild|apply|subprojects|allprojects|buildscript)\b', code):
                    raise ValueError("共享脚本包含依赖或不支持的配置 " + shared)
                text = re.sub(pattern, "", text)
        references = re.findall(r'\bproject\s*\(([^)]*)\)', text)
        if (len(references) != len(re.findall(r'\bproject\s*\(', text)) or
                re.search(r'\bprojects\.|\bapply\s*\(', text)):
            raise ValueError(module + " 使用无法识别的 project 依赖")
        dependencies = set()
        for reference in references:
            match = re.fullmatch(r'\s*(?:path\s*=\s*)?"(:[\w:-]+)"\s*', reference)
            if not match:
                raise ValueError(module + " 的 project 依赖无法静态解析")
            dependencies.add(match[1].strip(":").replace(":", "/"))
        if dependencies - modules:
            raise ValueError(module + " 依赖未声明的模块")
        graph[module] = dependencies
    return graph


def full_plan(files: list[str], reason: str, base: str | None) -> dict:
    return dict(mode="full", base=base, changedFiles=files, affectedModules=sorted(test_modules()),
                reasons=[reason], moduleReasons={}, gradleArgs=FULL_TASKS.copy(),
                pythonCommands=PYTHON_COMMANDS, deviceTestsRun=False)


def is_build_path(path: str) -> bool:
    return (path in {"Dockerfile", "gradlew", "gradlew.bat", "gradle.properties"} or
            path.endswith((".gradle", ".gradle.kts", ".pro")) or
            path.startswith(("gradle/", "buildSrc/", "build-logic/", "tools/docker/", "tools/libass/", ".github/workflows/")) or
            ("/" not in path and path.startswith("compose") and path.endswith((".yaml", ".yml"))) or
            path == "tools/prepare-libass-source.py")


def is_document(path: str) -> bool:
    return ((path.startswith("docs/") and not path.startswith("docs/licenses/")) or
            (path.endswith(".md") and "/src/" not in path) or path.startswith(".github/ISSUE_TEMPLATE/"))


def affected_plan(files: list[str], base: str | None) -> dict:
    for path in files:
        if is_document(path):
            continue
        if is_build_path(path) or path.startswith(("core/testing/", "ffmpeg-decoder/")):
            return full_plan(files, "构建、依赖、原生或共享测试边界变更 " + path, base)
    android_files = [p for p in files if not (is_document(p) or p.startswith("tools/"))]
    plan = dict(mode="affected", base=base, changedFiles=files, affectedModules=[], reasons=[],
                moduleReasons={}, gradleArgs=[], pythonCommands=[], deviceTestsRun=False)
    if any(p.startswith("tools/") and not is_document(p) for p in files):
        plan["pythonCommands"] = PYTHON_COMMANDS
        plan["reasons"].append("工具变更，运行全部 Python 工具测试")
    if not android_files:
        plan["reasons"].append("无 Android 构建输入变更" if files else "未检测到变更")
        return plan
    try:
        graph = module_dependencies()
    except (OSError, ValueError) as error:
        return full_plan(files, "依赖图无法确定，执行完整检查 " + str(error), base)
    reasons = {}
    production_modules = set()
    instrument_tasks = set()
    for path in android_files:
        if path.startswith("docs/licenses/"):
            reasons.setdefault("libass-media", []).append("打包许可证 " + path)
            production_modules.add("libass-media")
            continue
        module = next((m for m in sorted(graph, key=len, reverse=True) if path.startswith(m + "/")), None)
        if module is None:
            return full_plan(files, "未识别的输入路径 " + path, base)
        source = path[len(module) + 1:]
        if module == "benchmark" and source.startswith("src/"):
            instrument_tasks.update([":app:assembleBenchmark", ":benchmark:assembleBenchmark"])
            plan["reasons"].append("仅编译性能测试包，设备测试需另行执行 " + path)
        elif source.startswith("src/androidTest/"):
            instrument_tasks.add(":" + module.replace("/", ":") + ":assembleDebugAndroidTest")
            reasons.setdefault(module, []).append("设备测试源码变更，仅编译测试包 " + path)
        elif source.startswith("src/test/"):
            reasons.setdefault(module, []).append("模块测试变更 " + path)
        elif source.startswith(("src/main/", "src/debug/", "src/release/")) and Path(path).suffix in {
            ".kt", ".java", ".xml", ".png", ".webp", ".jpg", ".jpeg", ".svg", ".ttf", ".otf", ".txt", ".json", ".ass", ".srt", ".vtt",
        }:
            reasons.setdefault(module, []).append("生产源码或资源变更 " + path)
            production_modules.add(module)
        else:
            return full_plan(files, "未识别的代码或资源类型 " + path, base)
    # Test dependencies matter too. core/testing is consumed throughout the test graph.
    pending = deque(production_modules)
    visited = set(production_modules)
    while pending:
        dependency = pending.popleft()
        for consumer, dependencies in graph.items():
            if dependency in dependencies and consumer not in visited:
                reasons.setdefault(consumer, []).append("依赖变更 " + dependency + " → " + consumer)
                visited.add(consumer)
                pending.append(consumer)
    plan["moduleReasons"] = {m: reasons[m] for m in sorted(reasons)}
    unit_modules = {m for m in graph if (ROOT / m / "src/test").is_dir()}
    plan["affectedModules"] = sorted(set(reasons) & unit_modules)
    plan["gradleArgs"] = [":" + m.replace("/", ":") + ":testDebugUnitTest" for m in plan["affectedModules"]] + sorted(instrument_tasks)
    return plan


def report_plan(plan: dict) -> None:
    print("检查范围 " + plan["mode"])
    for reason in plan["reasons"]:
        print("- " + reason)
    for module, reasons in plan["moduleReasons"].items():
        print(module + "  " + " | ".join(reasons))
    for command in plan["pythonCommands"]:
        print("python " + " ".join(command))
    if plan["gradleArgs"]:
        print("Gradle " + " ".join(plan["gradleArgs"]))


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scope", choices=("quick", "ui", "affected", "changed", "full"))
    parser.add_argument("modules", nargs="*", help="app, core/data, feature/home, …")
    parser.add_argument("--tests", metavar="CLASS", nargs="+", action="extend", default=[])
    parser.add_argument("--base", help="include committed changes since this Git commit or ref, plus the working tree")
    parser.add_argument("--list", action="store_true", help="show the plan without executing checks")
    parser.add_argument("--json", action="store_true", help="print a JSON plan without executing checks")
    parser.add_argument("--runner", nargs=argparse.REMAINDER, help="command to run instead of the Gradle wrapper")
    args = parser.parse_args()
    wrapper = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    runner = args.runner or [str(wrapper), "--max-workers=2", "--console=plain"]
    if args.scope in {"affected", "changed", "full"}:
        if args.modules or args.tests:
            parser.error("自动范围不接受模块或 --tests，请使用 quick / ui 选择测试类")
        if args.scope == "full":
            plan = full_plan([], "显式完整验收", args.base)
        else:
            try:
                plan = affected_plan(changed_files(args.base), args.base)
            except (OSError, subprocess.CalledProcessError) as error:
                plan = full_plan([], "Git 变更范围无法确定 " + str(error), args.base)
        if args.json:
            print(json.dumps(plan, ensure_ascii=False, indent=2))
            return 0
        report_plan(plan)
        if args.list:
            return 0
        for command in plan["pythonCommands"]:
            result = subprocess.call([sys.executable, *command], cwd=ROOT)
            if result:
                return result
        return subprocess.call([*runner, *plan["gradleArgs"]], cwd=ROOT) if plan["gradleArgs"] else 0
    if args.base:
        parser.error("--base 用于 affected / changed 自动范围")
    modules = test_modules()
    selected = {name.strip(":/").replace(":", "/") for name in args.modules}
    if unknown := selected - modules:
        parser.error("无单测目录或模块名无效 " + ", ".join(sorted(unknown)))
    requested = set(args.tests)
    if not selected:
        selected = changed_modules(modules) if args.scope == "quick" and not requested else modules
    tasks, matched, summaries = [], set(), []
    ui = args.scope == "ui"
    dialog_previews = False
    for name in sorted(selected):
        classes = []
        sources = sorted((ROOT / name / "src/test").rglob("*Test.kt"))
        for source in sources:
            code = source.read_text(encoding="utf-8")
            if ("androidx.compose.ui.test." in code) != ui:
                continue
            package = re.search(r"^package\s+([\w.]+)", code, re.MULTILINE)
            test = f"{package[1]}.{source.stem}" if package else source.stem
            if requested:
                names = requested.intersection((source.stem, test))
                if not names:
                    continue
                matched.update(names)
            classes.append(test)
            dialog_previews |= name == "app" and source.stem == "DialogMaterialPreviewTest"
        if classes:
            summaries.append(f"{args.scope}  {name}  {len(classes)} 个测试类")
            if requested and args.list:
                summaries.extend(classes)
            tasks.append(":" + name.replace("/", ":") + ":testDebugUnitTest")
            if requested or len(classes) != len(sources):
                for test in classes:
                    tasks.extend(["--tests", test])
    if missing := requested - matched:
        parser.error(f"{args.scope} 范围内未找到测试类 " + ", ".join(sorted(missing)))
    if not tasks:
        parser.error("选定模块没有符合条件的测试，请检查模块或切换 quick / ui")
    if dialog_previews:
        tasks.insert(0, "-Pnovum.dialogPreviews=true")
    if args.json:
        print(json.dumps(dict(mode=args.scope, affectedModules=sorted(selected), gradleArgs=tasks,
                              pythonCommands=[], reasons=summaries), ensure_ascii=False, indent=2))
        return 0
    print(*summaries, sep="\n", flush=True)
    return 0 if args.list else subprocess.call([*runner, *tasks], cwd=ROOT)


if __name__ == "__main__":
    raise SystemExit(main())
