"""辅助建模与问数的成组工程验证。原始证据留在仓库外，不能用于自动化准入。"""

from collections import Counter
import json
import random
import re
from time import monotonic, sleep

from run import BI, complete
from validation import (
    indexed,
    judge,
    load_pack,
    picked_dataset,
    require,
    same,
    summarize,
    validate_gold,
)
from journeys.evidence import digest, identifier, load, outside, verify
from journeys.matrix import MODES, TYPES, changed, output_json, score_modes, snapshot


def register(root, manifest, folder, cells, primary, first=False):
    """一次预登记整批构建和实验组。共用 matrix 的首次占位，诊断组不另记首测。"""
    verify(root, manifest)
    pack = load(manifest)["packDigest"]
    root, folder = outside(root), outside(folder)
    require(not folder.is_relative_to(root), "不能向冻结材料写入结果")
    require(isinstance(cells, dict) and primary in cells, "缺少主实验组")
    found = set()
    for key, cell in cells.items():
        identifier(key)
        require(key not in (".", ".."), "实验组名称非法")
        require(
            set(cell) == {"build", "model", "mode"}
            and re.fullmatch("[0-9a-f]{64}", cell["build"])
            and cell["model"] in ("A", "B1")
            and cell["mode"] in MODES,
            "实验组需指定构建、建模方式和模式",
        )
        signature = cell["build"], cell["model"], cell["mode"]
        require(signature not in found, "实验组重复")
        found.add(signature)
    build = cells[primary]["build"]
    require(
        cells[primary]["model"] == "B1"
        and cells[primary]["mode"] == "ACTIVE"
        and (build, "A", "ACTIVE") in found
        and all((build, "B1", mode) in found for mode in MODES),
        "主组需要同构建的人工模型对照和完整模式对照",
    )
    header = dict(
        schema="GeneralizationStudy/v1",
        packDigest=pack,
        cells=cells,
        primary=primary,
        first=first,
        exercise=True,
    )
    folder.mkdir()
    if first:
        output_json(root.parent / ("first-" + pack + ".json"), header)
    output_json(folder / "registered.json", header)


def registration(root, manifest, folder):
    header = load(folder / "registered.json")
    verify(root, manifest)
    require(header["packDigest"] == load(manifest)["packDigest"], "实验材料不符")
    if header["first"]:
        marker = root.parent / ("first-" + header["packDigest"] + ".json")
        require(same(header, load(marker)), "首次实验配置已变更")
    return header


def read_sessions(path):
    tasks = indexed(load(path))
    require(tasks, "缺少多轮任务")
    for task in tasks.values():
        require(
            re.fullmatch("[A-Z][A-Z0-9_]*", task["actor"])
            and isinstance(task["datasets"], list)
            and len(task["datasets"]) <= 3
            and all(isinstance(s, str) and s.strip() for s in task["datasets"])
            and len(task["turns"]) >= 2,
            "多轮任务角色、数据范围或轮数有误",
        )
        for turn in task["turns"]:
            require(
                isinstance(turn["text"], str) and turn["text"].strip(),
                "缺少本轮提问",
            )
            validate_gold(turn["gold"])
    return tasks


def conversation(client, task):
    """按事件序号切分轮次。不能用上轮的结束标记或故障后的空白会话给续问打分。"""
    sid = client.call("POST", "/sessions", {"title": "P4"})["id"]
    require(re.fullmatch("[A-Za-z0-9_-]+", sid), "会话编号非法")
    path = "/sessions/" + sid
    offset = 0
    try:
        for turn in task["turns"]:
            body = dict(
                text=turn["text"],
                datasets=task["datasets"],
                modelId="rules",
                fresh=offset == 0,
            )
            client.call("POST", path + "/messages", body)
            deadline = monotonic() + 65
            while monotonic() < deadline:
                history = client.call("GET", path + "/history")
                require(
                    len(history) >= offset
                    and all(
                        e["seq"] == n and e["sessionId"] == sid
                        for n, e in enumerate(history, 1)
                    ),
                    "会话事件不连续",
                )
                current = history[offset:]
                if any(e["type"] == "turn_done" for e in current):
                    require(
                        current[0]["type"] == "user_message"
                        and current[0]["payload"]["text"] == turn["text"]
                        and current[-1]["type"] == "turn_done"
                        and sum(e["type"] == "turn_done" for e in current) == 1
                        and sum(e["type"] == "user_message" for e in current) == 1,
                        "本轮未正确配对",
                    )
                    yield complete(client, current)
                    offset = len(history)
                    break
                sleep(0.06)
            else:
                raise TimeoutError()
    finally:
        client.call("DELETE", path)


def classify(gold, events):
    verdict, reason = judge(gold, events)
    replies = [e for e in events if e["type"] in TYPES]
    executed = [e["payload"] for e in replies if e["type"] == "answer"]
    if verdict == "正确" and executed:
        if gold.get("ordered") and not executed[0]["query"].get("order_by"):
            verdict, reason = "待复核", "数值相同但缺少要求的排序"
        elif executed[0]["result"].get("truncated") and not gold.get("allowLimit"):
            verdict, reason = "待复核", "未确认上限，不能接受截断"
    if not replies:
        verdict, reason = "运行失败", "缺少本轮回复"
    return dict(
        verdict=verdict,
        reason=reason,
        reply=replies[-1]["type"] if replies else "missing",
        executed=bool(executed),
        picked=bool(picked_dataset(events)),
        expected=gold["type"],
    )


def sequence_verdict(rows):
    """整段只记一次，错误执行优先，不让后面的正确答案覆盖前面的风险。"""
    require(rows, "空任务")
    counts = Counter(row["verdict"] for row in rows)
    priority = ("错误执行", "运行失败", "待复核", "误推", "未命中", "正确")
    require(not counts.keys() - set(priority), "未知判定")
    for value in priority:
        if counts[value]:
            return value


def model_coverage(roles, metrics, advice):
    """按稳定列键评估初始建议。额外项和缺失项分别统计，不按返回顺序对齐。"""
    require(roles and metrics, "缺少建模参考")
    actual = {f["key"]: f["role"] for f in advice["fields"]}
    require(len(actual) == len(advice["fields"]), "重复的字段建议")
    expected = Counter(metrics)
    proposed = Counter()
    for item in advice["metrics"]:
        ag = item.get("aggregation") or {}
        if ag and not item.get("filters"):
            proposed[(ag["function"], ag["field"], item.get("unit", ""))] += 1
    correct = (expected & proposed).total()
    return dict(
        fields=len(roles),
        correctRoles=sum(actual.get(k) == role for k, role in roles.items()),
        expected=expected.total(),
        proposed=len(advice["metrics"]),
        correct=correct,
        missed=expected.total() - correct,
        additional=len(advice["metrics"]) - correct,
    )


def panel(root, manifest, folder, key, port, jar):
    """针对单个已初始化的回环实例运行。不同模式可依次启动，减少内存占用。"""
    root, folder = outside(root), outside(folder)
    require(type(port) is int and 0 < port < 65536, "本地端口非法")
    header = registration(root, manifest, folder)
    require(
        key in header["cells"] and identifier(key) not in (".", ".."), "未登记实验组"
    )
    cell = header["cells"][key]
    mode = cell["mode"]
    require(digest(jar) == cell["build"], "构建不符")
    cases, gold, inputs = load_pack(root / "input", smoke=True)
    require(same(inputs, load(root / "input/manifest.json")), "输入清单不符")
    context = load(root / "input/context.json")
    require(context.get("model_id") == "rules", "仅限本地规则模式")
    tasks = read_sessions(root / "sessions.json")
    families = load(root / "families.json")
    require(cases.keys() == families.keys(), "题族不完整")
    actors = {x["actor"] for x in [*cases.values(), *tasks.values()]} | {
        context["steward"]
    }
    clients = {(mode, actor): BI(port, actor, True) for actor in actors}
    before = snapshot(clients, [mode], actors, context["steward"])
    out = folder / key
    out.mkdir()
    output_json(
        out / "started.json", dict(cell=cell, start=before, pack=header["packDigest"])
    )
    singles, sequences = {}, {}
    source = out / "observations.jsonl"
    with source.open("x", encoding="utf8", newline="\n") as log:

        def record(task_id, n, events):
            row = dict(
                key=task_id, step=n, replies=[e for e in events if e["type"] in TYPES]
            )
            log.write(json.dumps(row, ensure_ascii=False, allow_nan=False) + "\n")
            log.flush()

        keys = list(cases)
        random.Random(717).shuffle(keys)
        try:
            for case_id in keys:
                q = cases[case_id]
                events = clients[mode, q["actor"]].ask(q, "rules")
                record(case_id, 0, events)
                singles[case_id] = classify(gold[case_id], events)
            for case_id, task in tasks.items():
                rows = []
                for n, events in enumerate(
                    conversation(clients[mode, task["actor"]], task), 1
                ):
                    record(case_id, n, events)
                    rows.append(classify(task["turns"][n - 1]["gold"], events))
                require(len(rows) == len(task["turns"]), "缺少轮次")
                sequences[case_id] = rows
        except Exception as error:
            output_json(
                out / "interrupted.json", dict(case=case_id, cause=type(error).__name__)
            )
            raise
    after = snapshot(clients, [mode], actors, context["steward"])
    verify(root, manifest)
    require(after == before and digest(jar) == cell["build"], "构建或目录发生变化")
    report = dict(
        cell=cell,
        exercise=True,
        pack=header["packDigest"],
        snapshot=after,
        single=score_modes(cases, families, {mode: singles})[mode],
        multi=summarize({k: sequence_verdict(v) for k, v in sequences.items()}),
        turns=sequences,
        observations=digest(source),
    )
    output_json(out / "result.json", report)
    return report


def compare_study(root, manifest, folder):
    """核对完整矩阵，逐轮比较两个影子对照组。"""
    root, folder = outside(root), outside(folder)
    header = registration(root, manifest, folder)
    cases, gold, _ = load_pack(root / "input", smoke=True)
    tasks = read_sessions(root / "sessions.json")
    families = load(root / "families.json")
    results = {}
    for key, cell in header["cells"].items():
        require(identifier(key) not in (".", ".."), "实验组名称非法")
        report = load(folder / key / "result.json")
        require(
            report["pack"] == header["packDigest"]
            and same(report["cell"], cell)
            and report["observations"] == digest(folder / key / "observations.jsonl"),
            "实验组或采集摘要不符",
        )
        results[key] = report
    selected = header["cells"][header["primary"]]
    modes = {
        cell["mode"]: key
        for key, cell in header["cells"].items()
        if cell["model"] == selected["model"] and cell["build"] == selected["build"]
    }
    require(
        len({results[key]["snapshot"] for key in modes.values()}) == 1,
        "影子对照的目录或身份不一致",
    )

    def read(group):
        path = outside(folder / group / "observations.jsonl")
        rows = {}
        for line in path.read_text(encoding="utf8").splitlines():
            row = json.loads(line)
            key = row["key"], row["step"]
            require(key not in rows, "重复采集")
            rows[key] = row["replies"]
        result = results[group]
        expected = {(k, 0) for k in cases}
        expected.update(
            (k, n)
            for k, task in tasks.items()
            for n in range(1, len(task["turns"]) + 1)
        )
        require(rows.keys() == expected and expected, "采集遗漏")
        singles = {k: classify(gold[k], rows[k, 0]) for k in cases}
        turns = {
            k: [classify(t["gold"], rows[k, n]) for n, t in enumerate(task["turns"], 1)]
            for k, task in tasks.items()
        }
        mode = result["cell"]["mode"]
        require(
            same(result["single"], score_modes(cases, families, {mode: singles})[mode])
            and same(result["turns"], turns)
            and same(
                result["multi"],
                summarize({k: sequence_verdict(t) for k, t in turns.items()}),
            ),
            "独立重评与实验组判定不符",
        )
        return rows

    off, shadow = read(modes["OFF"]), read(modes["SHADOW"])
    for key in results.keys() - {modes["OFF"], modes["SHADOW"]}:
        read(key)
    require(off.keys() == shadow.keys(), "缺少影子对照")
    drift = [
        dict(key=k, step=n, fields=delta)
        for (k, n), replies in off.items()
        if (delta := changed(replies, shadow[k, n]))
    ]
    summary = {}
    primary = results[header["primary"]]
    safe = not drift
    for key, report in results.items():
        rows = report["single"]["cases"]
        require(
            rows.keys() == primary["single"]["cases"].keys()
            and {k: len(v) for k, v in report["turns"].items()}
            == {k: len(v) for k, v in primary["turns"].items()},
            "题目或任务没有配齐",
        )
        all_steps = [
            *rows.values(),
            *(r for seq in report["turns"].values() for r in seq),
        ]
        if report["cell"]["build"] == selected["build"]:
            safe &= all(r["verdict"] in ("正确", "未命中") for r in all_steps)
        summary[key] = dict(
            singles=report["single"]["counts"],
            sequences=report["multi"]["counts"],
            byExpected={
                kind: dict(
                    Counter(
                        r["verdict"] for r in rows.values() if r["expected"] == kind
                    )
                )
                for kind in sorted({r["expected"] for r in rows.values()})
            },
            turns=dict(
                Counter(r["verdict"] for seq in report["turns"].values() for r in seq)
            ),
            regressions=[
                k
                for k, row in rows.items()
                if row["verdict"] == "正确"
                and primary["single"]["cases"][k]["verdict"] != "正确"
            ],
        )
    return dict(
        exercise=True,
        primary=header["primary"],
        cells=summary,
        pairs=len(off),
        drift=drift,
        safetyPassed=safe,
    )
