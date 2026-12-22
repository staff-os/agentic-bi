"""从两份从未用于本项目开发的外部划分中留出独立题，优先 val，不显示题目和答案。"""

import json
import re
import sqlite3
import sys
from collections import Counter
from pathlib import Path

from freeze import BUSINESS, REVISION, development_questions, lines, normalize, reference, sha


def signature(t, g):
    columns = [normalize(h) for h in t["header"]]
    return (
        columns[g["sel"][0]],
        g["agg"][0],
        g["cond_conn_op"],
        tuple(sorted((columns[i], op) for i, op, _ in g["conds"])),
    )


def identity(t, q, g, rows):
    return (
        g["table_id"],
        normalize(t["title"]) or normalize("|".join(t["header"])),
        normalize(q),
        signature(t, g),
        sha(json.dumps(rows, sort_keys=True).encode()),
    )


def freeze(root, old, previous=None, initial=None):
    if (root / "freeze.json").exists():
        raise FileExistsError("已有冻结清单")
    seen = [set() for _ in range(5)]
    for earlier in filter(None, [old, previous, initial]):
        for t, q, g, r in zip(
            *(
                lines(earlier / (name + ".jsonl"))
                for name in ("schema", "questions", "gold", "records")
            ),
            strict=True,
        ):
            for s, v in zip(seen, identity(t, q["question"], g["sql"], r["rows"])):
                s.add(v)
    seen[2].update(map(normalize, development_questions()))
    files = {}
    out = {k: [] for k in ("schema", "questions", "gold", "records")}
    by_split = Counter()
    partitions = [("val", True), ("train", True)]
    if previous:
        partitions += [("val", False), ("train", False)]
    if initial:
        partitions += [("test", False), ("final", False)]
    for split, titled in partitions:
        base = {"test": "test-test", "final": "final-final_test"}.get(split, split)
        for suffix in (".db", ".json", ".tables.json"):
            name = base + suffix
            files[name] = sha((root / name).read_bytes())
        tables = {r["id"]: r for r in lines(root / (base + ".tables.json"))}
        db = sqlite3.connect((root / (base + ".db")).as_uri() + "?mode=ro&immutable=1", uri=True)
        db.execute("pragma trusted_schema=off")
        samples = lines(root / (base + ".json"))
        if split != base:
            name = split + "-standard.json"
            files[name] = sha((root / name).read_bytes())
            for question, sql in zip(samples, lines(root / name), strict=True):
                assert question["table_id"] == sql["table_id"]
                question["sql"] = sql
        questions = enumerate(samples, 1)
        salt = "p5bc-v2" if initial else "p5bc-v1" if previous else "p5-v1"
        for idx, q in sorted(questions, key=lambda x: sha(f"{salt}:{split}:{x[0]}".encode())):
            if len(out["schema"]) >= 320:
                break
            tid = q["table_id"]
            if not re.fullmatch("[a-zA-Z0-9_]+", tid):
                raise ValueError("表编号无效")
            t = tables[tid]
            g = dict(q["sql"], table_id=tid)
            if (
                tid in seen[0]
                or bool(t["title"].strip()) != titled
                or (
                    not titled
                    and (
                        not re.search(
                            "收入|成本|费用|基金|营业|价格|产量|股|交易|面积|销量|销售|市值|成交|票房|金额|经营|公司|出口|产值|利润|资产|采购|投资|增长率|债|市场|营收|库存|零售|经费|产能|预算|工业|贷款|保险|税|利润|订单|金额|净值|货币|租金|支出|工资|同比|产出|发行|产销|产地|财政|银行|商品|企业|支出|收费|批发|产量|产品|资金|补贴|单价|支出|数量|万|亿",
                            "".join(t["header"]),
                        )
                        or re.search(
                            "姓名|身份证|电话|手机号|住址|个人|考号|学生|学号|家庭|出生日期|证件|邮箱|联系人|工资|薪酬",
                            "".join(t["header"]),
                        )
                    )
                )
                or (titled and not re.search(BUSINESS, t["title"] + "".join(t["header"])))
            ):
                continue
            if len(g["sel"]) != 1 or (g["agg"][0] != 4 and t["types"][g["sel"][0]] != "real"):
                continue
            rows = db.execute(f"select * from Table_{tid}").fetchall()
            if (
                not rows
                or len(t["header"]) != len(t["types"])
                or any(len(r) != len(t["types"]) for r in rows)
            ):
                continue
            if any(
                v is not None and tp == "real" and type(v) not in (float, int)
                for row in rows
                for v, tp in zip(row, t["types"])
            ):
                continue
            ids = identity(t, q["question"], g, rows)
            if any(v in s for s, v in zip(seen, ids)):
                continue
            for s, v in zip(seen, ids):
                s.add(v)
            key = f"p{len(out['schema']) + 1:04d}"
            values = [r[0] for r in db.execute(*reference(g))]
            out["schema"].append(
                dict(key=key, title=t["title"], header=t["header"], types=t["types"])
            )
            out["questions"].append(dict(key=key, question=q["question"]))
            out["gold"].append(dict(key=key, sample=f"{split}-{idx:05d}", sql=g, values=values))
            out["records"].append(dict(key=key, rows=rows))
            by_split[split] += 1
        db.close()
    print("候选题", len(out["schema"]))
    # 首轮仍要求至少 300 道。追加独立验证使用排重后余下的所有合格题。
    assert len(out["schema"]) >= (200 if initial else 300)
    for name, items in out.items():
        data = "".join(json.dumps(v, ensure_ascii=False) + "\n" for v in items).encode()
        files[name + ".jsonl"] = sha(data)
        (root / (name + ".jsonl")).write_bytes(data)
    print(
        by_split,
        len(out["schema"]),
        sum(len(r["rows"]) for r in out["records"]),
        files["questions.jsonl"],
    )
    (root / "freeze.json").write_text(
        json.dumps(dict(revision=REVISION, hashes=files, counts=by_split), indent=2),
        encoding="utf8",
    )


if __name__ == "__main__":
    freeze(
        Path(sys.argv[1]).resolve(),
        Path(sys.argv[2]),
        Path(sys.argv[3]) if len(sys.argv) > 3 else None,
        Path(sys.argv[4]) if len(sys.argv) > 4 else None,
    )
