"""P4 独立问句、业务标注与配对评测。只在本地处理标签与结果。"""

from collections import Counter
import hashlib
import json
from pathlib import Path
import re
from statistics import median
import unicodedata

import yaml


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
        q = gold.get("query", {})
        require(q.get("version") == "semq/v1" and q.get("metrics"), "缺少标准语义查询")
        require(
            isinstance(gold.get("rows"), list)
            and all(isinstance(r, dict) and r for r in gold["rows"]),
            "缺少标注结果行",
        )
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
            set(case) == {"id", "source_id", "family", "question", "actor", "datasets"},
            f"{key} 的输入列有误，不得带答案",
        )
        require(
            isinstance(case["actor"], str) and re.fullmatch("[A-Z][A-Z0-9_]*", case["actor"]),
            f"{key} 的身份代号有误",
        )
        ds = case["datasets"]
        require(
            isinstance(ds, list)
            and 0 < len(ds) <= 3
            and all(isinstance(x, str) and x.strip() for x in ds),
            f"{key} 须限定数据集",
        )
        for column, values in seen.items():
            require(isinstance(case[column], str), f"{key} 的 {column} 应为文本")
            value = normalize(case[column])
            require(value and value not in values, f"{key} 的 {column} 为空或重复")
            values.add(value)
        if not smoke:
            require(normalize(case["question"]) not in excluded, f"{key} 与开发题重复")
        validate_gold(answers[key])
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


def compare_answer(gold, payload):
    if gold["type"] != "answer":
        return "不应取数"
    if not same(gold["query"], payload.get("query")):
        return "查询条件不符"
    result = payload.get("result", {})
    rows = result.get("rows")
    # 「前三个」取满条数时同样标为截断，但要求的行都在，不算缺数据。
    cut = result.get("truncated") and len(rows or []) != gold["query"].get("limit")
    if not isinstance(rows, list) or cut or result.get("rowCount") != len(rows):
        return "结果不完整"
    actual, expected = result.get("rows"), gold["rows"]
    if not gold["query"].get("order_by") and isinstance(actual, list):

        def sorted_rows(rows):
            return sorted(rows, key=lambda r: json.dumps(canonical(r)))

        actual, expected = sorted_rows(actual), sorted_rows(expected)
    if not same(actual, expected) or not same(result.get("total"), gold.get("total")):
        return "数值不符"
    return "正确"


def score(gold, events):
    # 检查整轮中所有答案，防止末尾澄清或报错掩盖已展示的错误数字。
    executed = [e["payload"] for e in events if e["type"] == "answer"]
    if executed:
        checks = [compare_answer(gold, e) for e in executed]
        wrong = any(c in ("不应取数", "查询条件不符", "数值不符") for c in checks)
        if wrong:
            return "错误执行"
        if len(checks) != 1 or checks[0] != "正确" or any(e["type"] == "error" for e in events):
            return "待复核"
        return "正确"
    replies = [
        e
        for e in events
        if e["type"]
        in ("clarification", "out_of_scope", "dialogue", "error", "plan_proposed", "report")
    ]
    if any(e["type"] in ("node_done", "report") for e in events):
        return "待复核"
    if not replies or replies[-1]["type"] != gold["type"]:
        return "未命中"
    p = replies[-1]["payload"]
    if gold["type"] == "error":
        return "正确" if gold["code"] == p.get("code") else "未命中"
    labels = [o["label"] for o in p.get("options", [])]
    if gold.get("target") and gold["target"] not in labels[:3]:
        return "未命中"
    if set(labels).intersection(gold.get("forbidden", [])):
        return "误推"
    shown = " ".join(str(p.get(k, "")) for k in ("text", "question", "message"))
    return "正确" if all(s in shown for s in gold.get("contains", [])) else "未命中"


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
