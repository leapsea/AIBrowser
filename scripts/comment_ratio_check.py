#!/usr/bin/env python3
"""注释密度检查：agents_android.md 与 docs/TASK_PROTOCOL.md 要求的交付前检查。

口径：有效注释行 / 非空源码行 × 100%，必须严格大于阈值（默认 15.0%，与 TASK_PROTOCOL 一致）。
- 注释行：以 // 开头的行，以及 /* ... */ 块内的行（含 KDoc）；行尾注释不计入。
- 非空行：去掉首尾空白后不为空的行（注释行与代码行之和）。
- 非空行不超过 20 行的小文件只报告、不判定失败（协议允许记录豁免）。

用法：
  python3 scripts/comment_ratio_check.py --changed      # 相对 HEAD 的新增/修改文件（含未跟踪），不达标时退出码 1
  python3 scripts/comment_ratio_check.py --all          # 全量报告，仅输出统计，退出码恒为 0
  python3 scripts/comment_ratio_check.py path/a.kt ...  # 指定文件，不达标时退出码 1

注意：这是机器近似统计，不判断注释是否“有意义”；重复或空泛注释仍需代码审查把关。
"""
from __future__ import annotations

import argparse
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCE_SUFFIXES = {".kt", ".kts", ".java", ".c", ".cc", ".cpp", ".h", ".hpp"}
SMALL_FILE_LINES = 20


def measure(path: Path) -> tuple[int, int]:
    """返回 (注释行数, 非空行数)。"""
    comment = code = 0
    in_block = False
    for raw in path.read_text(encoding="utf-8", errors="replace").splitlines():
        line = raw.strip()
        if not line:
            continue
        if in_block:
            comment += 1
            if "*/" in line:
                in_block = False
            continue
        if line.startswith("//"):
            comment += 1
            continue
        if line.startswith("/*"):
            comment += 1
            if "*/" not in line[2:]:
                in_block = True
            continue
        code += 1
    return comment, comment + code


def changed_files() -> list[Path]:
    """相对 HEAD 的新增/修改文件，以及未跟踪的新文件。"""
    tracked = subprocess.run(
        ["git", "diff", "--name-only", "--diff-filter=AM", "HEAD"],
        cwd=ROOT, capture_output=True, text=True, check=True,
    ).stdout.split()
    untracked = subprocess.run(
        ["git", "ls-files", "--others", "--exclude-standard"],
        cwd=ROOT, capture_output=True, text=True, check=True,
    ).stdout.split()
    return [ROOT / name for name in tracked + untracked]


def all_files() -> list[Path]:
    """仓库内全部手写源码，排除构建产物与本地缓存目录。"""
    excluded = {"build", ".gradle", ".gradle_home", ".kotlin", ".idea"}
    return [
        path for path in (ROOT / "app" / "src").rglob("*")
        if path.is_file() and not excluded.intersection(path.relative_to(ROOT).parts)
    ]


def main() -> int:
    parser = argparse.ArgumentParser(description="检查源码注释密度")
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--changed", action="store_true", help="检查相对 HEAD 的新增/修改文件")
    group.add_argument("--all", action="store_true", help="全量报告（不以退出码判定失败）")
    parser.add_argument("--threshold", type=float, default=15.0, help="严格大于该百分比才算达标")
    parser.add_argument("files", nargs="*", help="指定要检查的文件")
    args = parser.parse_args()

    if args.files:
        candidates = [Path(name).resolve() for name in args.files]
    elif args.all:
        candidates = all_files()
    else:
        candidates = changed_files()
    targets = sorted({p for p in candidates if p.suffix in SOURCE_SUFFIXES and p.is_file()})

    failures = 0
    for path in targets:
        comment, total = measure(path)
        ratio = comment / total * 100 if total else 0.0
        relative = path.relative_to(ROOT) if path.is_relative_to(ROOT) else path
        if total <= SMALL_FILE_LINES:
            status = "豁免(小文件)"
        elif ratio > args.threshold:
            status = "通过"
        else:
            status = "不达标"
            failures += 1
        print(f"{status}\t{ratio:5.1f}%\t{comment:4d}/{total:<5d}\t{relative}")

    print(f"\n共 {len(targets)} 个文件，不达标 {failures} 个，阈值 >{args.threshold}%")
    if args.all:
        return 0
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
