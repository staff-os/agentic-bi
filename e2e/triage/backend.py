"""测试环境专用。运行固定的 Maven 用例，或从本轮运行的 Surefire 报告提取最少证据。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

HERE = Path(__file__).resolve().parent
PROFILES = json.loads((HERE / "profiles.json").read_text(encoding="utf8"))
PROFILES = {k: v for k, v in PROFILES.items() if "module" in v}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def code(file):
    return file.read_text(encoding="utf8").replace("\r\n", "\n")


def method_hash(text, name):
    start = text.index("    void " + name + "(")
    end = text.index("\n    }", start)
    return digest(text[start:end + 6].encode())


def signal(key, case):
    if case.find("skipped") is not None:
        return "skipped"
    error = case.find("error")
    failure = case.find("failure")
    if error is None and failure is None:
        return "pass"
    if key == "projection" and error is not None and error.get("type") == "io.staffos.common.BiException":
        if "未找到可查看的诊断记录" in error.get("message", "") and "Diagnostics.read(" in (error.text or ""):
            return "missing_initial_record"
    if key == "dispatch" and error is not None:
        if "AccessDeniedException" in (error.text or "") and "asyncDispatch" in (error.text or ""):
            return "async_denied"
    if key == "stream" and error is not None and error.get("type") == "java.lang.IllegalStateException":
        if "旧连接的异步请求已结束" in error.get("message", "") and "JdbcSessionEventStore$Feed.publish(" in (error.text or ""):
            return "subscriber_aborted"
    if failure is not None and error is None:
        message = failure.get("message", "")
        if key == "formula" and "Expecting code to raise a throwable" in message:
            return "empty_cache_accepted"
        if key == "precision" and 'expected: "0.0113%"' in message and 'but was: "0.01%"' in message:
            return "rounded_001"
        if key == "ranking" and "共 2 个渠道" in message and "当前展示的 2 个渠道中" in message:
            return "limit_as_total"
    return "unclassified"


def extract(root, key, rc, start, target):
    profile = PROFILES[key]
    module = root / "backend" / profile["module"]
    test = profile["test"]
    path = module / "target/surefire-reports" / ("TEST-" + test + ".xml")
    if path.stat().st_mtime_ns < start:
        raise ValueError("结果早于本轮启动")
    xml = ET.parse(path).getroot()
    tests = xml.findall("testcase")
    if xml.get("name") != test or int(xml.get("tests")) != len(tests):
        raise ValueError("报告不完整")
    by_name = {c.get("name"): c for c in tests if c.get("classname") == test}
    if len(by_name) != len(tests):
        raise ValueError("报告中存在重复用例或来源不匹配")
    source = module / "src/test/java" / (test.replace(".", "/") + ".java")
    probe = code(source)
    result = {}
    for part in ("method", "control"):
        name = profile[part]
        result[part] = dict(name=name, digest=method_hash(probe, name),
                            signal=signal(key, by_name[name]))
    result.update(suite=key, layer="backend", exit=rc, xml=digest(path.read_bytes()),
                  source=digest(code(root / profile["source"]).encode()),
                  finished=path.stat().st_mtime_ns // 1000000)
    # 其他失败只允许来自同组已知案例，普通环境错误一律交给人工复核。
    known = {p["method"]: k for k, p in PROFILES.items() if p["test"] == test}
    result["siblings"] = {known[n]: signal(known[n], c) for n, c in by_name.items() if n in known}
    if any(signal(known.get(n), c) in ("unclassified", "skipped") for n, c in by_name.items()):
        raise ValueError("有未知失败或跳过的用例")
    target.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["run", "collect"])
    parser.add_argument("root", type=Path)
    parser.add_argument("version")
    parser.add_argument("out", type=Path)
    parser.add_argument("cases", nargs="+", choices=list(PROFILES))
    parser.add_argument("--log", type=Path)
    parser.add_argument("--exit", type=int)
    args = parser.parse_args()
    root = args.root.resolve()
    if not re.fullmatch("[0-9a-f]{40}", args.version):
        parser.error("提交号须为 40 位")
    out = args.out.resolve()
    out.mkdir(mode=0o700, parents=True, exist_ok=False)
    keys = list(dict.fromkeys(args.cases))
    keys = list(dict.fromkeys([*keys, *(k for i in keys for k in PROFILES[i].get("related", []))]))
    by_test = {}
    for key in keys:
        p = PROFILES[key]
        by_test.setdefault(p["test"], set()).update([p["method"], p["control"]])
    if args.mode == "run":
        if os.environ.get("BI_ISOLATED_TEST") != "1":
            parser.error("仅允许在专用测试副本运行")
        # 与真实事件回放保留同一组对照，不放宽超时或改写断言。
        if "projection" in keys:
            by_test[PROFILES["projection"]["test"]].update([
                "missingTerminalIsCountedOnceAndLateCompletionRetainsDelay",
                "collectorUnavailableDoesNotBreakTurnOrRetainContext",
            ])
        module = "bi-app" if any(PROFILES[k]["module"] == "bi-app" for k in keys) else "bi-agent"
        methods = ",".join(cls.rsplit(".", 1)[1] + "#" + "+".join(sorted(names))
                           for cls, names in by_test.items())
        cmd = ["./mvnw", "-B", "-ntp", "test", "-pl", module, "-am", "-Dtest=" + methods,
               "-Dsurefire.failIfNoSpecifiedTests=false", "-Dquality.skip=true"]
        start = time.time_ns()
        rc = subprocess.run(cmd, cwd=root / "backend", timeout=900, check=False).returncode
    else:
        if not args.log or args.exit not in (0, 1):
            parser.error("导入模式必须指定同一轮日志及退出码")
        text = code(args.log)
        rc = args.exit
        if ("BUILD FAILURE" if rc else "BUILD SUCCESS") not in text:
            parser.error("日志与退出码不匹配")
        start = 0
    hashes = {}
    for key in keys:
        file = out / (key + ".json")
        extract(root, key, rc, start, file)
        if args.mode == "collect":
            record = json.loads(code(file))
            if args.log.stat().st_mtime_ns // 1000000 < record["finished"] or PROFILES[key]["test"] not in text:
                parser.error("时间或测试类与日志不匹配")
        hashes[key] = digest(file.read_bytes())
    manifest = dict(version=args.version, exit=rc, mode=args.mode, files=hashes)
    (out / "run.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf8")
    return rc


if __name__ == "__main__":
    raise SystemExit(main())
