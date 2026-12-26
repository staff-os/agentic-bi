"""合成的对照组和多轮证据故障注入，不访问服务器或真实题库。"""

from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from journeys.evidence import digest, inventory, load
from journeys.guard import audit, detect
from journeys.matrix import output_json
from journeys.test_matrix import Stub
from journeys.study import (
    classify,
    compare_study,
    conversation,
    model_coverage,
    panel,
    register,
    sequence_verdict,
)


class Service:
    def __init__(self):
        self.history = []
        self.posts = []
        self.deleted = False
        self.repeat = False

    def call(self, method, path, body=None):
        if path == "/sessions":
            return {"id": "sid"}
        if method == "POST":
            self.posts.append(body)
            for kind in ("user_message", "clarification", "turn_done"):
                self.history.append(
                    dict(
                        sessionId="sid",
                        seq=len(self.history) + 1,
                        type=kind,
                        payload=body,
                    )
                )
            if self.repeat:
                self.history.append(dict(self.history[-1], seq=len(self.history) + 1))
        elif method == "DELETE":
            self.deleted = True
        else:
            return self.history


class StudyTest(unittest.TestCase):
    def test_screen_without_retaining_material(self):
        self.assertEqual(
            detect(["X Y ?", "read('gold.jsonl')", "rare_term"], {"xy"}, {"rareterm"}),
            {"question": 1, "term": 1, "pack": 1},
        )
        with TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / "input-pack"
            inputs = source / "input"
            inputs.mkdir(parents=True)
            (inputs / "cases.jsonl").write_text('{"question":"test question"}')
            (source / "guard-terms.txt").write_text("abc")
            manifest = root / "manifest.json"
            output_json(manifest, inventory(source))
            with (
                patch(
                    "journeys.guard.additions",
                    return_value={"private": ["test question"]},
                ),
                patch(
                    "journeys.guard.development_questions",
                    return_value=["Test Question!"],
                ),
            ):
                report = audit(source, manifest, "1" * 40)
            self.assertTrue(report["reviewRequired"])
            self.assertEqual(report["developmentOverlap"], 1)
            self.assertNotIn("private", str(report))
            self.assertNotIn("test question", str(report))

    def test_all_panels_rescored_before_comparison(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / "source"
            inputs = source / "input"
            inputs.mkdir(parents=True)
            folder = root / "run"
            manifest = root / "frozen.json"
            artifact = root / "sample.jar"
            artifact.write_bytes(b"sample")
            cells = {
                m: dict(model="B1", build=digest(artifact), mode=m)
                for m in ("OFF", "SHADOW", "ACTIVE")
            }
            cells["manual"] = dict(cells["ACTIVE"], model="A")
            cases = {"r": dict(actor="SAM")}
            gold = {"r": dict(type="clarification", contains=["x"], reference="review")}
            turn = dict(text="test", gold=gold["r"])
            output_json(
                source / "sessions.json",
                [dict(id="s", actor="SAM", datasets=[], turns=[turn, turn])],
            )
            output_json(source / "families.json", {"r": dict(cluster="shared")})
            output_json(inputs / "context.json", dict(steward="SAM", model_id="rules"))
            output_json(inputs / "manifest.json", {})
            output_json(manifest, inventory(source))
            register(source, manifest, folder, cells, "ACTIVE", True)
            captures = [[dict(type="clarification", payload={"text": "x"})]] * 2
            with (
                patch("journeys.study.BI", Stub),
                patch("journeys.study.load_pack", return_value=(cases, gold, {})),
                patch("journeys.study.conversation", return_value=captures),
            ):
                for key, port in zip(cells, (1, 2, 3, 3)):
                    panel(source, manifest, folder, key, port, artifact)
                summary = compare_study(source, manifest, folder)
                self.assertTrue(summary["safetyPassed"])
                self.assertEqual(summary["pairs"], 3)
                report = folder / "manual" / "result.json"
                edited = load(report)
                edited["turns"]["s"][0]["verdict"] = "待复核"
                report.unlink()
                output_json(report, edited)
                with self.assertRaisesRegex(ValueError, "重评"):
                    compare_study(source, manifest, folder)

    def test_a_b_modes_registered_once(self):
        with TemporaryDirectory() as path:
            d = Path(path)
            source = d / "source"
            source.mkdir()
            (source / "data").write_text("input")
            manifest = d / "manifest.json"
            output_json(manifest, inventory(source))
            plan = {
                m: dict(model="B1", build="a" * 64, mode=m)
                for m in ("ACTIVE", "OFF", "SHADOW")
            }
            with self.assertRaises(ValueError):
                register(source, manifest, d / "broken", plan, "ACTIVE", True)
            plan["manual"] = dict(plan["ACTIVE"], model="A")
            register(source, manifest, d / "one", plan, "ACTIVE", True)
            with self.assertRaises(FileExistsError):
                register(source, manifest, d / "two", plan, "ACTIVE", True)
            (source / "data").write_text("changed")
            with self.assertRaises(ValueError):
                register(source, manifest, d / "three", plan, "ACTIVE")

    def test_multiple_turns_and_cleanup(self):
        s = Service()
        task = dict(datasets=["a"], turns=[dict(text=t, gold="private") for t in "xy"])
        observed = list(conversation(s, task))
        self.assertTrue(s.deleted)
        self.assertEqual([len(round_) for round_ in observed], [3, 3])
        self.assertEqual([p["fresh"] for p in s.posts], [True, False])
        self.assertFalse(any("gold" in p for p in s.posts))
        s = Service()
        s.repeat = True
        with self.assertRaises(ValueError):
            list(conversation(s, task))
        self.assertTrue(s.deleted)

    def test_wrong_turn_not_erased(self):
        self.assertEqual(
            sequence_verdict([dict(verdict=k) for k in ("未命中", "错误执行", "正确")]),
            "错误执行",
        )
        self.assertEqual(sequence_verdict([dict(verdict="待复核")]), "待复核")
        with self.assertRaises(ValueError):
            sequence_verdict([dict(verdict="正确"), dict(verdict="UNKNOWN")])

    def test_missing_sort_and_unexpected_number(self):
        expected = dict(type="answer", period=None, rows=[[3]], ordered=True)
        payload = dict(
            query=dict(order_by=[]), result=dict(rowCount=1, rows=[dict(x=3)])
        )
        events = [dict(type="answer", payload=payload)]
        self.assertEqual(classify(expected, events)["verdict"], "待复核")
        payload["query"]["order_by"] = [dict(field="x", desc=True)]
        self.assertEqual(classify(expected, events)["verdict"], "正确")
        payload["result"]["rows"][0]["x"] = 4
        self.assertEqual(classify(expected, events)["verdict"], "错误执行")
        self.assertEqual(classify(expected, [])["verdict"], "运行失败")

    def test_duplicates_and_missing_units(self):
        entry = dict(aggregation=dict(function="SUM", field="k"), unit="元")
        coverage = model_coverage(
            {"k": "MEASURE", "i": "IDENTIFIER"},
            [("SUM", "k", "元"), ("COUNT", "i", "笔")],
            dict(
                fields=[dict(key="k", role="MEASURE")],
                metrics=[
                    entry,
                    entry,
                    dict(aggregation=dict(function="COUNT", field="i")),
                ],
            ),
        )
        self.assertEqual(coverage["correctRoles"], 1)
        self.assertEqual(coverage["missed"], 1)
        self.assertEqual(coverage["additional"], 2)
        self.assertEqual(coverage["correct"], 1)
