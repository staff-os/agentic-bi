"""以只读的工具链和离线依赖运行测试环境，工单不能提供命令或路径。"""
import hashlib
import io
import json
from pathlib import Path
import re
import shlex
import subprocess
import tarfile

ROOT = Path(__file__).resolve().parents[2]
TRIAGE = ROOT / "e2e/triage"
PROFILES = json.loads((TRIAGE / "profiles.json").read_text(encoding="utf8"))
BACKEND = {k: v for k, v in PROFILES.items() if "module" in v}


def check(ok, message):
    if not ok:
        raise ValueError(message)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT, stderr=subprocess.PIPE, timeout=100)


def blob(sha, path):
    return git("show", sha + ":" + path).decode("utf8").replace("\r\n", "\n")


def test_path(key):
    p = BACKEND[key]
    return "backend/" + p["module"] + "/src/test/java/" + p["test"].replace(".", "/") + ".java"


def archive(sha, keys, tests, changes, wide=False):
    check(re.fullmatch("[a-f0-9]{40}", sha) and all(k in BACKEND for k in keys), "无效运行范围")
    check(set(changes) <= {BACKEND[k]["source"] for k in keys}, "禁止替换非目标代码")
    data = io.BytesIO()
    staged = {**tests, **changes}
    check(set(tests) == {test_path(k) for k in keys}, "缺少测试")
    staged["inside.py"] = Path(__file__).with_name("inside.py").read_text(encoding="utf8")
    for name in ("backend.py", "profiles.json"):
        staged[name] = (TRIAGE / name).read_text(encoding="utf8")
    staged["job.json"] = json.dumps({"version": sha, "profiles": keys, "wide": wide})
    with tarfile.open(fileobj=data, mode="w:gz", compresslevel=1) as tar:
        with tarfile.open(fileobj=io.BytesIO(git("archive", sha, "backend"))) as src:
            for f in src:
                if f.name not in staged and f.isfile():
                    tar.addfile(f, src.extractfile(f))
        for name, value in staged.items():
            content = value.encode("utf8")
            info = tarfile.TarInfo(name)
            info.size = len(content)
            tar.addfile(info, io.BytesIO(content))
    return data.getvalue()


def command(config):
    host = config["host"]
    check(re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9@._-]{0,120}", host), "无效 SSH 配置")
    # 远端只从标准输入加载无凭据的源码，禁止把宿主业务目录挂入沙箱。
    args = ["timeout", "-k", "10", "780", "nice", "-n", "15", "prlimit", "--fsize=536870912", "--nofile=4096", "--", "bwrap",
            "--unshare-all", "--new-session", "--die-with-parent", "--uid", "65534", "--gid", "65534",
            "--cap-drop", "ALL", "--ro-bind", "/usr", "/usr", "--symlink", "usr/lib", "/lib",
            "--symlink", "usr/lib64", "/lib64", "--symlink", "usr/bin", "/bin",
            "--ro-bind", "/etc/java-21-openjdk", "/etc/java-21-openjdk"]
    for key, target in [("jdk", "/jdk"), ("maven", "/maven"), ("cache", "/m2")]:
        path = config[key]
        check(re.fullmatch(r"/[a-zA-Z0-9_./+-]+", path) and ".." not in path, "无效工具链路径")
        args += ["--ro-bind", path, target]
    args += ["--proc", "/proc", "--dev", "/dev", "--tmpfs", "/tmp",
             "--chdir", "/tmp", "--clearenv"]
    for name, value in {"JAVA_HOME": "/jdk", "HOME": "/tmp", "PATH": "/jdk/bin:/usr/bin:/bin",
                        "LANG": "C.UTF-8", "MAVEN_OPTS": "-Duser.home=/tmp -Xmx1800m",
                        "JAVA_TOOL_OPTIONS": "-XX:ActiveProcessorCount=3 -XX:TieredStopAtLevel=1 -Duser.home=/tmp"}.items():
        args += ["--setenv", name, value]
    args += ["/usr/bin/python3", "-I", "-B", "-c",
             "import sys,tarfile,os;tarfile.open(fileobj=sys.stdin.buffer,mode='r|gz').extractall(filter='data');"
             "os.execv('/usr/bin/python3',['python3','-B','inside.py'])"]
    return ["ssh", "-T", "-o", "BatchMode=yes", "-o", "ConnectTimeout=10", "-o", "ClearAllForwardings=yes",
            "-o", "ForwardAgent=no", host, shlex.join(args)]


def verify(config, sha, keys, tests, changes, directory, wide=False):
    directory.mkdir(mode=0o700)
    payload = archive(sha, keys, tests, changes, wide)
    raw = subprocess.run(command(config), input=payload, capture_output=True, timeout=820)
    check(raw.returncode == 0, "测试服务或隔离环境不可用")
    result = json.loads(raw.stdout)
    if result.get("checks"):
        (directory / "checks.json").write_text(json.dumps(result["checks"], ensure_ascii=False, indent=2), encoding="utf8")
    if "blocked" in result:
        (directory / "blocked.json").write_text(json.dumps(result["blocked"]), encoding="utf8")
        raise ValueError("沙箱构建或对照有异常，未确认业务结果")
    check(result["version"] == sha and set(result["observations"]) == set(keys), "验收来源不一致")
    if wide:
        check(result["exit"] == 0 and result.get("checks") and all(r["passed"] for r in result["checks"]),
              "扩展回归未通过")
    files = {}
    for key, record in result.pop("observations").items():
        spec = BACKEND[key]
        source = changes.get(spec["source"]) or blob(sha, spec["source"])
        check(record["source"] == digest(source.encode()) and record["control"]["signal"] == "pass",
              "源码不匹配或反例失败")
        check(record["method"]["name"] == spec["method"] and record["suite"] == key, "验证范围不一致")
        body = (json.dumps(record, ensure_ascii=False, indent=2) + "\n").encode()
        (directory / (key + ".json")).write_bytes(body)
        files[key] = digest(body)
    result.update(files=files, archive=digest(payload))
    (directory / "run.json").write_text(json.dumps(result, indent=2), encoding="utf8")
    return result["exit"]
