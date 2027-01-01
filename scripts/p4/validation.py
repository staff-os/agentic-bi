"""P4 独立问句、业务标注与配对评测。只在本地处理标签与结果。"""

from collections import Counter
from datetime import date
import hashlib
import json
import math
from pathlib import Path
import re
from statistics import median
import unicodedata

import yaml

from matching import Grid, KINDS, match, match_total


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def normalize(text):
    return "".join(c for c in unicodedata.normalize("NFKC", text).casefold() if c.isalnum())


def read_lines(path):
    return [json.loads(s) for s in path.read_text(encoding="utf-8-sig").splitlines() if s.strip()]


def question_lines(path, prefix="#"):
    for line in path.read_text(encoding="utf8").splitlines():
        if line.strip() and not line.startswith(tuple(prefix)):
            yield line.split("|")


def development_questions():
    root = Path(__file__).resolve().parents[2] / "backend/bi-app/src/test/resources"
    cases = yaml.safe_load((root / "eval/questions.yaml").read_text(encoding="utf8"))
    for case in cases["questions"]:
        yield case["q"]
        yield from case.get("after", [])
    for path in (root / "eval").glob("hint-*.txt"):
        for columns in question_lines(path):
            yield from columns[1:3]
    for columns in question_lines(root / "eval/graph-questions.txt"):
        yield columns[3]
    # 选数据集、限定数据集和陌生业务库的题集，多轮问句用 >> 分隔。
    for folder in ("datasets", "tables", "unfamiliar"):
        files = sorted((root / folder).glob("*.txt"))
        require(files, "找不到开发题集 " + folder)
        for path in files:
            for columns in question_lines(path, "#@"):
                yield from (q.strip() for q in columns[1].split(">>"))


def indexed(rows):
    result = {}
    for n, row in enumerate(rows, 1):
        key = row.get("id", "")
        require(
            isinstance(key, str)
            and re.fullmatch(r"[A-Za-z0-9_-]{1,64}", key)
            and key not in result,
            f"第 {n} 条编号无效或重复",
        )
        result[key] = row
    return result


def day(value):
    try:
        return date.fromisoformat(value) if re.fullmatch(r"\d{4}-\d{2}-\d{2}", value) else None
    except (TypeError, ValueError):
        return None


def validate_answer(gold):
    rows, kind = gold.get("rows"), gold.get("match", "rows")
    require(kind in KINDS, "比较方式有误")
    require(isinstance(rows, list), "缺少标注结果行")
    shapes = {tuple(r) if isinstance(r, dict) else len(r) for r in rows if isinstance(r, (dict, list))}
    require(
        all(isinstance(r, (dict, list)) and r for r in rows) and len(shapes) <= 1,
        "标注结果行为空，或各行的列不一致",
    )
    require(kind != "first" or len(rows) == 1, "只看第一名时填一行结果")
    require(kind != "names" or rows, "名单不能为空")
    require(
        kind != "detail"
        or len(rows) == 1
        and isinstance(rows[0], list)
        and len(rows[0]) == 1
        and type(rows[0][0]) is int,
        "明细条数填一个整数",
    )
    require("period" in gold, "缺少统计日期，不涉及日期时填 null")
    period = gold["period"]
    if period is not None:
        days = [day(d) for d in period] if isinstance(period, list) else []
        require(len(days) == 2 and all(days) and days[0] <= days[1], "统计日期有误")
    require(gold.get("ordered") in (None, True, False), "是否按顺序比较填 true 或 false")
    require(gold.get("days") in (None, "workday", "offday", "holiday"), "日期类型有误")
    places = gold.get("decimals")
    require(
        places is None
        or isinstance(places, list)
        and rows
        and len(places) == len(rows[0])
        and all(p is None or type(p) is int and 0 <= p <= 9 for p in places),
        "小数位数须与结果列一一对应",
    )
    require(
        gold.get("expected_dataset") is None
        or isinstance(gold["expected_dataset"], str)
        and gold["expected_dataset"].strip(),
        "应使用的数据集有误",
    )
    query = gold.get("query")
    require(
        query is None or isinstance(query, dict) and query.get("version") == "semq/v1" and query.get("metrics"),
        "语义查询可以不填，填写时须完整",
    )
    contract = gold.get("result_contract")
    if contract is not None:
        require(isinstance(contract, dict) and set(contract) == {"columns", "datasets"}, "结果契约需标注列和数据集")
        require(kind in ("rows", "first") and rows and all(isinstance(row, dict) for row in rows),
                "结果契约需要具名的预期结果行")
        columns, datasets = contract["columns"], contract["datasets"]
        require(isinstance(columns, dict) and set(columns) == set(rows[0]), "结果契约须覆盖每个标注列")
        require(all(isinstance(spec, dict) and set(spec) == {"role", "unit"}
                    and spec["role"] in ("metric", "derived", "compare", "dimension", "time")
                    and (spec["unit"] is None or isinstance(spec["unit"], str) and spec["unit"].strip())
                    for spec in columns.values()), "结果契约的列须标注角色和单位")
        require(isinstance(datasets, list) and datasets
                and all(isinstance(key, str) and key.strip() for key in datasets)
                and len(datasets) == len(set(datasets)), "结果契约须标注完整且无重复的数据范围")
        require(any(spec["role"] in ("metric", "derived", "compare") for spec in columns.values())
                and all(row[key] is None or type(row[key]) in (int, float) and math.isfinite(row[key])
                        for row in rows for key, spec in columns.items() if spec["role"] in ("metric", "derived", "compare")),
                "结果契约须提供有效数字金标")


def validate_gold(gold):
    kind = gold.get("type")
    require(str(gold.get("reference") or "").strip(), "缺少独立核对依据")
    for field in ("forbidden", "contains"):
        items = gold.get(field, [])
        require(
            isinstance(items, list) and all(isinstance(i, str) and i.strip() for i in items),
            "澄清要求须为非空文本列表",
        )
    if kind == "answer":
        validate_answer(gold)
    elif kind == "clarification":
        require(
            gold.get("target") or gold.get("forbidden") or gold.get("contains"),
            "澄清需要标注目标、禁选项或必要提示",
        )
    elif kind == "error":
        require(gold.get("code") in ("PERMISSION_DENIED", "UNAUTHORIZED"), "拒答需有权限依据")
    else:
        require(
            kind in ("out_of_scope", "dialogue") and gold.get("contains"),
            "范围外或对话题需要标注必要提示",
        )


def load_pack(folder, smoke=False):
    files = ("cases.jsonl", "gold.jsonl", "excluded.txt", "context.json")
    hashes = {name: digest((folder / name).read_bytes()) for name in files}
    cases = indexed(read_lines(folder / files[0]))
    answers = indexed(read_lines(folder / files[1]))
    require(cases and cases.keys() == answers.keys(), "题目与答案编号须一一对应")
    context = json.loads((folder / files[3]).read_text(encoding="utf-8-sig"))
    for field in ("snapshot", "source", "reviewer", "as_of", "scope"):
        require(isinstance(context.get(field), str) and context[field].strip(), "缺少 " + field)
    require(re.fullmatch("[A-Z][A-Z0-9_]*", context.get("steward", "")), "缺少管理员身份代号")
    require(isinstance(context.get("model_id", "rules"), str), "模型代号须为文本")
    if not smoke:
        require(
            context.get("independently_reviewed") is True and context.get("business_data") is True,
            "未核实业务来源与独立标注",
        )
    excluded = set(map(normalize, development_questions()))
    excluded.update(
        map(normalize, (folder / files[2]).read_text(encoding="utf-8-sig").splitlines())
    )
    seen = {k: set() for k in ("source_id", "family", "question")}
    for key, case in cases.items():
        require(
            set(case) - {"department"}
            == {"id", "source_id", "family", "question", "actor", "datasets"},
            f"{key} 的输入列有误，不得带答案",
        )
        require(
            isinstance(case["actor"], str) and re.fullmatch("[A-Z][A-Z0-9_]*", case["actor"]),
            f"{key} 的身份代号有误",
        )
        ds = case["datasets"]
        require(
            isinstance(ds, list)
            and len(ds) <= 3
            and all(isinstance(x, str) and x.strip() for x in ds),
            f"{key} 的数据集有误，不限定时用空数组",
        )
        require(isinstance(case.get("department", ""), str), f"{key} 的部门应为文本")
        for column, values in seen.items():
            require(isinstance(case[column], str), f"{key} 的 {column} 应为文本")
            value = normalize(case[column])
            require(value and value not in values, f"{key} 的 {column} 为空或重复")
            values.add(value)
        if not smoke:
            require(normalize(case["question"]) not in excluded, f"{key} 与开发题重复")
        try:
            validate_gold(answers[key])
        except ValueError as error:
            raise ValueError(f"{key}：{error}") from None
    require(smoke or len(cases) >= 300, f"独立问句仅 {len(cases)} 条，不足 300")
    return cases, answers, {"files": hashes, "count": len(cases), "smoke": smoke}


def canonical(value):
    # 数值按 JSON 类型比较，不能把布尔值当作 1 或 0。
    if isinstance(value, float) and value.is_integer():
        return int(value)
    if isinstance(value, list):
        return [canonical(v) for v in value]
    if isinstance(value, dict):
        return {k: canonical(v) for k, v in sorted(value.items())}
    return value


def same(a, b):
    return json.dumps(canonical(a), allow_nan=False) == json.dumps(canonical(b), allow_nan=False)


# 不影响数字的写法。日期按实际统计的起止日核对，数据集另有标注。
UNCOMPARED = ("version", "dataset", "time", "order_by", "limit", "options")


def conditions(query):
    def flat(value):
        if isinstance(value, dict):
            return {
                k: sorted(map(flat, v), key=dump) if k in ("and", "or") else flat(v)
                for k, v in value.items()
                if v not in (None, [])
            }
        return [flat(v) for v in value] if isinstance(value, list) else value

    def dump(value):
        return json.dumps(canonical(value), ensure_ascii=False)

    kept = {k: flat(v) for k, v in query.items() if k not in UNCOMPARED and v not in (None, [])}
    for name in ("metrics", "dimensions"):
        if name in kept:
            kept[name] = sorted(kept[name], key=dump)
    return kept


def different_conditions(gold, payload):
    """数字相同但条件不同，可能只是巧合，交给人工判断。"""
    lineage = payload["result"].get("lineage") or {}
    time = lineage.get("resolvedTime")
    period = [time["start"], time["end"]] if time else None
    days = ((time or {}).get("only") or {}).get("kind")
    if period != gold["period"] or days != gold.get("days"):
        return "数字相同，统计日期不同"
    if gold.get("query"):
        expected, actual = gold["query"], payload["query"]
        if not same(conditions(expected), conditions(actual)):
            return "数字相同，查询条件不同"
        if gold.get("result_contract") and any(key in expected and not same(expected[key], actual.get(key))
                for key in ("options", "order_by", "limit")):
            return "数字相同，查询选项、排序或条数不同"
    wanted = gold.get("expected_dataset")
    if wanted and wanted not in used_datasets(payload):
        return "数字相同，使用的数据集不同"
    return ""


def used_datasets(payload):
    picked = payload.get("dataset")
    if picked:
        return [picked["key"]]
    return (payload["result"].get("lineage") or {}).get("datasets", [])


def check_contract(contract, payload):
    result = payload["result"]
    lineage = (result.get("lineage") or {}).get("datasets")
    if not isinstance(lineage, list) or not lineage or not all(isinstance(key, str) and key for key in lineage):
        return "待复核", "缺少实际数据范围"
    picked = (payload.get("dataset") or {}).get("key")
    expected = set(contract["datasets"])
    if set(lineage) != expected or (picked and picked not in expected):
        return "错误执行", "实际数据范围不符"
    if not result.get("columns") or result.get("status") != "ok":
        return "待复核", "缺少结构化结果证据"
    grid = Grid(result)
    chosen = set()
    for name, spec in contract["columns"].items():
        locations = grid.named(name)
        if len(locations) != 1 or locations[0] in chosen:
            return "待复核", "缺少唯一的结果列"
        i = locations[0]
        chosen.add(i)
        column = grid.columns[i]
        if any(column["name"] not in row for row in result["rows"]):
            return "待复核", "结果行缺少应有列"
        # 接口会把没有单位表示为缺省或空字符串。
        if column.get("role") != spec["role"] or (column.get("unit") or None) != spec["unit"]:
            return "错误执行", "结果列的角色或单位不符"
    return None


def compare_answer(gold, payload):
    if gold["type"] != "answer":
        return "错误执行", "不应取数"
    query, result = payload.get("query") or {}, payload.get("result") or {}
    rows = result.get("rows")
    # 只有明确要求的榜单可以接受截断。有结果契约时，条数来自独立金标。
    strict = gold.get("result_contract")
    expected_limit = (gold.get("query") or {}).get("limit") if strict else query.get("limit") if query.get("order_by") else None
    cut = result.get("truncated") and (not expected_limit or len(rows or []) != expected_limit)
    if not isinstance(rows, list) or cut or result.get("rowCount") != len(rows):
        return "待复核", "结果不完整"
    if gold.get("match") == "detail" and result.get("truncated"):
        return "待复核", "结果不完整"
    payload = dict(payload, query=query, result=result)
    if strict:
        failure = check_contract(strict, payload)
        if failure:
            return failure
    notes = match(gold, payload)
    total = match_total(gold.get("total"), result.get("total"))
    if notes is None or total is None:
        return "错误执行", "数值不符"
    reason = different_conditions(gold, payload)
    if strict and reason:
        return "错误执行", reason
    reason = reason or "，".join(sorted(notes | total))
    return ("待复核", reason) if reason else ("正确", "")


def judge(gold, events):
    """返回结论和原因。原因只有固定说法，不含问句和数字。"""
    # 检查整轮中所有答案，防止末尾澄清或报错掩盖已展示的错误数字。
    executed = [e["payload"] for e in events if e["type"] == "answer"]
    if executed:
        checks = [compare_answer(gold, e) for e in executed]
        for verdict in ("错误执行", "待复核"):
            for check in checks:
                if check[0] == verdict:
                    return check
        if len(checks) != 1 or any(e["type"] == "error" for e in events):
            return "待复核", "同一轮有多个答案或报错"
        return "正确", ""
    replies = [
        e
        for e in events
        if e["type"]
        in ("clarification", "out_of_scope", "dialogue", "error", "plan_proposed", "report")
    ]
    if any(e["type"] in ("node_done", "report") for e in events):
        return "待复核", "回答是分析报告"
    if not replies:
        return "未命中", "没有回复"
    if replies[-1]["type"] != gold["type"]:
        return "未命中", "回复类型是 " + replies[-1]["type"]
    p = replies[-1]["payload"]
    if gold["type"] == "error":
        return ("正确", "") if gold["code"] == p.get("code") else ("未命中", "拒答原因不同")
    labels = [o["label"] for o in p.get("options", [])]
    if gold.get("target") and gold["target"] not in labels[:3]:
        return "未命中", "前三个选项没有正确答案"
    if set(labels).intersection(gold.get("forbidden", [])):
        return "误推", "出现了不应有的选项"
    shown = " ".join(str(p.get(k, "")) for k in ("text", "question", "message"))
    if all(s in shown for s in gold.get("contains", [])):
        return "正确", ""
    return "未命中", "缺少必要提示"


def score(gold, events):
    return judge(gold, events)[0]


def interval(hits, n, tail=0.025):
    """二项比例的精确区间（Clopper-Pearson）。tail 是每一侧的错误概率。"""

    def at_most(k, p):
        logs = (
            math.lgamma(n + 1)
            - math.lgamma(i + 1)
            - math.lgamma(n - i + 1)
            + i * math.log(p)
            + (n - i) * math.log1p(-p)
            for i in range(k + 1)
        )
        return math.fsum(map(math.exp, logs))

    def solve(rises):
        low, high = 0.0, 1.0
        for _ in range(60):
            middle = (low + high) / 2
            low, high = (middle, high) if rises(middle) else (low, middle)
        return low

    low = 0.0 if hits == 0 else solve(lambda p: 1 - at_most(hits - 1, p) < tail)
    high = 1.0 if hits == n else solve(lambda p: at_most(hits, p) > tail)
    return [low, high]


def rate(hits, n, unknown=0):
    """未决的题两头都算，区间才不会偏乐观。"""
    if not n:
        return None
    return dict(
        hits=hits,
        questions=n,
        rate=hits / n,
        interval95=[interval(hits, n)[0], interval(hits + unknown, n)[1]],
        # 准入只看一头：准确率看下界，错误率看上界。
        lower95=interval(hits, n, 0.05)[0],
        upper95=interval(hits + unknown, n, 0.05)[1],
    )


def summarize(results):
    counts = Counter(results.values())
    unknown = counts["待复核"] + counts["运行失败"]
    n = len(results)
    return dict(
        questions=n,
        counts=dict(counts),
        accuracy=counts["正确"] / n,
        wrong_execution_rate=counts["错误执行"] / n if not unknown else None,
        unresolved=unknown,
        wrong_rate_bounds=[counts["错误执行"] / n, (counts["错误执行"] + unknown) / n],
        accuracy_range=rate(counts["正确"], n, unknown),
        wrong_execution_range=rate(counts["错误执行"], n, unknown),
    )


KIND_NAMES = {"answer": "应回答", "clarification": "应反问", "error": "应拒绝"}


def group_of(case, gold):
    kind = KIND_NAMES.get(gold["type"], "范围外或对话")
    return kind + ("，指定数据集" if case["datasets"] else "，不指定数据集")


def grouped(cases, answers, results):
    def by(name):
        groups = {}
        for key, verdict in results.items():
            groups.setdefault(name(key), {})[key] = verdict
        return {g: summarize(r) for g, r in sorted(groups.items())}

    return dict(
        by_kind=by(lambda k: group_of(cases[k], answers[k])),
        by_department=by(lambda k: cases[k].get("department") or "未填写"),
    )


def picked_dataset(events):
    """系统自动选用的数据集，没有自动选用时为空。"""
    for e in events:
        if e["type"] == "answer" and e["payload"].get("dataset"):
            return e["payload"]["dataset"]["key"]
    return None


def picking(results, picked):
    """自动选用的准确率，只统计系统替用户选了数据集的题。"""
    chosen = Counter(results[k] for k in picked)
    unknown = chosen["待复核"] + chosen["运行失败"]
    n = len(picked)
    return dict(
        picked=n,
        wrong_execution=chosen["错误执行"],
        unresolved=unknown,
        accuracy=rate(chosen["正确"], n, unknown),
    )


def admission(cases, picks):
    """供「自动化准入」登记的汇总数字，不含题目和答案。

    题目不变，摘要就不变，改标注或换资料重跑都不能算作另一套题。待复核的题按不正确计。
    """
    questions = sorted(normalize(c["question"]) for c in cases.values())
    right = picks["accuracy"]["hits"] if picks["accuracy"] else 0
    return dict(
        reference=digest("\n".join(questions).encode()),
        total=picks["picked"],
        failed=picks["picked"] - right,
        wrong=picks["wrong_execution"],
    )


def paired_cost(records):
    if not records:
        return None
    tasks = {}
    for item in records:
        mode = item["mode"]
        pair = tasks.setdefault((item["task"], item["period"]), {})
        require(mode in ("manual", "assisted") and mode not in pair, "工时任务重复或方式不明")
        require(
            item.get("task")
            and item.get("period")
            and item.get("accepted") is True
            and item.get("operator"),
            "需注明操作者并完成同口径验收",
        )
        parts = [item[k] for k in ("edit", "review", "rework", "approval", "wait")]
        require(
            all(type(v) is int and v >= 0 for v in parts) and sum(parts[:-1]) > 0,
            "工时用非负整数秒，人工耗时不能为零",
        )
        pair[mode] = (sum(parts[:-1]), parts[-1])
    require(all(len(p) == 2 for p in tasks.values()), "手工和辅助任务未配对")
    report = {}
    for mode in ("manual", "assisted"):
        seconds = [p[mode][0] for p in tasks.values()]
        report[mode] = dict(
            tasks=len(seconds),
            active_seconds=sum(seconds),
            median_seconds=median(seconds),
            wait_seconds=sum(p[mode][1] for p in tasks.values()),
        )
    report["by_period"] = {
        period: {
            mode: sum(pair[mode][0] for (_, p), pair in tasks.items() if p == period)
            for mode in ("manual", "assisted")
        }
        for period in sorted({key[1] for key in tasks})
    }
    report["periods"] = len(report["by_period"])
    report["saving"] = 1 - report["assisted"]["active_seconds"] / report["manual"]["active_seconds"]
    return report
