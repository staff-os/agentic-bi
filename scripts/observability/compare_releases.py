"""核验 W7.7 冻结计划与实测记录，只输出不含检查点、原始答案和地址的配对摘要。"""

import argparse
import json
from pathlib import Path
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "p4"))
from journeys.evidence import assess, canonical, digest, index, load, outside, steps_file, verify, KEY
from validation import require


def fingerprint(value):
    require(isinstance(value, str) and re.fullmatch("[a-f0-9]{64}", value), "缺少完整摘要")
    return value


def score(plan, path, artifact):
    run = steps_file(path)
    require(type(run["externalDeliveries"]) is int, "缺少外发核对")
    require(fingerprint(run["build"]) == digest(artifact), "制品摘要不符")
    require(type(run["startSnapshot"]) is str, "运行环境请提供独立摘要")
    fingerprint(run["startSnapshot"])
    report = assess(plan, run)
    require(len(run["steps"]) == len(plan["steps"]), "检查点没有全部执行")
    results = report["steps"]
    return run, results, dict(
        build=run["build"],
        passed=sum(r["passed"] for r in results),
        wrong=sum(r["valueVerdict"] == "FAIL" for r in results),
        access=sum(r["accessVerdict"] == "FAIL" or "UNEXPECTED_DISCLOSURE" in r["reasonCodes"] for r in results),
        review=sum(any(c.endswith("_REVIEW") or c == "MISSING_EVIDENCE" for c in r["reasonCodes"]) for r in results),
        gaps=len(report["uncoveredActions"]),
    )


def pair(plan, left, right):
    before, base, _ = left
    after, next_steps, _ = right
    require(before["mode"] == after["mode"], "运行模式不同")
    require(before["startSnapshot"] == after["startSnapshot"], "运行环境或快照不同")
    require(before["runId"] != after["runId"], "不得把同一次运行当作两次采集")
    old, new = index(before["steps"]), index(after["steps"])
    counts = dict(regressions=0, improvements=0, newWrong=0, drift=0)
    for expected, a, b in zip(plan["steps"], base, next_steps, strict=True):
        key = tuple(expected[k] for k in KEY)
        counts["regressions"] += a["passed"] and not b["passed"]
        counts["improvements"] += not a["passed"] and b["passed"]
        counts["newWrong"] += a["valueVerdict"] != "FAIL" and b["valueVerdict"] == "FAIL"
        fields = [*expected["checks"], "effects", "observedAction", "complete"]
        def normalized(row):
            values = {k: row.get(k) for k in fields}
            if not expected.get("ordered", True) and isinstance(values.get("value"), list):
                values["value"] = sorted(values["value"], key=canonical)
            return canonical(values)
        counts["drift"] += normalized(old[key]) != normalized(new[key])
    return counts


def compare(root, manifest, baseline, candidate, before_jar, after_jar, rollback=None):
    root = outside(root)
    verify(root, manifest)
    plan = steps_file(root / "plan.json")
    pack = fingerprint(load(manifest)["packDigest"])
    require(plan.get("packDigest", pack) == pack, "计划与冻结材料不符")
    plan["packDigest"] = pack
    require(len(plan["steps"]) <= 100000, "检查点数量过多")
    a = score(plan, baseline, before_jar)
    b = score(plan, candidate, after_jar)
    require(a[0]["build"] != b[0]["build"], "同一制品只能用于部署复现")
    result = dict(
        schema="ReleaseCheck/v1", exercise=True, pack=pack,
        snapshot=a[0]["startSnapshot"], mode=a[0]["mode"], total=len(plan["steps"]),
        baseline=a[2], candidate=b[2], change=pair(plan, a, b),
    )
    if rollback:
        c = score(plan, rollback, before_jar)
        require(c[0]["runId"] != b[0]["runId"], "回滚记录不可复用")
        result.update(rollback=c[2], restore=pair(plan, a, c))
    verify(root, manifest)
    return result


def clean(result):
    return (
        all(result[k]["passed"] == result["total"] and not result[k]["gaps"]
            for k in ("baseline", "candidate", "rollback") if k in result)
        and not result["change"]["drift"] and not result.get("restore", {}).get("drift")
    )


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    for name in ("root", "manifest", "baseline", "candidate", "before_jar", "after_jar", "output"):
        ap.add_argument(name)
    ap.add_argument("--rollback")
    args = vars(ap.parse_args())
    try:
        output = outside(args.pop("output"))
        require(not output.is_relative_to(outside(args["root"])), "输出不能写进冻结目录")
        result = compare(**args)
        with output.open("x", encoding="utf-8", newline="\n") as stream:
            json.dump(result, stream, indent=2, allow_nan=False)
            stream.write("\n")
        return 0 if clean(result) else 1
    except (ValueError, TypeError, KeyError, OSError, ArithmeticError):
        print("无法核验。检查冻结材料、制品、快照、清理记录与目标文件。", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
