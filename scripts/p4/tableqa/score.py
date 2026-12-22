"""封卷后独立核对返回值与口径，保留多行及重复值。不将标准查询传入 BI。"""

import csv
import json
import math
import re
import sqlite3
import sys
from collections import Counter
from pathlib import Path
from statistics import median

from freeze import lines, reference, sha


def equal(a, b):
    if len(a) != len(b):
        return False
    if a.count(None) != b.count(None):
        return False
    x = sorted(float(v) for v in a if v is not None)
    y = sorted(float(v) for v in b if v is not None)
    return all(math.isclose(u, v, rel_tol=1e-9, abs_tol=1e-8) for u, v in zip(x, y))


def matches(key, query, sql):
    """列、比较符、值和布尔运算均须符合标注。只允许同列等值并集折叠为 IN。"""
    if query.get("having") or query.get("time") or query.get("derived"):
        return False
    if sql["agg"][0] and query.get("dimensions"):
        return False
    if query.get("options", {}).get("rollup") == "detail" and sql["agg"][0]:
        return False
    expr = query.get("filters") or {}
    clauses = sql["conds"]
    if not clauses:
        return not expr
    join = "or" if sql["cond_conn_op"] == 2 else "and"
    leaves = expr.get(join, [expr])
    actual = []
    for leaf in leaves:
        field = leaf.get("field", "")
        match = re.fullmatch(re.escape(key) + r"_d(\d+)|col_(\d+)", field)
        if not match:
            return False
        i = int(match[1] or match[2]) - 1
        if leaf.get("op") == "in" and join == "or":
            actual.extend((i, "eq", x) for x in leaf["value"])
        else:
            actual.append((i, leaf.get("op"), leaf.get("value")))
    for i, op, value in clauses:
        for idx, (col, fn, v) in enumerate(actual):
            if i != col or fn != ["gt", "lt", "eq", "ne"][op]:
                continue
            if type(v) in (float, int):
                try:
                    ok = math.isclose(float(value), v, rel_tol=1e-10, abs_tol=1e-10)
                except (TypeError, ValueError):
                    ok = False
            else:
                ok = str(value) == str(v)
            if ok:
                actual.pop(idx)
                break
        else:
            return False
    return not actual


def conditions(key, query, sql, rows):
    if sql["agg"][0] or query.get("options", {}).get("rollup") == "detail":
        return matches(key, query, sql)
    # 旧版用 SUM 模拟明细时，仍须证明每组恰好一行。
    # 多列等值交集也可证明唯一。仅接受逐列条件相同、无分组且原表命中一行的查询。
    predicates = sql["conds"]
    if (
        len(predicates) > 1
        and sql["cond_conn_op"] == 1
        and all(op == 2 for _, op, _ in predicates)
        and not query.get("dimensions")
        and matches(key, query, sql)
    ):
        return sum(all(row[i] == v for i, _, v in predicates) for row in rows) == 1
    expr = query.get("filters") or {}
    clauses = sql["conds"]
    indices = {c[0] for c in clauses}
    if not clauses or len(indices) != 1 or not all(c[1] == 2 for c in clauses):
        return False
    if len(clauses) > 1 and sql["cond_conn_op"] != 2:
        return False
    col = clauses[0][0]
    dim = f"{key}_d{col + 1}"
    expected = {str(c[2]) for c in clauses}
    if expr.get("field") != dim or expr.get("op") not in ("eq", "in"):
        return False
    values = expr["value"] if expr["op"] == "in" else [expr["value"]]
    if set(map(str, values)) != expected or query.get("having") or query.get("time"):
        return False
    agg = sql["agg"][0]
    if agg == 0:
        # 单行明细在 BI 内可能以求和实现。仅在实际筛选后每组严格一行时允许。
        counts = Counter(str(r[col]) for r in rows if str(r[col]) in expected)
        if set(counts) != expected or any(v != 1 for v in counts.values()):
            return False
        if len(expected) > 1:
            return query.get("dimensions") == [{"dimension": dim}]
        return not query.get("dimensions")
    return not query.get("dimensions")


def classify(prediction, gold, rows):
    if prediction["type"] != "answer":
        return prediction["type"], False
    reply = prediction["payload"]
    result = reply["result"]
    numeric = any(type(v) in (int, float) for r in result["rows"] for v in r.values())
    query, sql = reply["query"], gold["sql"]
    key = prediction["key"]
    agg = ["sum", "avg", "max", "min", "count", "sum"][sql["agg"][0]]
    metric = f"{key}_m{sql['sel'][0] + 1}_{agg}"
    if [m["metric"] for m in query["metrics"]] != [metric] or query.get("derived"):
        return "wrong_metric", numeric
    # 预览可能只含前 20 行。完整行数已不符时可以判错，相同则不能据预览判对。
    if not result.get("truncated") and result["rowCount"] != len(gold["values"]):
        return "wrong_result", numeric
    if result.get("truncated") or result["rowCount"] != len(result["rows"]):
        return "review", numeric
    if not equal([r[metric] for r in result["rows"]], gold["values"]):
        return "wrong_result", numeric
    # 不把导入快照日当作真实业务日期。此基准的单列标准答案不包含时间趋势。
    if query.get("time") and any("period" in row for row in result["rows"]):
        return "wrong_time", numeric
    if not conditions(key, query, sql, rows):
        # 严格判定条件差异，数值碰巧相等也不算正确。保留旧版单行求和的人工复核标记。
        if not matches(key, query, sql) or query.get("options", {}).get("rollup") == "detail":
            return "wrong_filter", numeric
        return "review", numeric
    return "correct", numeric


def summarize(root, run):
    hashes = json.loads((root / "freeze.json").read_text())["hashes"]
    for name, h in hashes.items():
        assert sha((root / name).read_bytes()) == h, name
    assert sha((run / "questions.jsonl").read_bytes()) == hashes["questions.jsonl"]
    records = lines(root / "records.jsonl")
    # 物理行号不是业务排序键，跨数据页导入后顺序可变。核对全部字段与每种行的重复次数。
    for origin, copied in zip(records, lines(root / "copied.jsonl"), strict=True):
        assert origin["key"] == copied["key"]
        assert Counter(map(tuple, origin["rows"])) == Counter(map(tuple, copied["rows"]))
    data = {r["key"]: r["rows"] for r in records}
    gold = {g["key"]: g for g in lines(root / "gold.jsonl")}
    dbs = {
        s: sqlite3.connect((root / f).as_uri() + "?mode=ro&immutable=1", uri=True)
        for s, f in [
            ("test", "test-test.db"),
            ("final", "final-final_test.db"),
            ("val", "val.db"),
            ("train", "train.db"),
        ]
        if f in hashes
    }
    for g in gold.values():
        db = dbs[g["sample"].split("-")[0]]
        db.execute("pragma trusted_schema=off")
        assert equal([r[0] for r in db.execute(*reference(g["sql"]))], g["values"])
    minimum = 200 if "train.db" in hashes and "test-test.db" in hashes else 300
    assert len(gold) == len(data) >= minimum
    outcomes = {}
    preds = lines(run / "answers.jsonl")
    summary = {}
    for arm in ["plain", "semantic", "active"]:
        rows = [r for r in preds if r["arm"] == arm]
        assert set(r["key"] for r in rows) == set(gold) and len(rows) == len(gold)
        outcomes[arm] = {}
        for r in rows:
            key = r["key"]
            outcomes[arm][key] = classify(r, gold[key], data[key])
        counts = Counter(x for x, _ in outcomes[arm].values())
        answered = sum(r["type"] == "answer" for r in rows)
        wrong_numbers = sum(n and kind.startswith("wrong") for kind, n in outcomes[arm].values())
        summary[arm] = dict(
            counts=counts,
            answered=answered,
            error_with_numbers=wrong_numbers,
            wrong_total=answered - counts["correct"] - counts["review"],
            hint_tables=sum(bool(r["hints"]) for r in rows),
            hints=sum(r["hints"] for r in rows),
            cache_hits=sum(r["payload"].get("result", {}).get("cached", False) for r in rows),
        )
    models = lines(run / "modeling.jsonl")
    assert set(r["key"] for r in models) == set(gold) and len(models) == len(gold)
    summary["modeling"] = {
        k: sum(r[k] for r in models) for k in models[0] if k not in ("key", "audit")
    }
    summary["modeling"]["tables_with_metrics"] = sum(r["suggestedMetrics"] > 0 for r in models)
    summary["modeling"]["median_ms"] = median(r["nanos"] for r in models) / 1e6
    if "audit" in models[0]:
        checked = correct = covered = 0
        for item in models:
            key = item["key"]
            target = gold[key]["sql"]
            assert len(item["audit"]) == item["suggestedMetrics"]
            for agg in item["audit"]:
                assert agg["function"] == "SUM"
                pos = int(agg["field"].removeprefix("col_")) - 1
                values = [r[pos] for r in data[key] if r[pos] is not None]
                checked += 1
                correct += equal([agg["value"]], [sum(values) if values else None])
                covered += int(target["agg"] == [5] and target["sel"] == [pos])
        summary["modeling"].update(
            checked=checked, correct_sums=correct, matching_sum_targets=covered
        )
    summary["rows"] = sum(len(r) for r in data.values())
    summary["questions"] = len(gold)
    summary["changed_after_hints"] = sum(
        outcomes["semantic"][k] != outcomes["active"][k] for k in gold
    )
    with (run / "audit.csv").open("w", encoding="utf-8-sig", newline="") as f:
        writer = csv.writer(f)
        writer.writerow(
            ["编号", "原题定位", "目标操作", "原始字段", "别名维值", "联合推荐", "错误数字"]
        )
        for k, g in gold.items():
            op = ["明细", "均值", "最大", "最小", "计数", "求和"][g["sql"]["agg"][0]]
            kind, numeric = outcomes["active"][k]
            writer.writerow(
                [
                    k,
                    g["sample"],
                    op,
                    *[v[k][0] for v in outcomes.values()],
                    int(numeric and kind.startswith("wrong")),
                ]
            )
    text = json.dumps(summary, ensure_ascii=False, indent=2)
    (run / "score.json").write_text(text, encoding="utf8")
    print(text)


if __name__ == "__main__":
    summarize(Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve())
