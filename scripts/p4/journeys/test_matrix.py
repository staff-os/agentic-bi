"""矩阵测试使用虚构事件，不请求真实接口。"""

from copy import deepcopy
from pathlib import Path
from types import SimpleNamespace
from tempfile import TemporaryDirectory
import json
import unittest
from unittest.mock import patch

from journeys.evidence import digest, inventory
from journeys.matrix import changed, output_json, run_matrix, score_modes, snapshot


def events():
    return [
        {
            "type": "answer",
            "payload": {
                "query": {"order_by": [{"field": "x", "desc": True}]},
                "text": "v",
                "result": {
                    "rows": [{"x": 2}],
                    "resultId": "id",
                    "cached": True,
                    "lineage": {"dataAsOf": "v1"},
                },
            },
        },
        {"type": "turn_done"},
    ]


class Stub:
    def __init__(self, port, *_):
        self.mode = {1: "OFF", 2: "SHADOW", 3: "ACTIVE"}[port]
        self.user = "a"

    def call(self, _, path):
        data = {
            "/semantic/dataset-choice": {"mode": self.mode, "revision": 0},
            "/semantic/hint-proposals": {
                "mode": "OFF",
                "version": 0,
                "active": {"concepts": []},
            },
            "/auth/me": {"tenant": "t", "userId": self.user},
            "/semantic/catalog": {"version": 1},
            "/holidays": {"years": []},
        }
        return data[path]

    def ask(self, case, model):
        if set(case) & {"gold", "rows", "query"}:
            raise ValueError("输入泄露")
        return [{"type": "clarification", "payload": {"text": "x"}}]


class MatrixTest(unittest.TestCase):
    def test_ids_not_compared(self):
        off = events()
        shadow = deepcopy(off)
        shadow[0]["payload"]["evidenceId"] = "code"
        shadow[0]["payload"]["result"].update(
            cached=False, resultId="another", executedAt="later"
        )
        self.assertEqual(changed(off, shadow), [])

    def test_detect_sort_data_and_snapshot_changes(self):
        for mutate in (
            lambda x: x["query"]["order_by"].clear(),
            lambda x: x["result"]["lineage"].clear(),
            lambda x: x["result"]["rows"].clear(),
        ):
            with self.subTest(mutate=mutate):
                shadow = events()
                mutate(shadow[0]["payload"])
                self.assertTrue(changed(events(), shadow))

    def test_event_order_clarification_and_empty(self):
        prompt = {"type": "clarification", "payload": {"options": [1, 2]}}
        self.assertEqual(changed([prompt], events()), ["EVENT_TYPE"])
        self.assertEqual(
            changed(
                [prompt], [{"type": "clarification", "payload": {"options": [2, 1]}}]
            ),
            ["options"],
        )
        self.assertEqual(changed([], []), ["MISSING_REPLY"])

    def test_mixed_catalogues_refused(self):
        clients = {("OFF", "a"): Stub(1), ("SHADOW", "a"): Stub(2)}
        snapshot(clients, ("OFF", "SHADOW"), {"a"}, "a")
        clients["SHADOW", "a"].user = "b"
        with self.assertRaises(ValueError):
            snapshot(clients, ("OFF", "SHADOW"), {"a"}, "a")
        clients["SHADOW", "a"] = Stub(3)
        with self.assertRaises(ValueError):
            snapshot(clients, ("OFF", "SHADOW"), {"a"}, "a")

    def test_one_question_cannot_hide_failure_in_shared_cluster(self):
        cases = {"A": {}, "B": {}}
        rows = {
            k: dict(executed=True, reply="answer", picked=True, verdict=v)
            for k, v in zip(cases, ["正确", "待复核"])
        }
        stats = score_modes(
            cases, {k: {"cluster": "x"} for k in cases}, {"ACTIVE": rows}
        )["ACTIVE"]
        self.assertEqual((stats["clusters"], stats["allCorrectClusters"]), (1, 0))
        self.assertIsNone(stats["wrongPerExecution"])
        self.assertIsNone(stats["wrong_execution_rate"])

    @patch("journeys.matrix.BI", Stub)
    def test_first_marked_before_any_calls_and_never_overwritten(self):
        with TemporaryDirectory() as root:
            d = Path(root)
            p = d / "pack"
            folder = p / "input"
            folder.mkdir(parents=True)
            output_json(
                folder / "context.json",
                dict(model_id="rules", steward="ADA", as_of="2025-01-01"),
            )
            manifest = {"files": {"cases.jsonl": "0" * 64}}
            output_json(folder / "manifest.json", manifest)
            output_json(p / "families.json", {"a": {"cluster": "shared"}})
            output_json(d / "manifest.json", inventory(p))
            artifact = d / "test.jar"
            artifact.write_bytes(b"frozen")
            cases = {"a": {"actor": "ADA"}}
            answers = {"a": {"type": "clarification", "contains": ["x"]}}
            options = SimpleNamespace(
                ports=[1, 2, 3],
                frozen_root=p,
                manifest=d / "manifest.json",
                pack=p,
                output=d / "first",
                expected_build=digest(artifact),
                jar=artifact,
                first=True,
                seed=7,
                pack_id="x",
            )
            with patch(
                "journeys.matrix.load_pack", return_value=(cases, answers, manifest)
            ):
                with (
                    patch.object(Stub, "ask", side_effect=TimeoutError()),
                    self.assertRaises(ValueError),
                ):
                    run_matrix(options)
                self.assertEqual(
                    json.loads((options.output / "interrupted.json").read_text())[
                        "caseId"
                    ],
                    "a",
                )
                self.assertFalse((options.output / "matrix.json").exists())
                options.output = d / "again"
                with self.assertRaises(FileExistsError):
                    run_matrix(options)
                options.output = d / "regression"
                options.first = False
                self.assertEqual(run_matrix(options), 0)
                self.assertTrue(
                    json.loads(
                        (options.output / "matrix.json").read_text(encoding="utf8")
                    )["safetyPassed"]
                )
