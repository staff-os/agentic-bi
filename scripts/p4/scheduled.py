"""在同一个已验收的版本上分别运行旧题回归与严格数字验收。"""
import json
import os
from pathlib import Path
import subprocess
import sys

from rerun import need, read, seal


def run(root):
    import fcntl
    os.umask(0o077)
    suites = [root, root / "strict"]
    versions = set()
    for suite in suites:
        config = read(suite / "config.json")
        pinned = config.get("sealed_kits")
        kits = {p.name: seal(p) for p in (suite / "kits").iterdir() if p.is_dir()}
        need(kits and pinned == kits, "题集、标注或日期与封存清单不符")
        need(not (suite / "current").exists(), "定时复跑禁止覆盖验收站版本")
        versions.add(Path(config["version_file"]).resolve())
    need(len(versions) == 1, "两套任务须使用同一验收站")
    current = versions.pop()
    # 同版本共享读锁，部署和回滚取得独占锁后才能切换。
    with (current.parent / "lock").open() as lock:
        fcntl.flock(lock, fcntl.LOCK_SH | fcntl.LOCK_NB)
        need(not (current.parent / "pending").exists(), "验收站仍在恢复")
        sha = current.read_text().strip()
        need(read(current.parent / "acceptance.json")["commit"] == sha, "运行版本缺少对应的验收记录")
        results = {}
        for suite, mode in zip(suites, ("regression", "strict")):
            command = [sys.executable, "-B", str(Path(__file__).with_name("rerun.py")), str(suite)]
            if mode == "strict":
                command.append("--require-pass")
            # 子进程按同一提交验证，防止组间出现临时版本文件而测到另一份镜像。
            env = dict(os.environ, BI_BLIND_SCHEDULED_SHA=sha)
            results[mode] = subprocess.run(command, check=False, env=env).returncode
        need(current.read_text().strip() == sha, "复跑期间版本已变化")
        summary = {"release": sha, **results}
        print(json.dumps(summary), flush=True)
        if results["regression"] not in (0, 2, 3) or results["strict"] not in (0, 2):
            return 1
        return 2 if 2 in results.values() else 0


if __name__ == "__main__":
    try:
        if len(sys.argv) != 2:
            raise RuntimeError("用法：python3 -B scheduled.py 工作目录")
        sys.exit(run(Path(sys.argv[1]).resolve()))
    except (RuntimeError, ValueError, KeyError, OSError) as exc:
        sys.exit("定时复跑中止：" + str(exc))
