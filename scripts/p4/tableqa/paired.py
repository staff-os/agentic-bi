"""比较同一份已冻结的前后评测。逐题输出只带公开编号，不含原始问句、账号或连接信息。"""

import csv
import json
import math
import sys
from collections import Counter
from pathlib import Path

from freeze import sha


def read(folder):
    with (folder / "audit.csv").open(encoding="utf-8-sig") as stream:
        rows = list(csv.DictReader(stream))
    items = {row["原题定位"]: row for row in rows}
    if len(items) != len(rows) or not rows:
        raise ValueError("题号重复或评测为空")
    return items


def change(a, b):
    if a == b:
        return "保持"
    if b == "correct":
        return "修正"
    if a == "correct":
        return "退化"
    if a.startswith("wrong") and not b.startswith("wrong"):
        return "拦截"
    if b.startswith("wrong") and not a.startswith("wrong"):
        return "新增错查"
    return "其他变化"


def exact_test(positive, negative):
    # 双侧精确配对检验仅作参考，同一领域的相近问法不一定相互独立。
    n = positive + negative
    total = sum(math.comb(n, i) for i in range(min(positive, negative) + 1))
    return min(1.0, 2 * total / (2**n))


def summary(rows):
    out = {"n": len(rows)}
    for arm in ("before", "after"):
        c = Counter(r[arm] for r in rows)
        wrong = sum(n for k, n in c.items() if k.startswith("wrong"))
        out[arm] = dict(
            distribution=dict(c),
            correct=c["correct"],
            wrong=wrong,
            accuracy=c["correct"] / len(rows),
            wrong_rate=wrong / len(rows),
            wrong_upper=(wrong + c["review"]) / len(rows),
        )
    for name, predicate in (
        ("accuracy", lambda x: x == "correct"),
        ("errors", lambda x: x.startswith("wrong")),
    ):
        diff = [int(predicate(r["after"])) - int(predicate(r["before"])) for r in rows]
        pos, neg = diff.count(1), diff.count(-1)
        out[name] = dict(gained=pos, lost=neg, delta=sum(diff) / len(rows), p=exact_test(pos, neg))
    return out


def pair(before, after):
    if sha((before / "questions.jsonl").read_bytes()) != sha(
        (after / "questions.jsonl").read_bytes()
    ):
        raise ValueError("两轮输入不一致")
    a, b = read(before), read(after)
    if a.keys() != b.keys():
        raise ValueError("两轮题号不一致")
    rows = []
    for source, left in a.items():
        right = b[source]
        if not all(left[col] == right[col] for col in ("编号", "目标操作")):
            raise ValueError("原题或标注不一致")
        old, new = left["联合推荐"], right["联合推荐"]
        rows.append(
            dict(
                id=left["编号"],
                source=source,
                op=left["目标操作"],
                before=old,
                after=new,
                change=change(old, new),
            )
        )
    report = {"all": summary(rows)}
    for key in sorted(set(r["op"] for r in rows)):
        report[key] = summary([r for r in rows if r["op"] == key])
    for key in sorted(set(r["source"].split("-")[0] for r in rows)):
        report[key] = summary([r for r in rows if r["source"].startswith(key + "-")])
    with (after / "paired.csv").open("w", encoding="utf-8-sig", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    (after / "paired.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2), encoding="utf8"
    )
    print(json.dumps(report["all"], ensure_ascii=False))


if __name__ == "__main__":
    pair(Path(sys.argv[1]), Path(sys.argv[2]))
