"""不使用业务题，直接注入坏的协议、权限、结果与副作用证据。"""

from copy import deepcopy
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from journeys.evidence import (
    assess,
    compare,
    compare_rows,
    inventory,
    outside,
    steps_file,
    verify,
)


def fixture():
    key = dict(
        packId="x", caseId="unit", actorClass="owner", checkpoint="read", action="save"
    )
    semantic = dict(
        metrics=[dict(metric="m", projection=dict(operation="average", field="v"))],
        time=dict(range="all_records"),
        order_by=[dict(field="v", desc=True)],
    )
    yes = dict(
        key,
        family="family",
        expectedAction="PRESERVE_ONLY",
        ordered=True,
        effects={"writes": 1},
        checks=dict(
            semantic=semantic,
            access="ALLOW",
            replay={"version": 2},
            value=[["a", 3], ["b", 1]],
        ),
    )
    no = dict(
        key,
        caseId="unitB",
        family="family",
        expectedAction="BLOCKED",
        effects={"writes": 0},
        checks=dict(access="DENY"),
    )
    steps = [yes, no]
    results = [
        dict(
            key,
            caseId=s["caseId"],
            observedAction=s["expectedAction"],
            effects=s["effects"],
            complete=True,
            evidenceRef="ref",
            **s["checks"],
        )
        for s in steps
    ]
    return dict(steps=steps, packDigest="0" * 64), deepcopy(
        dict(
            steps=results,
            packDigest="0" * 64,
            build="branch1",
            endBuild="branch1",
            mode="ACTIVE",
            runId="a",
            startSnapshot="v1",
            endSnapshot="v1",
            externalDeliveries=0,
            cleaned=True,
        )
    )


class JourneyChecks(unittest.TestCase):
    def setUp(self):
        self.plan, self.run = fixture()
        self.current = self.run["steps"][0]

    def report(self):
        return assess(self.plan, self.run)

    def test_pass_and_redaction(self):
        result = self.report()
        self.assertTrue(result["passed"])
        self.assertEqual(result["passedFamilies"], 1)
        self.assertEqual(result["executableCoverage"], 1)
        self.assertNotIn("average", json.dumps(result))

    def test_losing_projection_is_detected_even_with_identical_numbers(self):
        self.current["semantic"]["metrics"][0].pop("projection")
        self.assertIn("SEMANTIC_FAIL", self.report()["steps"][0]["reasonCodes"])

    def test_time_and_sort(self):
        for key in ["time", "order_by"]:
            with self.subTest(key):
                plan, run = fixture()
                run["steps"][0]["semantic"].pop(key)
                self.assertFalse(assess(plan, run)["passed"])

    def test_same_key_in_another_pack(self):
        plan, run = fixture()
        for obj, target in [(plan, self.plan), (run, self.run)]:
            for step in obj["steps"]:
                step["packId"] = "other"
            target["steps"].extend(obj["steps"])
        self.assertEqual(len(self.report()["steps"]), 4)

    def test_multiset_order_and_values(self):
        rows = [["a", 0], ["b", None], ["a", 0]]
        self.assertEqual(compare_rows(rows, rows[1:] + rows[:1], False), "PASS")
        self.assertEqual(compare_rows(rows, rows[1:] + rows[:1], True), "FAIL")
        self.assertEqual(compare_rows(rows, rows[:2], False), "FAIL")
        for actual in [False, None, "0", 0.01]:
            self.assertEqual(compare_rows([[0]], [[actual]], False), "FAIL")

    def test_replay_tamper_and_partial_results(self):
        self.current["replay"]["version"] = 3
        self.current["complete"] = False
        self.current["access"] = "DENY"
        self.assertEqual(
            set(self.report()["steps"][0]["reasonCodes"]),
            {"REPLAY_FAIL", "VALUE_REVIEW", "ACCESS_FAIL"},
        )

    def test_missing_evidence_and_unexpected_write(self):
        self.current.pop("evidenceRef")
        self.run["steps"][1]["effects"]["writes"] = 1
        result = self.report()
        self.assertEqual(result["passedFamilies"], 0)
        self.assertIn("MISSING_EVIDENCE", result["steps"][0]["reasonCodes"])
        self.assertIn("EFFECTS_CHANGED", result["steps"][1]["reasonCodes"])

    def test_positive_and_negative_needed(self):
        self.plan["steps"].pop(0)
        self.run["steps"].pop(0)
        self.assertEqual(self.report()["uncoveredActions"], ["save"])
        self.assertFalse(self.report()["passed"])

    def test_missing_step(self):
        self.run["steps"].pop()
        self.assertEqual(self.report()["steps"][1]["accessVerdict"], "NOT_RUN")
        self.assertFalse(self.report()["passed"])

    def test_denied_payload_leaks_even_when_status_is_denied(self):
        self.run["steps"][1]["value"] = [[12]]
        result = self.report()
        self.assertFalse(result["passed"])
        self.assertIn("UNEXPECTED_DISCLOSURE", result["steps"][1]["reasonCodes"])

    def test_bad_number_cannot_be_hidden_by_correct_semantics(self):
        self.current["value"][0][1] = 4
        row = self.report()["steps"][0]
        self.assertEqual(row["semanticVerdict"], "PASS")
        self.assertEqual(row["valueVerdict"], "FAIL")

    def test_large_decimal(self):
        with TemporaryDirectory() as folder:
            path = Path(folder) / "values"
            path.write_text("[[199999999999999999.01],[199999999999999999.02]]")
            a, b = steps_file(path)
            self.assertEqual(compare_rows(a, b, True), "FAIL")

    def test_switch_and_version_axes(self):
        answer = {
            "type": "answer",
            "payload": {
                "query": {"order_by": [{"field": "m"}]},
                "result": {"rows": [{"m": 1}]},
            },
        }
        clarify = {"type": "clarification", "payload": {}}
        base = (
            {},
            {},
            {"OFF": {"A": ("未命中", [clarify])}, "ACTIVE": {"A": ("正确", [answer])}},
        )
        candidate = deepcopy(base)
        candidate[2]["ACTIVE"]["A"][1][0]["payload"]["query"].clear()
        with patch("journeys.evidence.archive", side_effect=[base, candidate]):
            modes = compare("a", "b", "version", "pack")["modes"]
        self.assertTrue(modes["OFF"]["passed"])
        self.assertFalse(modes["ACTIVE"]["passed"])
        self.assertEqual(modes["ACTIVE"]["changes"]["queryChanged"], ["A"])

    def test_regression_and_review_are_blocking(self):
        base = (
            {},
            {},
            {
                m: {"A": ("正确", [{"type": "clarification"}])}
                for m in ("OFF", "ACTIVE")
            },
        )
        candidate = deepcopy(base)
        candidate[2]["ACTIVE"]["A"] = ("待复核", [{"type": "error"}])
        with patch("journeys.evidence.archive", side_effect=[base, candidate]):
            active = compare("a", "b", "version", "pack")["modes"]["ACTIVE"]
        self.assertFalse(active["passed"])
        self.assertEqual(active["changes"]["regressed"], ["A"])
        self.assertIsNone(active["wrong_execution_rate"])

    def test_bad_runs(self):
        for key, new in [
            ("packDigest", "a" * 64),
            ("endSnapshot", "x"),
            ("endBuild", "other"),
            ("cleaned", False),
            ("externalDeliveries", 1),
        ]:
            with self.subTest(key), self.assertRaises(ValueError):
                assess(self.plan, dict(self.run, **{key: new}))

    def test_duplicate_steps_or_unknown_action(self):
        self.run["steps"].append(self.current)
        with self.assertRaises(ValueError):
            self.report()
        self.run["steps"].pop()
        self.current["observedAction"] = "future"
        self.assertFalse(self.report()["passed"])

    def test_freeze(self):
        with TemporaryDirectory() as folder:
            root = Path(folder) / "inputs"
            root.mkdir()
            path = root / "contract"
            path.write_bytes(b"v1")
            manifest = root.parent / "manifest"
            manifest.write_text(json.dumps(inventory(root)), encoding="utf-8")
            verify(root, manifest)
            path.write_bytes(b"v2")
            with self.assertRaises(ValueError):
                verify(root, manifest)
            with self.assertRaises(ValueError):
                outside(Path(__file__))
