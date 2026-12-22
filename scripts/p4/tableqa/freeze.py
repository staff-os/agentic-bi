"""固定 TableQA 外部测试样本。建模文件不含问句和标注，问数文件不含答案。"""

import hashlib
import json
import re
import sqlite3
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from validation import development_questions, normalize  # noqa: E402

REVISION = "46aff3e65ff5db1f90a4094a3c4c411f673b3a5c"
BUSINESS = "股|楼|地|房|收入|销售|产量|净利|市场|行业|估值|交易|成交|证券|融资|基金|债|银行|企业|价格|投资|资产|财务|保险|公司|利润|量价|成本|收益|营收|同比|业务|货币|增速|销量|毛利|EPS|PE|盈利|金额|万|亿|票房|涨跌|指数|业绩|发行|规模|回报|流量|市值|数据|分析|经济|评级|出口|进口|生产|订单|市盈率|增幅|环比|增长|占比|产品|目标价|行情|用户|利率|工业|信贷|资金|消费|产能|涨幅|采购|上市|贷款|项目|存款|运营|年报|持仓|财报|付款|增长率|成交量"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def lines(path):
    return [json.loads(x) for x in path.read_text(encoding="utf-8-sig").split("\n") if x.strip()]


def reference(g):
    # 只从竞赛的结构化标注构造只读查询，所有条件值均参数化。
    col = f"col_{g['sel'][0] + 1}"
    func = ["", "AVG", "MAX", "MIN", "COUNT", "SUM"][g["agg"][0]]
    expr = f"{func}({col})" if func else col
    conds = [f"col_{i + 1} {['>', '<', '=', '<>'][op]} ?" for i, op, _ in g["conds"]]
    join = [" AND ", " AND ", " OR "][g["cond_conn_op"]]
    suffix = " WHERE " + join.join(conds) if conds else ""
    return f"SELECT {expr} FROM Table_{g['table_id']}{suffix}", [v for _, _, v in g["conds"]]


def freeze(root):
    if (root / "freeze.json").exists():
        raise FileExistsError("请另建目录，已有冻结清单不能覆盖")
    pool, files = [], {}
    excluded = {normalize(q) for q in development_questions()}
    for split, base in [("final", "final-final_test"), ("test", "test-test")]:
        names = [base + ".tables.json", base + ".json", split + "-standard.json", base + ".db"]
        files.update({n: sha((root / n).read_bytes()) for n in names})
        tables = {t["id"]: t for t in lines(root / names[0])}
        questions, gold = [lines(root / n) for n in names[1:3]]
        db = sqlite3.connect((root / names[3]).as_uri() + "?mode=ro&immutable=1", uri=True)
        db.execute("PRAGMA trusted_schema=OFF")
        db.execute("PRAGMA query_only=ON")
        for idx, (q, g) in enumerate(zip(questions, gold, strict=True), 1):
            tid = g["table_id"]
            assert tid == q["table_id"] and re.fullmatch("[a-zA-Z0-9_]+", tid)
            t = tables[tid]
            if not t["title"].strip() or not re.search(BUSINESS, t["title"] + "".join(t["header"])):
                continue
            if len(g["sel"]) != 1 or (g["agg"][0] != 4 and t["types"][g["sel"][0]] != "real"):
                continue
            if normalize(q["question"]) in excluded or len(t["header"]) != len(t["types"]):
                continue
            sql, params = reference(g)
            values = [r[0] for r in db.execute(sql, params)]
            rows = db.execute(f"SELECT * FROM Table_{tid}").fetchall()
            if not rows or not all(len(r) == len(t["header"]) for r in rows):
                continue
            # 部分 SQLite REAL 列含缺失符号。不能在导入时擅自改成 0。
            if any(
                v is not None and tp == "real" and type(v) not in (int, float)
                for row in rows
                for v, tp in zip(row, t["types"])
            ):
                continue
            sample = f"{split}-{idx:04d}"
            pool.append(
                (sha(("p4-v1:" + sample).encode()), sample, t, q["question"], g, values, rows)
            )
    seen = [set() for _ in range(5)]
    out = {k: [] for k in ("schema", "questions", "gold", "records")}
    for _, sample, t, question, g, values, rows in sorted(pool):
        columns = [normalize(h) for h in t["header"]]
        signature = (
            columns[g["sel"][0]],
            g["agg"][0],
            g["cond_conn_op"],
            tuple(sorted((columns[i], op) for i, op, _ in g["conds"])),
        )
        family = (
            t["id"],
            normalize(t["title"]),
            normalize(question),
            str(signature),
            sha(json.dumps(rows, sort_keys=True).encode()),
        )
        if any(v in s for s, v in zip(seen, family)):
            continue
        for s, v in zip(seen, family):
            s.add(v)
        key = f"p{len(out['schema']) + 1:04d}"
        out["schema"].append(dict(key=key, title=t["title"], header=t["header"], types=t["types"]))
        out["questions"].append(dict(key=key, question=question))
        out["gold"].append(dict(key=key, sample=sample, sql=g, values=values))
        out["records"].append(dict(key=key, rows=rows))
        if len(out["schema"]) == 320:
            break
    print("符合业务及类型条件", len(pool), "排重后", len(out["schema"]))
    for name, items in out.items():
        data = "".join(json.dumps(item, ensure_ascii=False) + "\n" for item in items).encode()
        files[name + ".jsonl"] = sha(data)
        (root / (name + ".jsonl")).write_bytes(data)
    (root / "freeze.json").write_text(
        json.dumps(dict(revision=REVISION, hashes=files), indent=2), encoding="utf8"
    )


if __name__ == "__main__":
    freeze(Path(sys.argv[1]).resolve())
