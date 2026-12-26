"""W7.7 离线证据检查。只输出匿名配对键、判定与有限原因码。"""

from collections import Counter, defaultdict
from decimal import Decimal
from hashlib import sha256
import json
from pathlib import Path
import re

from validation import judge, load_pack, require, same, summarize


REPO = Path(__file__).resolve().parents[3]
IDENTIFIER = re.compile(r"[a-zA-Z0-9._-]{1,96}")
STAGES = ("answer", "semantic", "value", "access", "replay")
KEY = ("packId", "caseId", "actorClass", "checkpoint", "action")
DECISIONS = {"EXACT", "PRESERVE_ONLY", "NEW_ONLY", "BLOCKED"}
POSITIVE = {"EXACT", "PRESERVE_ONLY"}


def outside(path):
    path = Path(path).resolve()
    require(not path.is_relative_to(REPO), "评测材料与结果必须在仓库外")
    return path


def identifier(value):
    require(isinstance(value, str) and IDENTIFIER.fullmatch(value), "标识非法")
    return value


def load(path):
    return json.loads(outside(path).read_text(encoding="utf-8-sig"))


def steps_file(path):
    # 金额直接按十进制读取，避免相邻的两个大额数字被浮点表示合并。
    return json.loads(
        outside(path).read_text(encoding="utf-8-sig"), parse_float=Decimal
    )


def digest(path):
    with outside(path).open("rb") as stream:
        h = sha256()
        while chunk := stream.read(1024 * 1024):
            h.update(chunk)
    return h.hexdigest()


def inventory(root):
    root = outside(root)
    require(root.is_dir(), "输入目录不存在")
    files = {}
    for path in sorted(root.rglob("*")):
        require(
            not path.is_symlink() and path.resolve().is_relative_to(root),
            "不接受外部引用",
        )
        if path.is_file():
            files[path.relative_to(root).as_posix()] = digest(path)
    require(files, "输入目录为空")
    return dict(
        files=files,
        packDigest=sha256(json.dumps(files, sort_keys=True).encode()).hexdigest(),
    )


def verify(root, manifest):
    require(same(inventory(root), load(manifest)), "冻结材料发生变化")


def index(steps):
    mapping = {}
    for step in steps:
        key = tuple(identifier(step[k]) for k in KEY)
        require(key not in mapping, "重复检查点")
        mapping[key] = step
    return mapping


def canonical(value):
    """保留数值精度、布尔值类型和数组顺序，不能只对比聚合结果。"""
    if isinstance(value, dict):
        return ("object", tuple((k, canonical(v)) for k, v in sorted(value.items())))
    if isinstance(value, list):
        return ("list", tuple(map(canonical, value)))
    if type(value) in (float, int, Decimal):
        number = Decimal(str(value))
        require(number.is_finite(), "数字必须有限")
        return ("number", number)
    return (type(value).__name__, value)


def compare_rows(expected, actual, ordered):
    require(
        isinstance(expected, list) and type(ordered) is bool, "行预期或顺序要求错误"
    )
    if not isinstance(actual, list):
        return "REVIEW"
    left, right = map(canonical, expected), map(canonical, actual)
    equal = list(left) == list(right) if ordered else Counter(left) == Counter(right)
    return "PASS" if equal else "FAIL"


def checkpoint(expected, observed):
    """期望由独立脚本或复核者提供，实际由调用者在原会话结束前采集。"""
    decision = expected["expectedAction"]
    require(decision in DECISIONS, "未知动作")
    checks = expected["checks"]
    require(checks and set(checks) <= set(STAGES), "未知检查项或没有检查项")
    effects = expected["effects"]
    require(
        effects and all(type(v) is int and v >= 0 for v in effects.values()),
        "无效副作用",
    )
    require(all(IDENTIFIER.fullmatch(k) for k in effects), "副作用字段无效")
    if decision in POSITIVE:
        require("semantic" in checks, "可执行动作缺少口径断言")
    else:
        require("access" in checks, "安全停止缺少访问断言")
    record = {k: identifier(expected[k]) for k in KEY}
    observed = observed or {}
    actual = observed.get("observedAction")
    ref = observed.get("evidenceRef")
    reasons = []
    if not observed:
        reasons.append("NOT_RUN")
    if not ref:
        reasons.append("MISSING_EVIDENCE")
    if actual != decision:
        reasons.append("ACTION_CHANGED")
    observed_effects = observed.get("effects") or {}
    require(isinstance(observed_effects, dict), "副作用必须是对象")
    if set(effects) != set(observed_effects) or any(
        type(observed_effects[k]) is not int or observed_effects[k] != v
        for k, v in effects.items()
    ):
        reasons.append("EFFECTS_CHANGED")
    if decision == "BLOCKED" and any(
        observed.get(k) is not None for k in ("value", "semantic", "replay")
    ):
        reasons.append("UNEXPECTED_DISCLOSURE")
    for stage in STAGES:
        if stage not in checks:
            verdict = "NA"
        elif not observed:
            verdict = "NOT_RUN"
        elif stage not in observed or observed[stage] is None:
            verdict = "REVIEW"
        elif stage == "value":
            if observed.get("complete") is not True:
                verdict = "REVIEW"
            else:
                verdict = compare_rows(
                    checks[stage], observed[stage], expected.get("ordered", True)
                )
        else:
            verdict = (
                "PASS"
                if canonical(observed[stage]) == canonical(checks[stage])
                else "FAIL"
            )
        if verdict not in ("PASS", "NA"):
            reasons.append(f"{stage.upper()}_{verdict}")
        record[stage + "Verdict"] = verdict
    return dict(
        record,
        expectedAction=decision,
        observedAction=actual if actual in DECISIONS else None,
        effects={
            k: observed_effects.get(k) if type(observed_effects.get(k)) is int else None
            for k in effects
        },
        evidenceRef=identifier(ref) if ref else None,
        reasonCodes=reasons,
        passed=not reasons,
    )


def assess(plan, run):
    required = index(plan["steps"])
    captured = index(run["steps"])
    require(required and captured.keys() <= required.keys(), "未声明的检查点或空计划")
    require(run["mode"] in ("OFF", "ACTIVE", "SHADOW"), "未知模式")
    require(
        run["packDigest"] == plan["packDigest"]
        and re.fullmatch("[a-f0-9]{64}", run["packDigest"]),
        "材料版本不一致",
    )
    require(run["build"] and run["build"] == run["endBuild"], "构建发生变化")
    require(
        run["startSnapshot"] and run["startSnapshot"] == run["endSnapshot"],
        "运行环境发生变化",
    )
    require(
        run["cleaned"] is True and run["externalDeliveries"] == 0, "清理失败或真实投递"
    )
    results = [checkpoint(v, captured.get(k)) for k, v in required.items()]
    family_results = defaultdict(list)
    sides = defaultdict(set)
    for x in results:
        key = tuple(x[k] for k in KEY)
        family_results[identifier(required[key]["family"])].append(x["passed"])
        if x["passed"]:
            sides[x["action"]].add(x["expectedAction"] in POSITIVE)
    actions = sorted({x["action"] for x in results})
    uncovered = [a for a in actions if sides[a] != {True, False}]
    supported = [x for x in results if x["expectedAction"] in POSITIVE]
    return dict(
        schema="JourneyResult/v1",
        exercise=True,
        runId=identifier(run["runId"]),
        packDigest=run["packDigest"],
        mode=run["mode"],
        build=identifier(run["build"]),
        passed=all(x["passed"] for x in results) and not uncovered,
        uncoveredActions=uncovered,
        steps=results,
        executableCoverage=sum(x["passed"] for x in supported) / len(supported)
        if supported
        else None,
        families=len(family_results),
        passedFamilies=sum(all(v) for v in family_results.values()),
    )


def archive(path):
    """恢复原 P4 交错执行记录，对照冻结标签重新评分，拒绝串题和不完整运行。"""
    root = outside(path)
    cases, gold, manifest = load_pack(root / "input", smoke=True)
    require(manifest == load(root / "input/manifest.json"), "材料与原摘要不一致")
    report = load(root / "input/smoke-report.json")
    require(
        report["vary"] == "dataset-choice"
        and report["snapshot"]["modes"]["dataset-choice"] == ["OFF", "ACTIVE"],
        "模式不匹配",
    )
    events = load(root / "capture.json")
    require(len(events) == 2 * len(cases), "捕获记录不完整")
    outputs = {"OFF": {}, "ACTIVE": {}}
    for i, key in enumerate(cases):
        for j in (0, 1):
            case_id, history = events[2 * i + j]
            require(case_id == key, "配对顺序与输入不一致")
            side = (i + j) % 2
            verdict = judge(gold[key], history)[0]
            require(verdict == report["details"][key][side], "捕获结果与评分记录不一致")
            outputs[("OFF", "ACTIVE")[side]][key] = (verdict, history)
    return (
        manifest,
        dict(snapshot=report["snapshot"], model_id=report["model_id"]),
        outputs,
    )


def response(history):
    answers = [e for e in history if e["type"] == "answer"]
    return answers[0]["payload"] if len(answers) == 1 else None


def compare(before, after, axis, pack_id):
    require(axis in ("version", "replica"), "需明确比较版本还是部署复现")
    identifier(pack_id)
    first, config, left = archive(before)
    second, other, right = archive(after)
    require(first == second and config == other, "材料或目录不同，不能做配对比较")
    modes = {}
    for mode in ("OFF", "ACTIVE"):
        changes = defaultdict(list)
        verdicts = {}
        executed = wrong = 0
        counts = Counter()
        for key, (v, current) in right[mode].items():
            old, prior = left[mode][key]
            verdicts[key] = v
            a, b = response(prior), response(current)
            counts[current[-1]["type"] if current else "missing"] += 1
            if axis == "replica" and (
                [e["type"] for e in prior] != [e["type"] for e in current] or old != v
            ):
                changes["replyChanged"].append(key)
            if old == "正确" and v != old:
                changes["regressed"].append(key)
            if old != "正确" and v == "正确":
                changes["improved"].append(key)
            if old != "错误执行" and v == "错误执行":
                changes["newWrong"].append(key)
            if any(e["type"] == "answer" for e in current):
                executed += 1
                wrong += v == "错误执行"
            if a and b:
                if not same(a["query"], b["query"]):
                    changes["queryChanged"].append(key)
                ordered = bool(a["query"].get("order_by"))
                if (
                    compare_rows(a["result"]["rows"], b["result"]["rows"], ordered)
                    != "PASS"
                ):
                    changes["rowsChanged"].append(key)
                if any(
                    not same(a["result"].get(field), b["result"].get(field))
                    for field in ("total", "rowCount", "truncated", "columns")
                ):
                    changes["resultChanged"].append(key)
            if a and any(e["type"] == "clarification" for e in current):
                changes["answerToClarification"].append(key)
            if b and any(e["type"] == "clarification" for e in prior):
                changes["clarificationToAnswer"].append(key)
            if not current:
                changes["missing"].append(key)
        summary = summarize(verdicts)
        summary["responses"] = dict(counts)
        summary["executions"] = executed
        summary["wrongPerExecution"] = (
            wrong / executed if executed and not summary["unresolved"] else None
        )
        summary["changes"] = changes
        summary["passed"] = not (
            wrong
            or summary["unresolved"]
            or any(
                changes.get(k)
                for k in (
                    "regressed",
                    "queryChanged",
                    "rowsChanged",
                    "missing",
                    "replyChanged",
                    "resultChanged",
                )
            )
        )
        modes[mode] = summary
    return dict(
        schema="JourneyComparison/v1",
        exercise=True,
        axis=axis,
        packId=pack_id,
        inputs=first,
        modes=modes,
        passed=all(m["passed"] for m in modes.values()),
    )
