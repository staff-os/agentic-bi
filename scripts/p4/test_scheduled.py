"""定时任务的两个分组必须各自给出可核对的结果。"""
import json
import os
import sys
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from scheduled import run, seal
from rerun import version
from test_rerun import kit


@unittest.skipUnless(sys.platform == "linux", "需要 Linux 部署锁")
class ScheduleTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        release = self.root / "release"
        release.mkdir()
        (release / "lock").touch()
        (release / "current").write_text("a" * 40)
        (release / "acceptance.json").write_text(json.dumps(dict(commit="a" * 40)))
        for suite in (self.root, self.root / "strict"):
            bank = suite / "kits" / "example"
            bank.mkdir(parents=True)
            config = dict(version_file=str(release / "current"), sealed_kits=dict(example=seal(kit(bank))))
            (suite / "config.json").write_text(json.dumps(config))

    def test_strict_runs_even_after_regular_skip_or_failure(self):
        for regular, strict, expected in [(3, 0, 0), (2, 0, 2), (0, 2, 2), (1, 0, 1), (0, 3, 1)]:
            with patch("scheduled.subprocess.run", side_effect=[
                    SimpleNamespace(returncode=regular), SimpleNamespace(returncode=strict)]) as calls:
                self.assertEqual(run(self.root), expected)
                self.assertNotIn("--require-pass", calls.call_args_list[0].args[0])
                self.assertIn("--require-pass", calls.call_args_list[1].args[0])
                for call in calls.call_args_list:
                    self.assertEqual(call.kwargs["env"]["BI_BLIND_SCHEDULED_SHA"], "a" * 40)

    def test_child_refuses_a_late_version_override(self):
        suite = self.root / "strict"
        config = json.loads((suite / "config.json").read_text())
        with patch.dict(os.environ, BI_BLIND_SCHEDULED_SHA="a" * 40):
            self.assertEqual(version(suite, config), "a" * 40)
            (suite / "current").write_text("b" * 40)
            with self.assertRaisesRegex(RuntimeError, "覆盖"):
                version(suite, config)
            (suite / "current").unlink()
            (self.root / "release/current").write_text("c" * 40)
            with self.assertRaisesRegex(RuntimeError, "不一致"):
                version(suite, config)

    def test_block_changed_date_and_incomplete_release(self):
        with patch("scheduled.subprocess.run") as calls:
            pending = self.root / "release" / "pending"
            pending.touch()
            with self.assertRaisesRegex(RuntimeError, "恢复"):
                run(self.root)
            pending.unlink()
            (self.root / "strict/kits/example/kit.json").write_text('{"as_of":"2027-01-02"}')
            with self.assertRaisesRegex(RuntimeError, "封存"):
                run(self.root)
            calls.assert_not_called()
