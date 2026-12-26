"""联合设计的独立参考算例。只读同目录虚构输入，不运行 BI 服务，不产生准入成绩。"""

import calendar
import json
import unittest
from copy import deepcopy
from datetime import date, datetime
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path

EX = json.loads(Path(__file__).with_name("p0-contracts.json").read_text(encoding="utf-8"))
CENT = Decimal("0.01")
ZERO = Decimal("0.00")


def money(value):
    return Decimal(value).quantize(CENT, rounding=ROUND_HALF_UP)


def instant(value):
    timestamp = datetime.fromisoformat(value)
    if timestamp.utcoffset() is None:
        raise ValueError("OFFSET_REQUIRED")
    return timestamp


def resolve(events, selector, knowledge):
    cutoff = instant(knowledge)
    kind = selector["type"]
    if kind == "AS_OF":
        point = instant(selector["asOf"])
        if point > cutoff:
            raise ValueError("FUTURE_VERSION")
        cutoff = point
    elif kind not in ("ORIGINAL", "CURRENT"):
        raise ValueError("UNKNOWN_SELECTOR")
    visible = sorted(
        (e for e in events if max(instant(e["publishedAt"]), instant(e["effectiveAt"])) <= cutoff),
        key=lambda e: (instant(e["effectiveAt"]), e["eventNo"]),
    )
    if kind == "ORIGINAL":
        return next((e for e in visible if e["kind"] == "SET"), None)
    return visible[-1] if visible and visible[-1]["kind"] == "SET" else None


def validate_lines(parent, children):
    seen = set()
    total = ZERO
    for key, value in children:
        if not key.strip() or key in seen:
            raise ValueError("INVALID_ORG")
        seen.add(key)
        amount = Decimal(value)
        if not amount.is_finite() or amount < 0 or amount.as_tuple().exponent < -2:
            raise ValueError("INVALID_AMOUNT")
        total += amount
    residue = money(parent) - total
    if residue < 0:
        raise ValueError("OVER_ALLOCATED")
    return residue


def progress(actual, target, day, planned=None, *, covered=True, held=False, notice=False):
    if not covered:
        return {"state": "SCOPE_MISMATCH"}
    a = money(actual) if actual is not None else None
    t = money(target) if target is not None else None
    out = dict(actual=None if a is None else str(a), target=None if t is None else str(t),
               variance=None, remaining=None, excess=None, attainment=None, plannedToDate=None,
               paceVariance=None, pace=None, automaticAllowed=False)
    if t is None or a is None or held:
        out["state"] = "NO_TARGET" if t is None else "NO_ACTUAL" if a is None else "HOLD"
        return out
    if t < 0:
        raise ValueError("INVALID_TARGET")
    out.update(variance=str(a-t), remaining=str(max(ZERO, t-a)), excess=str(max(ZERO, a-t)))
    if t == 0:
        return dict(out, state="ZERO_TARGET")
    out.update(state="OK", attainment=str((a/t).quantize(Decimal("0.000001"), rounding=ROUND_HALF_UP)),
               automaticAllowed=not notice)
    when = date.fromisoformat(day)
    if when.day == calendar.monthrange(when.year, when.month)[1]:
        planned = target
    if planned is None:
        return dict(out, pace="NO_CURVE")
    p = money(planned)
    pace = "BEHIND" if a < p else "AHEAD" if a > p else "ON_TRACK"
    return dict(out, plannedToDate=str(p), paceVariance=str(a-p), pace="REVIEW" if notice else pace)


def presentation_only(original, candidate):
    # 样例仅比较已规范化的虚构查询，不替代生产环境的来源读取、绑定校验和再授权。
    fields = ("metrics", "dataset", "dimensions", "filters", "having", "derived",
              "time", "order_by", "limit", "options", "version")
    if (original.keys() | candidate.keys()) - set(fields):
        return False
    return original == candidate


class DesignChecks(unittest.TestCase):
    def test_joint_contract(self):
        request = EX["progressRequest"]
        expected = EX["progressResult"]
        self.assertEqual([s["type"] for s in request["selectors"]],
                         [r["selector"] for r in expected["rows"]])
        for selector, row in zip(request["selectors"], expected["rows"]):
            event = resolve(EX["goalEvents"], selector, request["knowledgeAt"])
            self.assertEqual((event["revision"], event["effectiveAt"]),
                             (row["revision"], row["effectiveAt"]))
            p = progress("600000", event["target"], request["throughDate"],
                         "750000" if event["revision"] == 2 else None)
            self.assertEqual(p, {key: row[key] for key in p})
        self.assertEqual(EX["resolvedGoal"]["revision"], expected["rows"][1]["revision"])

    def test_version_boundary(self):
        events = EX["goalEvents"]
        for at, rev in [("2026-02-28T20:00:00+08:00", None),
                        ("2026-03-16T08:59:59+08:00", 1),
                        ("2026-03-16T01:00:00Z", 2),
                        ("2026-03-20T09:00:00+08:00", None),
                        ("2026-03-21T09:00:00+08:00", 4)]:
            row = resolve(events, {"type": "AS_OF", "asOf": at}, "2026-03-22T12:00:00Z")
            self.assertEqual(row and row["revision"], rev)
        self.assertEqual(resolve(events, {"type": "ORIGINAL"}, events[-1]["publishedAt"])["revision"], 1)
        with self.assertRaisesRegex(ValueError, "FUTURE_VERSION"):
            resolve(events, {"type": "AS_OF", "asOf": events[-1]["publishedAt"]},
                    events[0]["publishedAt"])

    def test_same_timestamp_and_no_future_knowledge(self):
        rows = deepcopy(EX["goalEvents"][:2])
        rows[1]["effectiveAt"] = rows[0]["effectiveAt"]
        self.assertEqual(resolve(rows, {"type": "CURRENT"}, rows[0]["publishedAt"])["revision"], 1)
        rows[1]["publishedAt"] = rows[0]["publishedAt"]
        self.assertEqual(resolve(rows[::-1], {"type": "CURRENT"}, rows[0]["publishedAt"])["revision"], 2)

    def test_amount_and_scope(self):
        day = "2026-03-17"
        self.assertEqual(progress("60", "120", day, covered=False), {"state": "SCOPE_MISMATCH"})
        for a, t, state in [(None, "10", "NO_ACTUAL"), ("0", None, "NO_TARGET"),
                            ("10", "0", "ZERO_TARGET")]:
            result = progress(a, t, day)
            self.assertEqual(result["state"], state)
            self.assertIsNone(result["attainment"])
        self.assertEqual(progress("0", "10", day)["attainment"], "0.000000")
        self.assertEqual(progress("-5", "100", day)["remaining"], "105.00")
        self.assertEqual(progress("115", "100", day)["excess"], "15.00")
        self.assertEqual(progress("1.005", "2", day)["actual"], "1.01")

    def test_quality_and_calendar(self):
        day = "2024-02-29"
        self.assertIsNone(progress("5", "9", day, held=True)["variance"])
        self.assertEqual(progress("5", "9", day, notice=True)["pace"], "REVIEW")
        self.assertEqual(progress("5", "9", day)["pace"], "BEHIND")
        self.assertEqual(progress("5", "9", "2024-02-28")["pace"], "NO_CURVE")
        near = progress("999999.99", "1000000", day)
        self.assertEqual((near["attainment"], near["remaining"], near["pace"]),
                         ("1.000000", "0.01", "BEHIND"))

    def test_org_and_import(self):
        self.assertEqual(validate_lines("120", [("01", "70"), ("1", "40")]), Decimal("10"))
        for lines in [[("01", "1"), ("01", "1")], [("a", "121")],
                      [("b", "-1")], [("c", "1.125")], [("", "4")]]:
            with self.assertRaises(ValueError):
                validate_lines("120", lines)

    def test_query_mutations(self):
        original = EX["sourceQuery"]
        self.assertTrue(presentation_only(original, deepcopy(original)))
        for key, value in [("metrics", [{"metric": "visit_count"}]), ("time", None),
                           ("order_by", [{"field": "visit_count", "desc": True}]),
                           ("future_extension", True), ("limit", 2)]:
            changed = dict(original, **{key: value})
            self.assertFalse(presentation_only(original, changed))
        source = original["metrics"][0]
        self.assertEqual(source["metric"], EX["reusePreview"]["candidate"]["metric"])
        self.assertNotIn("projection", EX["reusePreview"]["candidate"])
        self.assertEqual(EX["reuseDecision"]["decision"], "NEW_ONLY")
        self.assertEqual(EX["journeyResult"]["effects"], {"created": 0, "delivered": 0})


if __name__ == "__main__":
    unittest.main(verbosity=2)
