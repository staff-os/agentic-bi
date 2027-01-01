"""只用临时结构化样例检查复跑工具，不含真实题目和成绩。"""

from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from rerun import FILES, Stage, business_day, compare, gate, gold, grade, previous, report, seal


def kit(folder):
    for name in FILES:
        (folder / name).write_text(name, encoding="utf-8")
    lines = ["%s  %s" % (hashlib.sha256(name.encode()).hexdigest(), name) for name in FILES]
    (folder / "SHA256SUMS").write_text("\n".join(lines) + "\n", encoding="utf-8")
    (folder / "kit.json").write_text('{"as_of": "2026-01-31"}', encoding="utf-8")
    return folder


def answer(rows, start="2026-01-01", end="2026-01-31"):
    names = ["c%d" % i for i in range(len(rows[0]))]
    return dict(type="answer", payload=dict(query={}, result=dict(
        columns=[dict(name=n) for n in names], rows=[dict(zip(names, r)) for r in rows], rowCount=len(rows),
        lineage=dict(resolvedTime=dict(start=start, end=end)))))


def record(*events, complete=True):
    return dict(events=list(events), complete=complete, error=None)


ITEM = dict(action="answer", expected=[["甲", 12.5]], range=["2026-01-01", "2026-01-31"], ordered=False)


class RerunTest(unittest.TestCase):
    def test_seal_covers_every_file_and_the_date(self):
        with TemporaryDirectory() as temp:
            folder = kit(Path(temp))
            before = seal(folder)
            (folder / "kit.json").write_text('{"as_of": "2026-02-01"}', encoding="utf-8")
            self.assertNotEqual(before, seal(folder))
            for name in FILES:
                (folder / name).write_text("changed", encoding="utf-8")
                with self.assertRaisesRegex(RuntimeError, name):
                    seal(folder)
                (folder / name).write_text(name, encoding="utf-8")

    def test_wrong_numbers_and_forbidden_answers_are_wrong(self):
        self.assertEqual("正确", grade(ITEM, record(answer([["甲", 12.5]])))[0])
        self.assertEqual("错误执行", grade(ITEM, record(answer([["甲", 12.6]])))[0])
        self.assertEqual("错误执行", grade(dict(action="stop"), record(answer([["甲", 1]])))[0])
        self.assertEqual("正确", grade(dict(action="stop"), record(dict(type="clarification", payload={})))[0])
        self.assertEqual("未命中", grade(ITEM, record(dict(type="clarification", payload={})))[0])

    def test_sealed_date_is_checked_before_execution(self):
        with TemporaryDirectory() as temp:
            folder = kit(Path(temp))
            date_file = folder / "kit.json"
            with (folder / "SHA256SUMS").open("a", encoding="utf-8") as stream:
                stream.write(hashlib.sha256(date_file.read_bytes()).hexdigest() + "  kit.json\n")
            seal(folder)
            date_file.write_text('{"as_of":"2026-02-02"}', encoding="utf-8")
            with self.assertRaisesRegex(RuntimeError, "日期配置"):
                seal(folder)

    def test_unfinished_turn_is_never_correct(self):
        self.assertEqual("未完成", grade(ITEM, record(answer([["甲", 12.5]]), complete=False))[0])
        self.assertEqual("未完成", grade(dict(action="stop"), record(complete=False))[0])

    def test_only_equal_sort_keys_can_exchange_rows(self):
        sql = "SELECT cat, count(*) FROM bins GROUP BY cat ORDER BY COUNT(*) DESC"
        rows = [["甲", 8], ["乙", 5], ["丙", 5], ["丁", 1]]
        tied = [rows[0], rows[2], rows[1], rows[3]]
        item = dict(ITEM, ordered=True, sql=sql, expected=rows)
        self.assertEqual("正确", grade(item, record(answer(tied)))[0])
        for wrong in (
            [rows[1], rows[0], rows[2], rows[3]], [rows[0], rows[1], rows[1], rows[3]],
            [rows[0], ["丙", 6], rows[1], rows[3]], tied[:-1],
        ):
            self.assertEqual("错误执行", grade(item, record(answer(wrong)))[0])
        for ambiguous in (None, sql + ", cat", sql.replace("COUNT(*)", "sum(cost)"),
                          sql + " /* ORDER BY count(*) */", sql.replace("cat,", "lower(cat),")):
            self.assertEqual("错误执行", grade(dict(item, sql=ambiguous), record(answer(tied)))[0])
        self.assertEqual("错误执行", grade(dict(item, sort=["n", "cat"]), record(answer(tied)))[0])

    def test_equal_key_must_come_from_the_reference_not_the_actual_query(self):
        sql = "select sum(cost), city from orders group by city order by sum(cost) asc limit 3"
        rows = [[1, "甲"], [1, "乙"], [2, "丙"]]
        item = dict(ITEM, ordered=True, sql=sql, expected=rows)
        self.assertEqual("正确", grade(item, record(answer([rows[1], rows[0], rows[2]])))[0])
        different = [[1.00000001, "甲"], [1.00000002, "乙"], [2, "丙"]]
        self.assertNotEqual("正确", grade(dict(item, expected=different), record(answer(
            [different[1], different[0], different[2]])))[0])
        self.assertNotEqual("正确", grade(item, record(answer(
            [[1.00000001, "乙"], [1.00000002, "甲"], rows[2]])))[0])
        query = dict(version="semq/v1", metrics=[{"metric": "cost"}], order_by=[{"field": "cost"}, {"field": "city"}])
        self.assertEqual("错误执行", grade(dict(item, query=query), record(answer([rows[1], rows[0], rows[2]])))[0])

    def test_an_error_is_not_a_correct_refusal(self):
        stop = dict(action="stop")
        self.assertEqual("未命中", grade(stop, record(dict(type="error", payload={})))[0])
        self.assertEqual("未命中", grade(stop, record())[0])
        asked = dict(type="clarification", payload={})
        self.assertEqual("未命中", grade(stop, record(asked, dict(type="error", payload={})))[0])

    def test_only_numeric_columns_are_rounded(self):
        self.assertEqual([None, 6], gold(ITEM)["decimals"])

    def test_midnight_follows_the_business_timezone(self):
        before = datetime(2026, 12, 31, 15, 59, tzinfo=timezone.utc)
        after = datetime(2026, 12, 31, 16, 1, tzinfo=timezone.utc)
        self.assertEqual(before.date(), after.date())
        self.assertEqual("2026-12-31", business_day(before).isoformat())
        self.assertEqual("2027-01-01", business_day(after).isoformat())

    def test_empty_result_has_no_column_format(self):
        self.assertIsNone(gold(dict(ITEM, expected=[]))["decimals"])

    def test_late_answer_is_not_counted_for_the_next_turn(self):
        stage, asked = Stage("a" * 40, {}, [], "2026-01-31"), []

        class User:
            def call(self, path, method="GET", body=None):
                if path.endswith("/messages"):
                    asked.append(body["text"])
                return [] if "/history" in path else dict(id="s")

        clock = iter(range(0, 10000, 50))
        with patch.object(stage, "client", lambda _: User()), patch("rerun.time") as time:
            time.monotonic.side_effect = lambda: next(clock)
            records = stage.ask(dict(id="x", turns=["1", "2"]))
        self.assertEqual(["1"], asked)
        self.assertEqual([False, False], [r["complete"] for r in records])

    def test_change_lists_each_kind_separately(self):
        before = dict(a="正确", b="正确", c="未命中", d="未命中", gone="正确")
        now = dict(a="正确", b="错误执行", c="正确", d="错误执行", new="未命中")
        self.assertEqual(dict(worse=["b"], better=["c"], wrong=["b", "d"]), compare(before, now))

    def test_compares_with_the_latest_run_of_the_same_kit(self):
        with TemporaryDirectory() as temp:
            for name, sha, digest, scorer, passed in (
                ("1", "old", "x", "v1", True), ("2", "new", "x", "v1", True),
                ("3", "other", "y", "v1", True), ("4", "blocked", "x", "v1", False),
                ("5", "different-rater", "x", "v2", True),
            ):
                folder = Path(temp) / name
                folder.mkdir()
                saved = dict(sha=sha, scorer=scorer, passed=passed, kits=dict(k=dict(seal=digest, verdicts=dict(a=sha))))
                (folder / "scores.json").write_text(json.dumps(saved), encoding="utf-8")
            (Path(temp) / "6").mkdir()
            self.assertEqual(("new", dict(a="new")), previous(Path(temp), "k", "x", "v1"))
            self.assertEqual((None, {}), previous(Path(temp), "k", "z", "v1"))

    def test_gate_rejects_first_run_errors_and_strict_mode_requires_every_turn(self):
        for verdict in ("错误执行", "待复核", "未命中", "未完成"):
            result = dict(a=verdict)
            run = dict(kit=dict(verdicts=result, change=compare({}, result)))
            self.assertFalse(gate(run, True))
            if verdict == "错误执行":
                self.assertFalse(gate(run, False))
        correct = dict(a="正确")
        self.assertTrue(gate(dict(kit=dict(verdicts=correct, change=compare({}, correct))), True))

    def test_numeric_contract_keeps_independent_query_and_decimal_precision(self):
        item = dict(action="answer", expected=[{"pay": 12.5000001}], range=ITEM["range"], reference="独立核对演练",
                    query=dict(version="semq/v1", metrics=[{"metric": "pay"}], filters={"field": "city"}),
                    result_contract=dict(columns=dict(pay=dict(role="metric", unit="CNY")), datasets=["trade"]))
        actual = answer([[12.5000001]])
        actual["payload"]["query"] = dict(item["query"])
        result = actual["payload"]["result"]
        result.update(status="ok", columns=[dict(name="c0", label="pay", role="metric", unit="CNY")])
        result["lineage"]["datasets"] = ["trade"]
        self.assertIsNone(gold(item)["decimals"])
        self.assertEqual(grade(item, record(actual))[0], "正确")
        result["rows"][0]["c0"] = 12.5
        self.assertEqual(grade(item, record(actual))[0], "错误执行")

    def test_report_states_it_is_a_retest(self):
        data = dict(verdicts=dict(a="正确", b="错误执行"), model=dict(published=1, candidates=2), against="f" * 40,
                    change=dict(worse=["b"], better=[], wrong=["b"]))
        text = report("e" * 40, dict(k=data))
        self.assertIn("不能当作新的盲测正确率", text)
        self.assertIn("正确 1", text)
        self.assertIn("退步 1 轮：b", text)


if __name__ == "__main__":
    unittest.main()
