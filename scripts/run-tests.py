#!/usr/bin/env python3
"""按功能分组执行 Android 测试，并根据 Git 改动生成最小建议集。"""

from __future__ import annotations

import argparse
import fnmatch
import json
import subprocess
import sys
from pathlib import Path
from typing import Iterable


# 所有路径都从脚本位置推导，使从任意工作目录调用的行为一致。
SCRIPT_DIR = Path(__file__).resolve().parent
PROJECT_DIR = SCRIPT_DIR.parent
CONFIG_PATH = SCRIPT_DIR / "test-groups.json"
UNIT_TEST_ROOT = PROJECT_DIR / "app/src/test/java"
DEVICE_TEST_ROOT = PROJECT_DIR / "app/src/androidTest/java"
UNIT_TASK = ":app:testDebugUnitTest"
DEVICE_TASK = ":app:connectedDebugAndroidTest"


# JSON 保持可审查的声明式配置，Python 只负责约束校验和执行。
# 加载时不为缺失字段提供隐式默认值，避免配置错误降级为漏测。
def load_config() -> dict:
    """加载唯一分组数据源，并在缺少关键结构时立即失败。"""
    with CONFIG_PATH.open(encoding="utf-8") as config_file:
        config = json.load(config_file)
    if not isinstance(config.get("groups"), dict) or not config["groups"]:
        raise ValueError("test-groups.json 必须包含非空 groups 对象")
    return config


def class_name_for(test_file: Path, root: Path) -> str:
    """Gradle 和 Instrumentation 都使用从源集目录推导的全限定类名。"""
    relative = test_file.relative_to(root).with_suffix("")
    return ".".join(relative.parts)


def discover_test_classes(root: Path) -> list[str]:
    # 工厂和 fixture 可以放在测试源集，只把 *Test.kt 视为独立测试类。
    return sorted(class_name_for(test_file, root) for test_file in root.rglob("*Test.kt"))


def matches_any(class_name: str, patterns: Iterable[str]) -> bool:
    # fnmatch 的星号可覆盖子包，与 Gradle --tests 的分组意图保持一致。
    return any(fnmatch.fnmatchcase(class_name, pattern) for pattern in patterns)


def selected_groups(config: dict, names: Iterable[str]) -> dict[str, dict]:
    """验证用户指定的分组，保持 JSON 中的稳定顺序以便命令可复现。"""
    # 用 set 去重，但输出仍按 JSON 顺序，方便比较两次计划。
    requested = set(names)
    unknown = sorted(requested - config["groups"].keys())
    if unknown:
        raise ValueError(f"未知测试分组: {', '.join(unknown)}")
    return {name: group for name, group in config["groups"].items() if name in requested}


def validate_config(config: dict) -> None:
    """防止新增测试后忘记纳入任意分组。"""
    groups = config["groups"]
    for name, group in groups.items():
        required = ("description", "unitPatterns", "instrumentationClasses", "sourcePrefixes")
        missing = [key for key in required if key not in group]
        if missing:
            raise ValueError(f"分组 {name} 缺少字段: {', '.join(missing)}")

    # 覆盖性校验比禁止分组重叠更重要：跨层契约本来就可能属于两个边界。
    unit_classes = discover_test_classes(UNIT_TEST_ROOT)
    uncovered_unit = [
        class_name
        for class_name in unit_classes
        if not any(matches_any(class_name, group["unitPatterns"]) for group in groups.values())
    ]
    device_classes = discover_test_classes(DEVICE_TEST_ROOT)
    covered_device = {
        class_name for group in groups.values() for class_name in group["instrumentationClasses"]
    }
    uncovered_device = sorted(set(device_classes) - covered_device)
    stale_device = sorted(covered_device - set(device_classes))
    if uncovered_unit or uncovered_device or stale_device:
        details = []
        if uncovered_unit:
            details.append("未分组 JVM 测试: " + ", ".join(uncovered_unit))
        if uncovered_device:
            details.append("未分组设备测试: " + ", ".join(uncovered_device))
        if stale_device:
            details.append("不存在的设备测试: " + ", ".join(stale_device))
        raise ValueError("\n".join(details))
    print(
        f"分组校验通过: {len(groups)} 组, "
        f"{len(unit_classes)} 个 JVM 测试类, {len(device_classes)} 个设备测试类",
        flush=True,
    )


def git_output(arguments: list[str]) -> list[str]:
    # 不通过 shell 执行 Git，避免 ref 或路径被二次解析。
    # 命令失败会向上传播，不会把空输出误判为无改动。
    result = subprocess.run(
        ["git", *arguments],
        cwd=PROJECT_DIR,
        check=True,
        text=True,
        stdout=subprocess.PIPE,
    )
    return [line.strip() for line in result.stdout.splitlines() if line.strip()]


def changed_paths(base: str | None) -> list[str]:
    # git diff <base> 同时包含已提交差异和当前工作树；未跟踪文件需要单独合并。
    diff_arguments = ["diff", "--name-only", "--diff-filter=ACDMRTUXB"]
    diff_arguments.append(base or "HEAD")
    tracked = git_output(diff_arguments)
    untracked = git_output(["ls-files", "--others", "--exclude-standard"])
    return sorted(set(tracked + untracked))


def starts_with_any(path: str, prefixes: Iterable[str]) -> bool:
    # 前缀匹配适用于分层包边界，具体单文件也可作为精确前缀声明。
    return any(path.startswith(prefix) for prefix in prefixes)


def groups_for_test_path(path: str, config: dict) -> set[str]:
    # 直接修改测试时按测试类反查分组，不依赖生产码同时变更。
    if path.startswith("app/src/test/java/") and path.endswith("Test.kt"):
        class_name = path.removeprefix("app/src/test/java/").removesuffix(".kt").replace("/", ".")
        return {
            name
            for name, group in config["groups"].items()
            if matches_any(class_name, group["unitPatterns"])
        }
    if path.startswith("app/src/androidTest/java/") and path.endswith("Test.kt"):
        class_name = path.removeprefix("app/src/androidTest/java/").removesuffix(".kt").replace("/", ".")
        return {
            name
            for name, group in config["groups"].items()
            if class_name in group["instrumentationClasses"]
        }
    return set()


def plan_changed(config: dict, paths: Iterable[str]) -> tuple[set[str], bool, list[str]]:
    """将文件改动投影为测试分组；全局构建边界始终显式升级为全量。"""
    groups: set[str] = set()
    unresolved: list[str] = []
    full = False
    for path in paths:
        if starts_with_any(path, config["fullTestPrefixes"]):
            full = True
            continue
        test_groups = groups_for_test_path(path, config)
        source_groups = {
            name
            for name, group in config["groups"].items()
            if starts_with_any(path, group["sourcePrefixes"])
        }
        groups.update(test_groups | source_groups)
        if test_groups or source_groups or starts_with_any(path, config["ignoredPrefixes"]):
            continue
        # app 源码不可静默忽略，未知边界由开发者决定新分组或全量回归。
        if path.startswith("app/src/"):
            unresolved.append(path)
    return groups, full, unresolved


def unit_command(groups: dict[str, dict] | None) -> list[str]:
    # groups=None 是唯一的全量语义；空字典不允许隐式扩大为全量。
    command = [str(PROJECT_DIR / "gradlew"), UNIT_TASK]
    if groups is not None:
        patterns = sorted({pattern for group in groups.values() for pattern in group["unitPatterns"]})
        for pattern in patterns:
            command.extend(["--tests", pattern])
    # 单 worker 优先保证 Android/Kotlin 缓存稳定，Gradle 仍会复用未变更任务。
    return [*command, "--no-daemon", "--max-workers=1"]


def device_command(groups: dict[str, dict] | None) -> list[str] | None:
    # 设备测试不与 JVM 任务混在同一 Gradle 命令，避免 --tests 过滤器误作用。
    command = [str(PROJECT_DIR / "gradlew"), DEVICE_TASK]
    if groups is not None:
        classes = sorted({item for group in groups.values() for item in group["instrumentationClasses"]})
        if not classes:
            # 分组可以只有 JVM 测试，--device 在这种情况下是明确的空操作。
            return None
        command.append("-Pandroid.testInstrumentationRunnerArguments.class=" + ",".join(classes))
    return [*command, "--no-daemon", "--max-workers=1"]


def print_command(command: list[str]) -> None:
    # 命令中没有用户输入的 shell 拼接；此格式仅用于人类阅读和 CI 日志。
    print(" ".join(command), flush=True)


def execute(command: list[str] | None, dry_run: bool) -> None:
    if command is None:
        print("所选分组没有设备测试，已跳过 connectedDebugAndroidTest。")
        return
    # dry-run 与真实执行共用同一命令生成路径，防止预览和实际行为偏离。
    print_command(command)
    if not dry_run:
        # check=True 确保任意分组失败都保留非零退出码，可直接用于 CI。
        subprocess.run(command, cwd=PROJECT_DIR, check=True)


def run_groups(config: dict, names: Iterable[str], device: bool, dry_run: bool) -> None:
    groups = selected_groups(config, names)
    print("执行分组: " + ", ".join(groups), flush=True)
    execute(unit_command(groups), dry_run)
    if device:
        execute(device_command(groups), dry_run)


def run_changed(config: dict, base: str | None, device: bool, dry_run: bool) -> None:
    paths = changed_paths(base)
    groups, full, unresolved = plan_changed(config, paths)
    print(f"已分析 {len(paths)} 个改动文件。", flush=True)
    if unresolved:
        print("以下 app 源码尚无测试分组映射:", file=sys.stderr)
        for path in unresolved:
            print(f"  - {path}", file=sys.stderr)
        raise ValueError("请更新 test-groups.json，或显式执行 full")
    if full:
        print("检测到构建/发布边界改动，全量测试是必要条件。")
        execute(unit_command(None), dry_run)
        if device:
            execute(device_command(None), dry_run)
        return
    if not groups:
        print("没有需要运行的 app 测试。")
        return
    run_groups(config, groups, device, dry_run)


def build_parser() -> argparse.ArgumentParser:
    # 无默认子命令是刻意设计，误调用不能意外触发全量或设备测试。
    parser = argparse.ArgumentParser(description="AI Browser 分组测试执行器")
    subparsers = parser.add_subparsers(dest="command", required=True)
    subparsers.add_parser("list", help="列出测试分组")
    subparsers.add_parser("validate", help="校验所有测试已纳入分组")

    run_parser = subparsers.add_parser("run", help="执行一个或多个分组")
    run_parser.add_argument("groups", nargs="+", help="分组名称")
    run_parser.add_argument("--device", action="store_true", help="追加已选分组的设备测试")
    run_parser.add_argument("--dry-run", action="store_true", help="只输出 Gradle 命令")

    changed_parser = subparsers.add_parser("changed", help="根据 Git 改动选择最小分组")
    changed_parser.add_argument("--base", help="与指定 Git ref 比较，默认与 HEAD 比较")
    changed_parser.add_argument("--device", action="store_true", help="追加已选分组的设备测试")
    changed_parser.add_argument("--dry-run", action="store_true", help="只输出选择结果和 Gradle 命令")

    full_parser = subparsers.add_parser("full", help="显式执行全量 JVM 测试")
    full_parser.add_argument("--device", action="store_true", help="追加全量设备测试")
    full_parser.add_argument("--dry-run", action="store_true", help="只输出 Gradle 命令")
    return parser


def main() -> int:
    # 命令行边界统一转换异常为退出码，内部函数保持可独立校验。
    try:
        config = load_config()
        arguments = build_parser().parse_args()
        if arguments.command == "list":
            for name, group in config["groups"].items():
                print(f"{name:12} {group['description']}")
        elif arguments.command == "validate":
            validate_config(config)
        elif arguments.command == "run":
            validate_config(config)
            run_groups(config, arguments.groups, arguments.device, arguments.dry_run)
        elif arguments.command == "changed":
            validate_config(config)
            run_changed(config, arguments.base, arguments.device, arguments.dry_run)
        elif arguments.command == "full":
            execute(unit_command(None), arguments.dry_run)
            if arguments.device:
                execute(device_command(None), arguments.dry_run)
        return 0
    except (OSError, subprocess.CalledProcessError, ValueError, json.JSONDecodeError) as error:
        print(f"测试执行失败: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
