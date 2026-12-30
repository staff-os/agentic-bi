"""只在断网的临时测试沙箱中运行，不读取远端服务配置。"""
import hashlib
import json
from pathlib import Path
import subprocess
import time
import xml.etree.ElementTree as ET

from backend import PROFILES, extract


def main():
    root = Path.cwd()
    request = json.loads(Path("job.json").read_text())
    version = request["version"]
    keys = request["profiles"]
    tests = {}
    for key in keys:
        spec = PROFILES[key]
        methods = tests.setdefault(spec["test"], set())
        methods.update([spec["method"], spec["control"]])
        if key == "projection":
            methods.update(["missingTerminalIsCountedOnceAndLateCompletionRetainsDelay",
                            "collectorUnavailableDoesNotBreakTurnOrRetainContext"])
    module = "bi-app" if any(PROFILES[k]["module"] == "bi-app" for k in keys) else "bi-agent"
    selected = ",".join(k.rsplit(".", 1)[1] + "#" + "+".join(sorted(v)) for k, v in tests.items())
    if request.get("wide"):
        selected = ",".join(k.rsplit(".", 1)[1] for k in tests)
    cmd = ["/maven/bin/mvn", "-B", "-o", "-ntp", "-Dmaven.repo.local=/m2",
           "test", "-pl", module, "-am", "-Dtest=" + selected,
           "-Dsurefire.failIfNoSpecifiedTests=false", "-Dquality.skip=true",
           "-Dtest.jvmArgs=-XX:TieredStopAtLevel=1"]
    started = time.time_ns()
    with open("maven.log", "w") as log:
        rc = subprocess.run(cmd, cwd=root / "backend", stdout=log, stderr=subprocess.STDOUT,
                            timeout=720, check=False).returncode
    report = {"version": version, "exit": rc, "mode": "sandbox", "observations": {}}
    for cls in tests:
        xml = root / "backend" / module / "target/surefire-reports" / ("TEST-" + cls + ".xml")
        if xml.exists():
            suite = ET.parse(xml).getroot()
            report["checks"] = [{"case": item.get("name"), "passed": not any(
                item.find(flag) is not None for flag in ("failure", "error", "skipped"))}
                for item in suite.findall("testcase")]
    try:
        for k in keys:
            path = Path(k + ".json")
            extract(root, k, rc, started, path)
            record = json.loads(path.read_text())
            report["observations"][k] = record
        signals = [s["method"]["signal"] for s in report["observations"].values()]
        if int(any(s != "pass" for s in signals)) != rc:
            raise ValueError("构建退出码与断言不符")
    except (KeyError, ValueError, OSError, ET.ParseError):
        # 不把仓库输出、测试数据或编译日志原文传出沙箱。
        log = Path("maven.log").read_text(errors="replace")
        tags = ["COMPILATION ERROR", "Could not resolve", "Permission denied",
                "Read-only file system", "BUILD FAILURE", "No tests matching",
                "offline mode", "OutOfMemory", "TIMEOUT", "NoSuchFileException"]
        report["blocked"] = [tag for tag in tags if tag in log] or ["INCOMPLETE"]
        report["logDigest"] = hashlib.sha256(log.encode()).hexdigest()
    print(json.dumps(report, ensure_ascii=False))


if __name__ == "__main__":
    main()
