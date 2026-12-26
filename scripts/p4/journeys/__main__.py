"""仅支持仓库外练习材料。用 python -B scripts/p4/journeys -h 查看命令。"""

import argparse
import json
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from journeys.evidence import assess, compare, inventory, steps_file, outside, verify


def main():
    p = argparse.ArgumentParser(description="操作证据检查。输出仅用于工程练习。")
    tasks = p.add_subparsers(dest="task", required=True)
    for cmd in ("freeze", "verify"):
        parser = tasks.add_parser(cmd)
        parser.add_argument("root")
        parser.add_argument("manifest")
    check = tasks.add_parser("assess")
    check.add_argument("plan")
    check.add_argument("run")
    check.add_argument("output")
    pair = tasks.add_parser("compare")
    pair.add_argument("before")
    pair.add_argument("after")
    pair.add_argument("output")
    pair.add_argument("--axis", choices=["version", "replica"], required=True)
    pair.add_argument("--pack-id", required=True)
    live = tasks.add_parser("matrix", help="仅限已装载相同练习目录的隔离实例")
    for key in (
        "frozen-root",
        "manifest",
        "pack",
        "pack-id",
        "jar",
        "expected-build",
        "output",
    ):
        live.add_argument("--" + key, required=True)
    live.add_argument(
        "--ports", type=int, nargs="+", required=True, help="OFF SHADOW [ACTIVE]"
    )
    live.add_argument("--seed", type=int, default=717)
    live.add_argument("--first", action="store_true")
    guard = tasks.add_parser("screen", help="在隔离侧筛查新增生产文本与保留问法的重合")
    for key in ("root", "manifest", "base", "output"):
        guard.add_argument(key)
    reg = tasks.add_parser("register", help="预登记隔离的人工模型与辅助模型对照")
    cell = tasks.add_parser("panel", help="在已初始化的回环实例上采集一个实验组")
    for sub in (reg, cell):
        sub.add_argument("root")
        sub.add_argument("manifest")
        sub.add_argument("folder")
    reg.add_argument("plan")
    reg.add_argument("--first", action="store_true")
    cell.add_argument("key")
    cell.add_argument("port", type=int)
    cell.add_argument("jar")
    study = tasks.add_parser("study", help="核查实验组、逐轮影子差异与回退")
    study.add_argument("root")
    study.add_argument("manifest")
    study.add_argument("folder")
    study.add_argument("output")
    args = p.parse_args()
    if args.task == "screen":
        from journeys.guard import audit
        from journeys.matrix import output_json

        target = outside(args.output)
        if target.is_relative_to(outside(args.root)):
            raise ValueError("筛查结果必须位于冻结目录外")
        report = audit(args.root, args.manifest, args.base)
        output_json(target, report)
        return 1 if report["reviewRequired"] else 0
    if args.task in ("register", "panel", "study"):
        from journeys.evidence import load
        from journeys.matrix import output_json
        from journeys.study import compare_study, panel, register

        if args.task == "register":
            plan = load(args.plan)
            register(
                args.root,
                args.manifest,
                args.folder,
                plan["cells"],
                plan["primary"],
                args.first,
            )
        elif args.task == "panel":
            panel(args.root, args.manifest, args.folder, args.key, args.port, args.jar)
        else:
            study_report = compare_study(args.root, args.manifest, args.folder)
            output_json(outside(args.output), study_report)
            return 0 if study_report["safetyPassed"] else 1
        return 0
    if args.task == "matrix":
        from journeys.matrix import run_matrix

        return run_matrix(args)
    if args.task == "verify":
        verify(args.root, args.manifest)
        print("冻结材料核验通过")
        return 0
    if args.task == "freeze":
        output = outside(args.manifest)
        if output.is_relative_to(outside(args.root)):
            raise ValueError("摘要必须放在输入目录之外")
        report = inventory(args.root)
    else:
        output = outside(args.output)
        if args.task == "assess":
            report = assess(steps_file(args.plan), steps_file(args.run))
        else:
            report = compare(args.before, args.after, args.axis, args.pack_id)
    with output.open("x", encoding="utf-8", newline="\n") as f:
        json.dump(report, f, ensure_ascii=False, indent=2, allow_nan=False)
        f.write("\n")
    print(output.name)
    return 0 if report.get("passed", True) else 1


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (
        ValueError,
        KeyError,
        FileNotFoundError,
        TypeError,
        FileExistsError,
    ) as error:
        print("输入无效或输出已存在：", error, file=sys.stderr)
        sys.exit(2)
