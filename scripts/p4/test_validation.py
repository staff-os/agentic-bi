"""只用临时结构化样例检查评测器，不生成业务成绩。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from run import check_pair, main, model_check
from validation import load_pack, paired_cost, score, summarize


def write_rows(path, rows):
    path.write_text("".join(json.dumps(row) + "\n" for row in rows), encoding="utf8")


def pack(folder, n=300):
    qs = [
        dict(
            id=str(i),
            source_id=str(i),
            family=str(i),
            question=f"结构校验夹具{i}",
            actor="ROLE",
            datasets=["d"],
        )
        for i in range(n)
    ]
    write_rows(folder / "cases.jsonl", qs)
    write_rows(
        folder / "gold.jsonl",
        [
            dict(id=str(i), reference="fixture", type="clarification", target="金额")
            for i in range(n)
        ],
    )
    (folder / "excluded.txt").write_text("历史用例\n", encoding="utf8")
    context = dict(
        snapshot="test",
        source="test",
        reviewer="test",
        as_of="test",
        scope="test",
        steward="ROLE",
        business_data=True,
        independently_reviewed=True,
    )
    (folder / "context.json").write_text(json.dumps(context), encoding="utf8")
    return qs


class InputTests(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)

    def test_minimum(self):
        pack(self.folder, 299)
        with self.assertRaisesRegex(ValueError, "不足"):
            load_pack(self.folder)
        pack(self.folder)
        self.assertEqual(load_pack(self.folder)[2]["count"], 300)

    def test_independence(self):
        questions = pack(self.folder)
        for column, word in (
            ("question", "结构校验夹具 ０？"),
            ("family", "0"),
            ("source_id", "0"),
            ("question", "上周 GMV"),
            ("question", "历史用例"),
            ("question", "上月实付金额"),
            ("question", "上周配件费一共多少？"),
            ("question", "昨天发了多少运单"),
            ("question", "上周按大区、渠道拆开"),
        ):
            with self.subTest(column=column, word=word):
                row = dict(questions[-1], **{column: word})
                write_rows(self.folder / "cases.jsonl", questions[:-1] + [row])
                with self.assertRaisesRegex(ValueError, "重复"):
                    load_pack(self.folder)

    def test_reject_leaked_label(self):
        questions = pack(self.folder)
        questions[0]["gold"] = "金额"
        write_rows(self.folder / "cases.jsonl", questions)
        with self.assertRaisesRegex(ValueError, "答案"):
            load_pack(self.folder)

    def test_reject_relabeling_before_connecting(self):
        pack(self.folder)
        with patch("sys.argv", ["run", "freeze", str(self.folder)]):
            main()
        path = self.folder / "gold.jsonl"
        path.write_text(path.read_text(encoding="utf8") + "\n", encoding="utf8")
        with patch("sys.argv", ["run", "run", str(self.folder), "--ports", "1", "2"]):
            with self.assertRaisesRegex(ValueError, "冻结"):
                main()

    def test_check_modes(self):
        class Service:
            def call(self, method, path):
                return {"mode": "ACTIVE", "version": 1}

        with self.assertRaisesRegex(ValueError, "开关"):
            check_pair({(1, "S"): Service()}, (1, 2), "S", {}, False)


class ScoringTests(unittest.TestCase):
    def setUp(self):
        self.query = dict(version="semq/v1", metrics=[{"metric": "pay"}])
        self.rows = [{"store": "A", "pay": 12}, {"store": "B", "pay": 24}]
        self.gold = dict(type="answer", query=self.query, rows=self.rows)
        self.response = dict(
            type="answer",
            payload=dict(query=self.query, result=dict(rows=list(reversed(self.rows)), rowCount=2)),
        )

    def test_exact_rows_and_conditions(self):
        self.assertEqual(score(self.gold, [self.response]), "正确")
        self.response["payload"]["query"] = dict(self.query, filters={"field": "city"})
        self.assertEqual(score(self.gold, [self.response]), "错误执行")

    def test_duplicate_join_and_unexpected_execution(self):
        self.response["payload"]["result"]["rows"] = [self.rows[0], self.rows[0]]
        self.assertEqual(score(self.gold, [self.response]), "错误执行")
        self.assertEqual(
            score(
                dict(type="clarification"), [self.response, dict(type="clarification", payload={})]
            ),
            "错误执行",
        )

    def test_ordered_results(self):
        self.query["order_by"] = [{"metric": "pay", "direction": "asc"}]
        self.assertEqual(score(self.gold, [self.response]), "错误执行")

    def test_truncation_is_not_a_pass(self):
        self.response["payload"]["result"]["rowCount"] = 21
        self.assertEqual(score(self.gold, [self.response]), "待复核")
        report = summarize({"a": "正确", "b": "待复核", "c": "错误执行", "d": "运行失败"})
        self.assertEqual(report["accuracy"], 0.25)
        self.assertIsNone(report["wrong_execution_rate"])
        self.assertEqual(report["wrong_rate_bounds"], [0.25, 0.75])

    def test_top_rows_are_complete(self):
        self.query["limit"] = 2
        self.query["order_by"] = [{"field": "pay", "desc": False}]
        result = self.response["payload"]["result"]
        result.update(rows=self.rows, truncated=True)
        self.assertEqual(score(self.gold, [self.response]), "正确")
        self.query["limit"] = 3
        self.assertEqual(score(self.gold, [self.response]), "待复核")

    def test_clarification(self):
        actual = [dict(type="clarification", payload=dict(options=[{"label": "金额"}]))]
        self.assertEqual(score(dict(type="clarification", forbidden=["金额"]), actual), "误推")
        self.assertEqual(score(dict(type="clarification", target="金额"), actual), "正确")
        self.assertEqual(
            score(
                dict(type="error", code="PERMISSION_DENIED"),
                [dict(type="error", payload={"code": "INTERNAL"})],
            ),
            "未命中",
        )


class AdminTests(unittest.TestCase):
    def test_composite_key(self):
        keys = [dict(baseColumn=c, lookupColumn=c) for c in ("org", "shop")]
        expected = dict(
            reference="db",
            grain="line",
            fields={"amount": "金额"},
            relations=[dict(table="stores", keys=keys)],
        )
        actual = dict(
            grain="line",
            fields=[dict(key="amount", name="金额")],
            relations=[dict(table="stores", keys=keys[1:], status="READY")],
        )
        result = model_check(expected, actual)
        self.assertEqual((result["unexpected_links"], result["missing_links"]), (1, 1))
        actual["relations"][0]["keys"] = list(reversed(keys))
        self.assertEqual(model_check(expected, actual)["correct_links"], 1)

    def test_maintenance(self):
        item = dict(
            mode="manual",
            operator="A",
            accepted=True,
            period="W1",
            task="change",
            edit=60,
            approval=10,
            review=20,
            rework=10,
            wait=1700,
        )
        with self.assertRaises(ValueError):
            paired_cost([item])
        cost = paired_cost([item, dict(item, mode="assisted", edit=10, wait=5000)])
        self.assertEqual(cost["saving"], 0.5)
        self.assertEqual(cost["assisted"]["active_seconds"], 50)
        self.assertIsNone(paired_cost([]))


if __name__ == "__main__":
    unittest.main()
