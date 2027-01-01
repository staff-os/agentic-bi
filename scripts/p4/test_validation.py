"""只用临时结构化样例检查评测器，不生成业务成绩。"""

import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from run import check_switches, complete, main, model_check
from validation import (
    admission,
    grouped,
    interval,
    load_pack,
    paired_cost,
    picking,
    rate,
    score,
    summarize,
    validate_gold,
)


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

    def test_dataset_is_optional(self):
        questions = pack(self.folder)
        questions[0]["datasets"] = []
        questions[1]["department"] = "财务"
        write_rows(self.folder / "cases.jsonl", questions)
        self.assertEqual(load_pack(self.folder)[0]["0"]["datasets"], [])

    def test_answer_labels(self):
        good = dict(type="answer", reference="日报", period=["2026-12-14", "2026-12-14"], rows=[[1]])
        validate_gold(good)
        validate_gold(dict(good, period=None, rows=[]))
        for change, word in (
            (dict(period=["2026-12-15", "2026-12-14"]), "日期"),
            (dict(period=["2026-13-01", "2026-13-02"]), "日期"),
            (dict(period=["20261214", "20261214"]), "日期"),
            (dict(rows=[[1], [1, 2]]), "列不一致"),
            (dict(rows=[[]]), "为空"),
            (dict(rows=None), "结果行"),
            (dict(match="top"), "比较方式"),
            (dict(match="detail", rows=[["A"]]), "整数"),
            (dict(match="first", rows=[[1], [2]]), "一行"),
            (dict(decimals=[2, 2]), "小数"),
            (dict(query={"metrics": []}), "语义查询"),
            (dict(reference=" "), "依据"),
        ):
            with self.subTest(change=change):
                with self.assertRaisesRegex(ValueError, word):
                    validate_gold(dict(good, **change))
        del good["period"]
        with self.assertRaisesRegex(ValueError, "日期"):
            validate_gold(good)


class ScoringTests(unittest.TestCase):
    def setUp(self):
        self.query = dict(version="semq/v1", metrics=[{"metric": "pay"}])
        self.rows = [{"store": "A", "pay": 12}, {"store": "B", "pay": 24}]
        self.gold = dict(type="answer", period=None, query=self.query, rows=self.rows)
        self.response = dict(
            type="answer",
            payload=dict(query=self.query, result=dict(rows=list(reversed(self.rows)), rowCount=2)),
        )

    def test_exact_rows_and_conditions(self):
        self.assertEqual(score(self.gold, [self.response]), "正确")
        # 数字碰巧相同不算通过，由人工判断条件是否等价。
        self.response["payload"]["query"] = dict(self.query, filters={"field": "city"})
        self.assertEqual(score(self.gold, [self.response]), "待复核")
        self.response["payload"]["result"]["rows"] = [self.rows[0], {"store": "B", "pay": 25}]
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

    def test_numeric_contract_rejects_wrong_values_units_and_hidden_scope(self):
        from copy import deepcopy

        self.gold["result_contract"] = dict(
            datasets=["sales"],
            columns=dict(store=dict(role="dimension", unit=None), pay=dict(role="metric", unit="CNY")),
        )
        columns = [dict(name=k, **v) for k, v in self.gold["result_contract"]["columns"].items()]
        result = self.response["payload"]["result"]
        result.update(status="ok", columns=columns, lineage=dict(datasets=["sales"]))
        self.response["payload"]["dataset"] = dict(key="sales")
        columns[0]["unit"] = ""
        validate_gold(dict(self.gold, reference="独立核对演练"))
        self.assertEqual(score(self.gold, [self.response]), "正确")
        for key, change, expected in (
            ("rows", [{"store": "A", "pay": 12.01}, {"store": "B", "pay": 24}], "错误执行"),
            ("rows", [{"store": "A", "pay": "12"}, {"store": "B", "pay": 24}], "错误执行"),
            ("columns", [columns[0], dict(columns[1], unit="USD")], "错误执行"),
            ("columns", [columns[0], dict(columns[1], name="unrelated")], "待复核"),
            ("lineage", dict(datasets=["warehouse_private"]), "错误执行"),
            ("lineage", dict(datasets=["sales", "warehouse_private"]), "错误执行"),
            ("lineage", {}, "待复核"),
            ("truncated", True, "待复核"),
        ):
            with self.subTest(key=key, change=change):
                actual = deepcopy(self.response)
                actual["payload"]["result"][key] = change
                actual["payload"]["query"] = dict(self.query, limit=2)
                self.assertEqual(score(self.gold, [actual]), expected)

    def test_numeric_contract_binds_filters_and_rollup_even_if_values_match(self):
        self.gold["result_contract"] = dict(
            datasets=["sales"],
            columns=dict(store=dict(role="dimension", unit=None), pay=dict(role="metric", unit="CNY")),
        )
        self.gold["query"] = dict(self.query, options={"rollup": "total"}, filters={"field": "city"})
        result = self.response["payload"]["result"]
        result.update(status="ok", lineage=dict(datasets=["sales"]), columns=[
            dict(name="store", role="dimension"), dict(name="pay", role="metric", unit="CNY")])
        self.response["payload"]["query"] = dict(self.query, options={"rollup": "total"})
        self.assertEqual(score(self.gold, [self.response]), "错误执行")
        self.response["payload"]["query"] = dict(self.gold["query"], options={"rollup": "detail"})
        self.assertEqual(score(self.gold, [self.response]), "错误执行")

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


class StatisticsTests(unittest.TestCase):
    def test_sample_sizes_in_the_plan(self):
        """方案第 3.4 节的样本量。"""
        for n, errors, target in ((59, 0, 0.95), (93, 1, 0.95), (124, 2, 0.95), (149, 0, 0.98)):
            with self.subTest(n=n):
                self.assertGreaterEqual(rate(n - errors, n)["lower95"], target)
                self.assertLess(rate(n - 1 - errors, n - 1)["lower95"], target)
        self.assertLessEqual(rate(0, 299)["upper95"], 0.01)
        self.assertGreater(rate(0, 298)["upper95"], 0.01)

    def test_interval(self):
        low, high = interval(8, 10)
        self.assertAlmostEqual(low, 0.44390, 4)
        self.assertAlmostEqual(high, 0.97479, 4)
        self.assertEqual(interval(0, 5)[0], 0)
        self.assertEqual(interval(5, 5)[1], 1)

    def test_unresolved_widens_the_range(self):
        known, unknown = rate(0, 100), rate(0, 100, 3)
        self.assertGreater(unknown["upper95"], known["upper95"])
        self.assertIsNone(rate(0, 0))

    def test_groups_and_picks(self):
        cases = {
            "a": dict(datasets=[], department="财务"),
            "b": dict(datasets=["d"]),
            "c": dict(datasets=[], department="财务"),
        }
        answers = {
            "a": dict(type="answer"),
            "b": dict(type="answer"),
            "c": dict(type="clarification"),
        }
        results = dict(a="正确", b="错误执行", c="错误执行")
        groups = grouped(cases, answers, results)
        self.assertEqual(
            set(groups["by_kind"]),
            {"应回答，不指定数据集", "应回答，指定数据集", "应反问，不指定数据集"},
        )
        self.assertEqual(groups["by_department"]["财务"]["questions"], 2)
        picks = picking(results, {"a": "x", "c": "y"})
        self.assertEqual((picks["picked"], picks["wrong_execution"]), (2, 1))
        self.assertEqual(picks["accuracy"]["rate"], 0.5)
        self.assertIsNone(picking(results, {})["accuracy"])

    def test_admission_keeps_totals_only(self):
        cases = {"a": dict(question="上周退款多少？"), "b": dict(question="本月押金")}
        results = dict(a="正确", b="待复核")
        found = admission(cases, picking(results, {"a": "x", "b": "y"}))
        self.assertEqual((found["total"], found["failed"], found["wrong"]), (2, 1, 0))
        self.assertEqual(set(found), {"reference", "total", "failed", "wrong"})
        # 编号、顺序和标点不影响摘要，换题才算另一套。
        again = {"x": dict(question="本月押金"), "y": dict(question="上周退款多少")}
        nothing = picking(results, {})
        self.assertEqual(admission(again, nothing)["reference"], found["reference"])
        again["y"]["question"] = "上周退款金额"
        self.assertNotEqual(admission(again, nothing)["reference"], found["reference"])
        self.assertEqual(admission(again, nothing)["total"], 0)


class RunTests(unittest.TestCase):
    def test_only_the_chosen_switch_differs(self):
        class Service:
            def __init__(self, hints, choice):
                self.modes = {
                    "/semantic/hint-proposals": dict(
                        mode=hints, version=1, active=dict(concepts=[])
                    ),
                    "/semantic/dataset-choice": dict(mode=choice, revision=1),
                }

            def call(self, method, path):
                return self.modes[path]

        def check(vary, first, second):
            clients = {(1, "S"): Service(*first), (2, "S"): Service(*second)}
            return check_switches(clients, (1, 2), "S", vary)

        self.assertTrue(check("hints", ("OFF", "OFF"), ("ACTIVE", "OFF")))
        self.assertTrue(check("dataset-choice", ("ACTIVE", "OFF"), ("ACTIVE", "ACTIVE")))
        for vary, first, second in (
            ("dataset-choice", ("OFF", "OFF"), ("ACTIVE", "ACTIVE")),
            ("dataset-choice", ("OFF", "SHADOW"), ("OFF", "ACTIVE")),
            ("hints", ("OFF", "OFF"), ("ACTIVE", "SHADOW")),
            ("hints", ("ACTIVE", "OFF"), ("OFF", "OFF")),
        ):
            with self.subTest(vary=vary, first=first, second=second):
                with self.assertRaisesRegex(ValueError, "开关"):
                    check(vary, first, second)

    def test_full_result_replaces_the_preview(self):
        class Service:
            def call(self, method, path):
                if path != "/results/r-1":
                    raise RuntimeError("BI HTTP 403")
                return dict(rows=[{"pay": i} for i in range(25)])

        def event(key):
            result = dict(rows=[{"pay": 0}], rowCount=25, resultId=key)
            return dict(type="answer", payload=dict(result=result))

        full, denied = event("r-1"), event("r-2")
        complete(Service(), [full, denied])
        self.assertEqual(len(full["payload"]["result"]["rows"]), 25)
        # 没有导出权限时保留预览，由评分记为结果不完整。
        self.assertEqual(len(denied["payload"]["result"]["rows"]), 1)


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
