import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from compare_releases import clean, compare, digest
from journeys.evidence import inventory


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.base = Path(folder.name)
        self.inputs = self.base / "input"
        self.inputs.mkdir()
        self.paths = [self.inputs] + [self.base / name for name in
                     ("manifest", "before", "after", "a.jar", "b.jar", "rollback")]
        for path in self.paths[4:6]:
            path.write_bytes(path.name.encode())
        common = dict(packId="demo", action="demo", actorClass="test", checkpoint="result", family="one")
        plans = [
            dict(common, caseId="a", checks={"semantic": 1, "value": [1, 2]}, effects={"reads": 1},
                 expectedAction="EXACT", ordered=False),
            dict(common, caseId="b", checks={"access": "denied"}, effects={"reads": 0},
                 expectedAction="BLOCKED"),
        ]
        self.save(self.inputs / "plan.json", dict(steps=plans))
        manifest = inventory(self.inputs)
        self.save(self.paths[1], manifest)
        self.rows = [
            dict(common, caseId="a", semantic=1, value=[2, 1], complete=True, effects={"reads": 1},
                 evidenceRef="keep-local", observedAction="EXACT"),
            dict(common, caseId="b", access="denied", effects={"reads": 0},
                 evidenceRef="private", observedAction="BLOCKED"),
        ]
        self.run_template = dict(mode="OFF", startSnapshot="a"*64, endSnapshot="a"*64,
                                 cleaned=True, externalDeliveries=0, packDigest=manifest["packDigest"])
        for i in (2, 3, 6):
            self.capture(i)

    def save(self, path, value):
        path.write_text(json.dumps(value), encoding="utf-8")

    def capture(self, i, **changes):
        build = digest(self.paths[5 if i == 3 else 4])
        run = dict(self.run_template, build=build, endBuild=build, steps=self.rows, runId=str(i))
        run.update(changes)
        self.save(self.paths[i], run)

    def test_round_trip(self):
        result = compare(*self.paths)
        self.assertTrue(clean(result))
        self.assertNotIn("keep-local", json.dumps(result))
        self.assertEqual(0, result["restore"]["drift"])

    def test_wrong_value_and_leak(self):
        self.rows[0]["value"] = [1, 3]
        self.rows[1]["value"] = []
        self.capture(3)
        result = compare(*self.paths)
        self.assertFalse(clean(result))
        self.assertEqual(2, result["change"]["regressions"])
        self.assertEqual(1, result["change"]["newWrong"])
        self.assertEqual(1, result["candidate"]["access"])

    def test_invalid_run(self):
        for bad in (dict(steps=self.rows[:1]), dict(build="0"*64), dict(mode="ACTIVE"),
                    dict(cleaned=False), dict(externalDeliveries=1), dict(runId="2"),
                    dict(startSnapshot="f"*64, endSnapshot="f"*64)):
            self.capture(3, **bad)
            with self.assertRaises(ValueError):
                compare(*self.paths)

    def test_rollback_is_not_a_second_candidate(self):
        self.capture(6, build=digest(self.paths[5]), endBuild=digest(self.paths[5]))
        with self.assertRaises(ValueError):
            compare(*self.paths)

    def test_frozen_input(self):
        self.save(self.inputs / "extra", {})
        with self.assertRaises(ValueError):
            compare(*self.paths)
