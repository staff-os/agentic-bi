"""只用临时结构化样例检查复跑工具，不含真实题目和成绩。"""

from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from rerun import FILES, Stage, business_day, compare, gold, grade, previous, report, seal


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

    def test_unfinished_turn_is_never_correct(self):
        self.assertEqual("未完成", grade(ITEM, record(answer([["甲", 12.5]]), complete=False))[0])
        self.assertEqual("未完成", grade(dict(action="stop"), record(complete=False))[0])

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
            for name, sha, digest in (("1", "old", "x"), ("2", "new", "x"), ("3", "other", "y")):
                folder = Path(temp) / name
                folder.mkdir()
                saved = dict(sha=sha, kits=dict(k=dict(seal=digest, verdicts=dict(a=sha))))
                (folder / "scores.json").write_text(json.dumps(saved), encoding="utf-8")
            (Path(temp) / "4").mkdir()
            self.assertEqual(("new", dict(a="new")), previous(Path(temp), "k", "x"))
            self.assertEqual((None, {}), previous(Path(temp), "k", "z"))

    def test_report_states_it_is_a_retest(self):
        data = dict(verdicts=dict(a="正确", b="错误执行"), model=dict(published=1, candidates=2), against="f" * 40,
                    change=dict(worse=["b"], better=[], wrong=["b"]))
        text = report("e" * 40, dict(k=data))
        self.assertIn("不能当作新的盲测正确率", text)
        self.assertIn("正确 1", text)
        self.assertIn("退步 1 轮：b", text)


if __name__ == "__main__":
    unittest.main()
