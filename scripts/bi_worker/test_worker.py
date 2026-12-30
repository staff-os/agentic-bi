"""使用独立临时队列测试，不联网、不启动模型。"""
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from monitor import check_trend
from proposer import apply_edits
from queue_store import Queue, exclusive, save
from sandbox import digest, git
from worker import incoming, may_propose, publish, recover_deliveries, run_one

BASE = "a" * 40
TASK = {"summary": "9/80000 百分比精度不对", "layer": "backend", "intent": "repair"}
POLICY = {"model": True, "allowCandidates": True, "dailyCalls": 4}


class WorkerTest(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.q = Queue(d.name)
        self.addCleanup(self.q.db.close)

    def test_repeat_ticket_and_version(self):
        a = self.q.add({**TASK, "ticket": "a"}, BASE)
        b = self.q.add({**TASK, "ticket": "b"}, BASE)
        self.assertEqual(a, b)
        self.assertNotEqual(a, self.q.add(TASK, "b" * 40))
        self.assertEqual(len(self.q.report()["jobs"]), 2)

    def test_deep_json_and_wrong_fields_do_not_block_next_ticket(self):
        box = self.q.root / "inbox"
        (box / "a.json").write_text("[" * 1600 + "]" * 1600)
        save(box / "b.json", {**TASK, "command": "unused"})
        save(box / "c.json", TASK)
        with patch("worker.main_sha", return_value=BASE):
            incoming(self.q)
        self.assertEqual(len(self.q.report()["jobs"]), 1)
        self.assertEqual(len(list((self.q.root / "rejected").glob("*"))), 2)

    def test_git_failure_keeps_unclaimed_file(self):
        file = self.q.root / "inbox/a.json"
        save(file, TASK)
        with patch("worker.main_sha", side_effect=subprocess.CalledProcessError(1, "git")):
            incoming(self.q)
        self.assertTrue(file.exists())
        self.assertIsNone(self.q.claim())

    def test_lock_and_pause(self):
        with exclusive(self.q.root):
            with self.assertRaises(ValueError):
                with exclusive(self.q.root):
                    self.fail()
        self.q.add(TASK, BASE)
        self.q.pause(True)
        self.assertIsNone(self.q.claim())
        self.q.pause(False)
        self.assertEqual(self.q.claim()["attempt"], 1)

    def test_crash_recovery_is_bounded(self):
        uid = self.q.add(TASK, BASE)
        self.q.claim()
        self.q.recover()
        self.assertEqual(self.q.claim()["attempt"], 2)
        self.q.recover()
        self.assertEqual(self.q.row(uid)["state"], "HUMAN")
        self.assertIsNone(self.q.claim())

    def test_after_model_timeout_no_extra_attempt(self):
        uid = self.q.add(TASK, BASE)
        self.q.claim()
        self.q.reserve(uid, 4)
        self.q.finish(uid, "RETRY", "超时")
        self.assertEqual(self.q.row(uid)["state"], "HUMAN")
        other = self.q.add({**TASK, "summary": "第二份反馈"}, BASE)
        self.q.claim()
        self.q.reserve(other, 4)
        self.q.recover()
        self.assertEqual(self.q.row(other)["state"], "HUMAN")

    def test_global_model_limit(self):
        uid = self.q.add(TASK, BASE)
        self.q.claim()
        self.q.reserve(uid, 1)
        with self.assertRaises(ValueError):
            self.q.reserve(uid, 1)
        self.assertEqual(self.q.row(uid)["calls"], 1)

    def test_read_only_or_high_risk_no_candidate(self):
        def may(task, keys=("precision",), cfg=POLICY):
            return may_propose(task, "incident", keys, cfg)
        self.assertTrue(may(TASK))
        self.assertFalse(may(TASK, ("stream",)))
        self.assertFalse(may(TASK, ("formula",)))
        self.assertFalse(may(TASK, cfg={"model": True}))
        for task in ({"intent": "verify-only"}, {"intent": "unknown"},
                     {"summary": "只看一下，不要修改代码"}, {"summary": "请只读排查"},
                     {"summary": "只分析原因，9/80000 百分比精度不对，先别动代码"}):
            self.assertFalse(may({**TASK, **task}))

    def test_cancel_right_before_handoff(self):
        uid = self.q.add(TASK, BASE)

        def action(q, job, cfg, folder):
            save(folder / "pending.json", {"job": uid})
            q.cancel(uid)
            return "READY", "取消同时完成"

        with patch("worker.process", side_effect=action):
            run_one(self.q, POLICY)
        self.assertEqual(self.q.row(uid)["state"], "CANCELLED")
        self.assertFalse(list(self.q.root.rglob("handoff.json")))

    def test_candidate_integrity_and_publish(self):
        uid = self.q.add(TASK, BASE)
        self.q.claim()
        approval = {"job": uid, "base": BASE, "kind": "incident", "execution": 1,
                    "attempt": 1, "candidate": "candidate-1/candidate.patch", "sha256": digest(b"approved")}
        self.q.finish(uid, "READY", "候选", approval)
        directory = self.q.root / "jobs" / uid / "1"
        f = directory / "candidate-1/candidate.patch"
        f.parent.mkdir(parents=True)
        save(directory / "pending.json", {"job": uid, "base": BASE, "kind": "incident", "execution": 1,
                                          "attempt": 1, "candidate": "candidate-1/candidate.patch",
                                          "sha256": digest(b"approved")})
        f.write_bytes(b"changed")
        with self.assertRaises(ValueError):
            publish(self.q, uid)
        f.write_bytes(b"approved")
        publish(self.q, uid)
        self.assertEqual(json.loads((directory / "handoff.json").read_text())["state"], "READY")

        other = directory / "candidate-2/candidate.patch"
        other.parent.mkdir()
        other.write_bytes(b"unapproved")
        save(directory / "pending.json", {**approval, "attempt": 2, "candidate": "candidate-2/candidate.patch",
                                          "sha256": digest(b"unapproved")})
        recover_deliveries(self.q)
        self.assertEqual(self.q.row(uid)["state"], "HUMAN")

    def test_only_never_consumes_another_ticket(self):
        old = self.q.add(TASK, BASE)
        one = self.q.add({**TASK, "intent": "verify-only"}, BASE)
        self.assertEqual(self.q.claim(one)["id"], one)
        self.assertIsNone(self.q.claim(one))
        self.assertEqual(self.q.row(old)["state"], "QUEUED")

    def test_missing_handoff_revoked_on_restart(self):
        uid = self.q.add(TASK, BASE)
        self.q.claim()
        self.q.finish(uid, "READY", "缺失凭据")
        recover_deliveries(self.q)
        self.assertEqual(self.q.row(uid)["state"], "HUMAN")

    def test_real_triage_rejects_unrelated_symptoms_without_starting_tests(self):
        self.q.add({"summary": "切换模型后账单翻倍", "layer": "backend"}, git("rev-parse", "HEAD").decode().strip())
        with patch("worker.deployment", side_effect=AssertionError("不应连接服务器")):
            run_one(self.q, POLICY)
        job = self.q.report()["jobs"][0]
        self.assertEqual(job["state"], "HUMAN")
        self.assertIn("确认复现入口", job["detail"])

    def test_proposal_is_data_and_path_restricted(self):
        for row in [dict(path="../other", before="a", after="b"),
                    dict(path="Main.java", before="missing", after="b"),
                    dict(path="Main.java", before="a", after="System.exit(0)")]:
            with self.assertRaises(ValueError):
                apply_edits({"Main.java": "a\n"}, [row])

    def test_probe_limit_and_degradation(self):
        self.assertTrue(check_trend([90] * 5, [8, 9, 10], 250)["breach"])
        self.assertTrue(check_trend([300] * 5, [], 250)["breach"])
        self.assertFalse(check_trend([4, 3, 5, 6, 200], [2, 4, 3], 250)["breach"])
