"""按同一题号对齐同题多模型结果，保留分类、实体提取和取数记录之间的区别。"""

import csv
import json
import sys
from collections import Counter
from pathlib import Path
from itertools import combinations

from freeze import lines, sha
from paired import change, exact_test, read

ARMS = ("before", "after", "second", "flash")


def align(folder, source, guarded):
    manifest = json.loads((source / "freeze.json").read_text(encoding="utf8"))
    titles = {s["key"]: bool(s["title"].strip()) for s in lines(source / "schema.jsonl")}
    rows = {}
    for arm in ARMS:
        run = folder / ("guard-" + arm if guarded and arm != "before" else arm)
        if sha((run / "questions.jsonl").read_bytes()) != manifest["hashes"]["questions.jsonl"]:
            raise ValueError("运行题目与冻结清单不一致")
        predictions = {r["key"]: r for r in lines(run / "answers.jsonl") if r["arm"] == "active"}
        records = read(run)
        if len(records) != len(titles) or set(predictions) != set(titles):
            raise ValueError("存在未回答或未核对的题目")
        for sid, item in records.items():
            key = item["编号"]
            row = rows.setdefault(
                sid, dict(key=key, source=sid, op=item["目标操作"], titled=titles[key])
            )
            if key != row["key"] or item["目标操作"] != row["op"]:
                raise ValueError("两次执行的题号或标注不一致")
            pred = predictions[key]
            calls = pred.get("calls", [])
            row[arm] = item["联合推荐"]
            row[arm + "_calls"] = len(calls)
            row[arm + "_blocked"] = bool(pred["payload"].get("safety"))
            row[arm + "_semantic"] = sum(c not in ("route", "transport-error") for c in calls)
            row[arm + "_failed"] = calls.count("transport-error")
            row[arm + "_model"] = pred["payload"].get("source") == "table-model"
            if arm != "before":
                row[arm + "_change"] = change(row["before"], row[arm])
    return list(rows.values())


def summarize(rows, arm):
    count = Counter(r[arm] for r in rows)
    hits = count["correct"]
    wrong = sum(n for k, n in count.items() if k.startswith("wrong"))
    before_clarify = [r for r in rows if r["before"] == "clarification"]
    clear_wrong = sum(r[arm].startswith("wrong") for r in before_clarify)
    changed = Counter(change(r["before"], r[arm]) for r in rows)
    fixed = sum(r["before"].startswith("wrong") and not r[arm].startswith("wrong") for r in rows)
    return dict(
        n=len(rows),
        correct=hits,
        wrong=wrong,
        clarification=count["clarification"],
        other=len(rows) - hits - wrong - count["clarification"],
        review=count["review"],
        blocked=sum(r[arm + "_blocked"] for r in rows),
        model_calls=sum(r[arm + "_calls"] for r in rows),
        semantic_calls=sum(r[arm + "_semantic"] for r in rows),
        failed=sum(r[arm + "_failed"] for r in rows),
        model_answers=sum(r[arm + "_model"] for r in rows),
        model_correct=sum(r[arm + "_model"] and r[arm] == "correct" for r in rows),
        lost=changed["退化"],
        fixed=fixed,
        new_errors=changed["新增错查"],
        resolved=sum(r[arm] == "correct" for r in before_clarify),
        misresolved=clear_wrong,
        accuracy_p=exact_test(changed["修正"], changed["退化"]),
        wrong_p=exact_test(fixed, changed["新增错查"]),
        distribution=count,
    )


def compare(rows):
    pairs = {}
    for first, second in combinations(ARMS[1:], 2):
        a = sum(r[first] == "correct" and r[second] != "correct" for r in rows)
        b = sum(r[second] == "correct" and r[first] != "correct" for r in rows)
        pairs[first + "-" + second] = dict(first_only=a, second_only=b, paired_p=exact_test(a, b))
    return dict(arms={arm: summarize(rows, arm) for arm in ARMS}, pairs=pairs)


def main(base, old, extended, guarded=False):
    prefix = "guard-" if guarded else ""
    groups = {}
    complete = []
    for group, source in (
        ("old", old),
        ("extended", extended),
        ("fresh", base / "fresh"),
        ("replica", base / "replica"),
    ):
        groups[group] = align(base / group, source, guarded and group != "replica")
        for r in groups[group]:
            r["group"] = group
        complete.extend(groups[group])
    groups["regression"] = groups["old"] + groups["extended"]
    for titled in (True, False):
        groups["titled" if titled else "untitled"] = [
            r for r in groups["fresh"] if r["titled"] == titled
        ]
    for part in ("val", "train"):
        groups["fresh_" + part] = [r for r in groups["fresh"] if r["source"].startswith(part + "-")]
    for group in ("regression", "fresh", "replica"):
        for op in {r["op"] for r in groups[group]}:
            groups[group + "_" + op] = [r for r in groups[group] if r["op"] == op]
    if len({r["source"] for r in complete}) != len(complete):
        raise ValueError("发现跨组题号重复")
    results = {k: compare(v) for k, v in groups.items() if v}
    with (base / (prefix + "paired.csv")).open("w", encoding="utf-8-sig", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=list(complete[0]))
        writer.writeheader()
        writer.writerows(complete)
    (base / (prefix + "metrics.json")).write_text(
        json.dumps(results, ensure_ascii=False, indent=2), encoding="utf8"
    )
    for k in ("regression", "fresh", "replica"):
        for arm, v in results[k]["arms"].items():
            print(k, arm, v["n"], v["correct"], v["wrong"], v["clarification"], v["review"])


if __name__ == "__main__":
    for guarded in (False, True):
        main(*(Path(arg).resolve() for arg in sys.argv[1:]), guarded=guarded)
