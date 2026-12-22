import sqlite3
import unittest

from compare_models import summarize
from freeze import reference
from score import classify, conditions, equal, matches


class TableQaContract(unittest.TestCase):
    def test_parameterized_or_and_aggregate(self):
        reference_sql, args = reference(
            {
                "table_id": "a",
                "sel": [1],
                "agg": [5],
                "cond_conn_op": 2,
                "conds": [[0, 2, "O'Connor"], [0, 2, "B"]],
            }
        )
        with sqlite3.connect(":memory:") as c:
            c.execute("create table Table_a(col_1 text, col_2 real)")
            c.executemany("insert into Table_a values (?,?)", [("O'Connor", 1), ("B", 3), ("C", 9)])
            self.assertEqual(c.execute(reference_sql, args).fetchone(), (4,))

    def test_numeric_constraints(self):
        gt = {"field": "col_1", "op": "gt", "value": 1.5}
        city = {"field": "p0001_d2", "op": "eq", "value": "甲"}
        gold = {"agg": [4], "cond_conn_op": 2, "conds": [[1, 2, "甲"], [0, 0, "1.50"]]}
        self.assertTrue(matches("p0001", {"filters": {"or": [gt, city]}}, gold))
        self.assertFalse(matches("p0001", {"filters": {"and": [gt, city]}}, gold))
        self.assertFalse(matches("p0001", {"filters": {"or": [dict(gt, op="gte"), city]}}, gold))

    def test_detail_values_keep_multiplicity(self):
        gold = {"agg": [0], "sel": [1], "cond_conn_op": 0, "conds": [[0, 2, "甲"]]}
        q = {
            "filters": {"field": "p0001_d1", "op": "eq", "value": "甲"},
            "options": {"rollup": "detail"},
            "metrics": [{"metric": "p0001_m2_sum"}],
        }
        result = {"rows": [{"p0001_m2_sum": 5}] * 2, "rowCount": 2}
        pred = {"type": "answer", "key": "p0001", "payload": {"query": q, "result": result}}
        self.assertEqual(classify(pred, {"values": [5, 5], "sql": gold}, [])[0], "correct")
        self.assertEqual(classify(pred, {"values": [10], "sql": gold}, [])[0], "wrong_result")

    def test_legacy_singleton_conjunction(self):
        sql = {"agg": [0], "cond_conn_op": 1, "conds": [[0, 2, "甲"], [1, 2, "乙"]]}
        q = {
            "filters": {
                "and": [
                    {"field": "p0001_d1", "op": "eq", "value": "甲"},
                    {"field": "p0001_d2", "op": "eq", "value": "乙"},
                ]
            }
        }
        self.assertTrue(conditions("p0001", q, sql, [["甲", "乙"], ["甲", "丙"]]))
        self.assertFalse(conditions("p0001", q, sql, [["甲", "乙"], ["甲", "乙"]]))

    def test_cardinality_is_not_preview_length(self):
        gold = {"values": [1], "sql": {"agg": [0], "sel": [0], "conds": []}}
        pred = {
            "key": "p0001",
            "type": "answer",
            "payload": {
                "query": {"metrics": [{"metric": "p0001_m1_sum"}]},
                "result": {"rows": [{"p0001_m1_sum": 1}], "rowCount": 21},
            },
        }
        self.assertEqual(classify(pred, gold, [])[0], "wrong_result")
        self.assertEqual(classify(pred, dict(gold, values=[1] * 21), [])[0], "review")

    def test_new_errors_are_not_offset_by_fixes(self):
        def row(before, after):
            return dict(
                before=before,
                after=after,
                after_calls=1,
                after_failed=0,
                after_semantic=1,
                after_model=after != "clarification",
                after_blocked=False,
            )

        result = summarize(
            [
                row("clarification", "correct"),
                row("clarification", "wrong_metric"),
                row("wrong_filter", "clarification"),
                row("correct", "clarification"),
            ],
            "after",
        )
        self.assertEqual(
            [result[k] for k in ("new_errors", "fixed", "lost", "resolved", "misresolved")], [1] * 5
        )

    def test_values(self):
        self.assertTrue(equal([1.1, 2, 1], [1, 2, 1.100000000001]))
        self.assertFalse(equal([1, 1], [1]))
        self.assertFalse(equal([None], [0]))

    def test_snapshot_date_must_not_be_shown_as_business_date(self):
        row = {"p0001_m2_sum": 3}
        query = {
            "metrics": [{"metric": "p0001_m2_sum"}],
            "filters": {"field": "p0001_d1", "op": "eq", "value": "A"},
        }
        gold = {
            "values": [3],
            "sql": {"sel": [1], "agg": [0], "conds": [[0, 2, "A"]], "cond_conn_op": 0},
        }
        output = {
            "type": "answer",
            "key": "p0001",
            "payload": {"result": {"rows": [row], "rowCount": 1}, "query": query},
        }
        self.assertEqual(classify(output, gold, [["A", 3]])[0], "correct")
        self.assertEqual(classify(output, gold, [["A", 3], ["A", 0]])[0], "review")
        query["time"] = {"grain": "day"}
        row["period"] = "2026-12-14"
        self.assertEqual(classify(output, gold, [["A", 3]])[0], "wrong_time")
