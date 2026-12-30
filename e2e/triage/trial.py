"""在新建的历史源码副本验证受信任的回归、修复补丁。只供隔离测试环境使用。"""
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from backend import HERE, PROFILES, code, digest


def verify(ok):
    if not ok:
        raise ValueError("试修证据不完整或不一致")


def main():
    root, plan, output = map(lambda p: Path(p).resolve(), sys.argv[1:])
    verify(os.getenv("BI_ISOLATED_TEST") == "1" and (root / "backend").is_dir())
    verify(not (root / ".git").exists() and not any(root.glob("backend/*/target")))
    doc = json.loads(code(plan / "plan.json"))
    keys = doc["keys"]
    spec = PROFILES[keys[0]]
    verify(keys == [keys[0], *spec["related"]])
    verify(doc["source"] == [PROFILES[k]["source"] for k in keys])
    verify(doc["test"] == "backend/" + spec["module"] + "/src/test/java/" +
           spec["test"].replace(".", "/") + ".java")
    verify(code(root / "revision").strip() == doc["base"])
    verify(all(re.fullmatch("[0-9a-f]{40}", doc[k]) for k in ("base", "candidate")))
    output.mkdir(mode=0o700, exist_ok=False)

    def apply(kind, paths):
        patch = (plan / (kind + ".patch")).read_bytes()
        verify(digest(patch) == doc[kind])
        for path in paths:
            file = root / path
            verify(file.resolve() == file and file.is_file())
        # 仅允许清单内已有文件，禁用目录外 Git 仓库发现。
        args = ["git", "apply", *["--include=" + p for p in paths]]
        env = dict(os.environ, GIT_CEILING_DIRECTORIES=str(root.parent))
        for extra in (["--check"], []):
            subprocess.run(args + extra, input=patch, cwd=root, env=env, check=True)

    def run(stage, rc):
        folder = output / stage
        proc = subprocess.run([sys.executable, str(HERE / "backend.py"), "run",
                               str(root), doc["base"], str(folder), *keys], check=False)
        verify(proc.returncode == rc and (folder / "run.json").is_file())
        return [json.loads(code(folder / (k + ".json"))) for k in keys]

    apply("regression", [doc["test"]])
    before = run("before", 1)
    signals = {"precision": "rounded_001", "ranking": "limit_as_total", "stream": "subscriber_aborted"}
    verify(all(v["method"]["signal"] == signals[k] and v["control"]["signal"] == "pass"
               for k, v in zip(keys, before, strict=True)))
    apply("fix", doc["source"])
    verify(doc["tested"] == [digest(code(root / f).encode()) for f in doc["source"]])
    after = run("after", 0)
    for i, (a, b) in enumerate(zip(before, after, strict=True)):
        verify(a["source"] != b["source"] and b["source"] == doc["tested"][i])
        for label in ("method", "control"):
            verify(a[label]["digest"] == b[label]["digest"] and b[label]["signal"] == "pass")
    result = dict(base=doc["base"], patch=doc["fix"], regression=doc["regression"],
                  candidate=doc["candidate"], cases=keys, status="VERIFIED_IN_ISOLATION")
    (output / "trial.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf8")


if __name__ == "__main__":
    main()
