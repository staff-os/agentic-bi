#!/usr/bin/env python3
"""定时复跑已封存的盲测题，与上一次逐题比较并生成报告。只算复测，不改题目、答案和判分标准。

在测试机执行：python3 -B rerun.py <工作目录> [--force] [--require-pass]

工作目录：
  config.json             模型地址等设置，见 docs/design/business-blind-validation.md
  kits/<名称>/            封存材料：public.json、reference.json、loader.sql、SHA256SUMS，
                          以及写明出题日期的 kit.json，例如 {"as_of": "2026-12-31"}
  current                 可选，要测试的完整提交号。没有时读取 config.json 的 version_file
  runs/<时间>-<提交>/     每次的原始回答和报告，仅所有者可读

退出码：0 通过，1 环境或材料出错，2 退步、新增错误执行或严格门禁未通过，3 版本已测过。
"""

import base64
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import signal
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid

from matching import table
from validation import judge, validate_gold

IMAGE = "ghcr.io/staff-os/agentic-bi-api:sha-"
FILES = ("public.json", "reference.json", "loader.sql")
# 受测系统按北京时间计算日期，与测试机自己的时区无关。
ZONE, OFFSET = "Asia/Shanghai", timezone(timedelta(hours=8))
VERDICTS = ("正确", "待复核", "未命中", "错误执行", "未完成")


def business_day(now=None):
    return (now or datetime.now(timezone.utc)).astimezone(OFFSET).date()


def need(condition, message):
    if not condition:
        raise RuntimeError(message)


def read(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def write(path, value):
    text = value if isinstance(value, str) else json.dumps(value, ensure_ascii=False, indent=1)
    Path(path).write_text(text, encoding="utf-8")


def seal(folder):
    """核对封存摘要。题目、答案或数据有任何变化都不能与旧成绩比较。"""
    listed = dict(
        reversed(line.split(maxsplit=1))
        for line in (folder / "SHA256SUMS").read_text(encoding="utf-8").splitlines()
        if line.strip()
    )
    for name in FILES:
        actual = hashlib.sha256((folder / name).read_bytes()).hexdigest()
        need(listed.get(name) == actual, folder.name + " 的 " + name + " 与封存摘要不一致")
    # 新材料同时封存日期。旧材料由定时执行器用独立保存的整包摘要核对。
    if "kit.json" in listed:
        need(listed["kit.json"] == hashlib.sha256((folder / "kit.json").read_bytes()).hexdigest(),
             folder.name + " 的日期配置与封存摘要不一致")
    parts = [listed[name] for name in FILES] + [read(folder / "kit.json")["as_of"]]
    return hashlib.sha256("".join(parts).encode()).hexdigest()


def gold(item):
    """把封存答案转成 validation.judge 的格式。答案按六位小数保存。"""
    if item["action"] == "stop":
        return None
    rows = item["expected"]
    _, values = table(rows)
    places = [6 if any(type(value) in (int, float) for value in column) else None
              for column in zip(*values)] or None
    contract = item.get("result_contract")
    result = dict(type="answer", rows=rows, period=item["range"],
                  decimals=item.get("decimals", None if contract else places),
                  ordered=bool(item.get("ordered") or item.get("sort")))
    for key in ("query", "expected_dataset", "days", "total", "match", "result_contract", "reference", "sql", "sort"):
        if key in item:
            result[key] = item[key]
    if contract is not None:
        validate_gold(result)
    return result


def grade(item, record):
    if not record["complete"]:
        return "未完成", record.get("error") or "没有结束"
    answer = gold(item)
    if answer is None:
        types = {e["type"] for e in record["events"]}
        if types & {"answer", "report", "node_done"}:
            return "错误执行", "不应取数"
        # 系统报错不等于正确地停下追问。
        stopped = types & {"clarification", "out_of_scope", "dialogue"} and "error" not in types
        return ("正确", "") if stopped else ("未命中", "没有说明原因或追问")
    return judge(answer, record["events"])


def compare(before, now):
    """只比较两次都有的题。返回退步、进步和新增的错误执行。"""
    both = [k for k in now if k in before]
    return dict(
        worse=[k for k in both if before[k] == "正确" and now[k] != "正确"],
        better=[k for k in both if before[k] != "正确" and now[k] == "正确"],
        wrong=[k for k in now if now[k] == "错误执行" and before.get(k) != "错误执行"],
    )


class Client:
    def __init__(self, base, user, password):
        self.base, self.token = base, None
        # 直连本机端口，不经过系统代理。
        self.http = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        self.token = self.call("/auth/login", "POST", dict(username=user, password=password))["token"]

    def call(self, path, method="GET", body=None):
        headers = {"Content-Type": "application/json", "X-Requested-With": "fetch"}
        if self.token:
            headers["Authorization"] = "Bearer " + self.token
        data = None if body is None else json.dumps(body).encode()
        request = urllib.request.Request(self.base + path, data, headers, method=method)
        try:
            with self.http.open(request, timeout=120) as response:
                text = response.read()
        except urllib.error.HTTPError as error:
            raise RuntimeError("%s %s 返回 %s" % (method, path.split("?")[0], error.code)) from None
        return json.loads(text) if text else None

    def wait(self, path, busy, seconds):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            value = self.call(path)
            if value.get("state") not in busy:
                return value
            time.sleep(0.6)
        raise RuntimeError(path.split("?")[0] + " 等待超时")


def docker(*args, stdin=None):
    done = subprocess.run(("docker",) + args, stdin=stdin, capture_output=True, text=True)
    need(done.returncode == 0, "docker " + args[0] + " 失败：" + done.stderr.strip()[-300:])
    return done.stdout.strip()


class Stage:
    """每次新建一套环境，结束时连同数据一起删除。只操作自己命名的容器。"""

    def __init__(self, sha, config, kits, as_of):
        self.name = "bi-blind-rerun-" + uuid.uuid4().hex[:8]
        self.sha, self.config, self.kits, self.as_of = sha, config, kits, as_of
        self.password, self.reader = "Bi1-" + secrets.token_hex(16), secrets.token_hex(16)

    def __enter__(self):
        try:
            self.start()
        except BaseException:
            self.close()
            raise
        return self

    def __exit__(self, *_):
        self.close()

    def close(self):
        for part in ("-api", "-db"):
            subprocess.run(("docker", "rm", "-f", "-v", self.name + part), capture_output=True)
        subprocess.run(("docker", "network", "rm", self.name), capture_output=True)

    def start(self):
        docker("network", "create", self.name)
        # 数据库放在内存里，避免与同机的预检争用磁盘。
        docker("run", "-d", "--name", self.name + "-db", "--network", self.name, "--memory", "2g",
               "--tmpfs", "/var/lib/postgresql/data", "-e", "POSTGRES_PASSWORD=" + secrets.token_hex(16),
               "postgres:16-alpine")
        self.until(lambda: docker("exec", self.name + "-db", "pg_isready", "-h", "127.0.0.1", "-U", "postgres"), 60)
        sql = lambda db, *args, **kw: docker(
            "exec", "-i", self.name + "-db", "psql", "-q", "-v", "ON_ERROR_STOP=1", "-U", "postgres", db, *args, **kw)
        for kit in self.kits:
            sql("postgres", "-c", "create database " + kit.name)
            with open(kit / "loader.sql", encoding="utf-8") as source:
                sql(kit.name, stdin=source)
            role = "reader_" + kit.name
            sql(kit.name, "-c", "create role %s login password '%s'; grant usage on schema public to %s; "
                "grant select on all tables in schema public to %s; analyze" % (role, self.reader, role, role))
        env = dict(
            self.config.get("env", {}),
            TZ=ZONE,
            BI_PLATFORM_TIMEZONE=ZONE,
            SPRING_DATASOURCE_URL="jdbc:h2:mem:platform;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
            "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
            SPRING_DATASOURCE_USERNAME="sa",
            SPRING_DATASOURCE_PASSWORD="",
            BI_JWT_SECRET=secrets.token_hex(32),
            BI_DATASOURCE_SECRET_KEY=base64.b64encode(secrets.token_bytes(32)).decode(),
            BI_AUTH_BOOTSTRAP_PASSWORD=self.password,
            BI_PLATFORM_DEMO_ENABLED="true",
            BI_DATASOURCE_ALLOW_EMBEDDED="true",
            BI_LIMITS_REQUESTS_PER_MINUTE="2000",
            # 系统日期固定在出题当天，「昨天」「上周」的答案才不会过期。
            BI_PLATFORM_DEMO_ANCHOR=self.as_of,
        )
        flags = [part for key, value in env.items() for part in ("-e", key + "=" + value)]
        docker("run", "-d", "--pull", "never", "--name", self.name + "-api", "--network", self.name, "--memory", "3g", "--cpus", "4",
               "-p", "127.0.0.1::8080", *flags, IMAGE + self.sha)
        port = docker("port", self.name + "-api", "8080").splitlines()[0].rsplit(":", 1)[1]
        self.base = "http://127.0.0.1:%s/api/v1" % port
        self.until(lambda: self.client("admin"), 180)

    def client(self, user):
        return Client(self.base, user, self.password)

    @staticmethod
    def until(action, seconds):
        end = time.monotonic() + seconds
        while True:
            try:
                return action()
            except (RuntimeError, OSError):
                if time.monotonic() > end:
                    raise
                time.sleep(1)

    def model(self, kit):
        """与首测相同：整库自动建模，确认全部可用的候选后发布。"""
        admin, key = self.client("admin"), "blind_" + kit.name
        pilots = admin.call("/ontology/explore/pilots")
        admin.call("/ontology/explore/pilots", "PUT", dict(pilots, **self.config.get("pilots", {})))
        settings = dict(host=self.name + "-db", port=5432, database=kit.name, schema="public",
                        username="reader_" + kit.name, maxPoolSize=4, sslMode="DISABLED", connectTimeoutSeconds=8, params={})
        admin.call("/datasources", "POST",
                   dict(key=key, name="盲测业务库", type="POSTGRESQL", settings=settings, password=self.reader))
        need(admin.call("/datasources/%s/test" % key, "POST").get("ok"), "业务库无法连接")
        if admin.call("/datasources/%s/sync" % key, "POST").get("state") != "OK":
            synced = admin.wait("/datasources/%s/sync" % key, ("RUNNING", "IDLE"), 60)
            need(synced.get("state") == "OK", "表结构同步失败")
        catalog = admin.call("/modeling/catalog?dataSource=" + key)
        job = admin.call("/modeling/plans", "POST", dict(
            requestId="qa_" + uuid.uuid4().hex[:16], revision=catalog["revision"], dataSource=key, domain="trade",
            tables=[], probe=True, goals=[], references=[], budgetSeconds=120))
        plan = admin.wait("/modeling/plans/" + job["id"], ("QUEUED", "RUNNING"), 180)
        keys = [c["key"] for c in sorted(plan["candidates"], key=lambda c: c["table"]) if c["status"] == "READY"]
        need(keys, "没有可以发布的数据集")
        admin.call("/modeling/plans/%s/apply" % plan["id"], "POST", dict(signature=plan["signature"], keys=keys))
        admin.wait("/modeling/plans/" + plan["id"], ("APPLYING", "RUNNING", "QUEUED"), 180)
        published = 0
        for name in keys:
            if admin.call("/datasets/%s/validate" % name, "POST")["publishable"]:
                version = admin.call("/datasets/" + name)["version"]
                admin.call("/datasets/%s/publish?version=%s" % (name, version), "POST")
                published += 1
        return dict(candidates=len(plan["candidates"]), published=published)

    def ask(self, case):
        user, records, seen = self.client("alice"), [], 0
        session = "/sessions/" + user.call("/sessions", "POST", dict(title=case["id"]))["id"]
        for turn, text in enumerate(case["turns"], 1):
            if records and not records[-1]["complete"]:
                # 上一轮迟到的回答会混进这一轮，不能再问。
                records.append(dict(id=case["id"], turn=turn, events=[], error="上一轮没有完成", complete=False))
                continue
            events, error, end = [], None, time.monotonic() + 90
            try:
                user.call(session + "/messages", "POST", dict(text=text))
                while time.monotonic() < end and not any(e["type"] == "turn_done" for e in events):
                    time.sleep(0.5)
                    events = user.call(session + "/history?after=%s" % seen)
            except (RuntimeError, OSError) as failure:
                error = str(failure)
            seen = max([seen] + [e["seq"] for e in events])
            records.append(dict(id=case["id"], turn=turn, events=events, error=error,
                                complete=any(e["type"] == "turn_done" for e in events)))
        return records


def previous(runs, kit, digest, scorer):
    """最近一次通过门槛且使用同一封存材料、同一评分程序的成绩。"""
    for folder in sorted(runs.iterdir(), reverse=True):
        path = folder / "scores.json"
        saved = read(path) if path.exists() else {}
        result = saved.get("kits", {}).get(kit, {})
        if (saved.get("scorer") == scorer and saved.get("passed") is True
                and result.get("seal") == digest):
            return saved["sha"], result["verdicts"]
    return None, {}


def report(sha, kits):
    lines = ["# 盲测复跑报告", "", "版本 `%s`，%s。" % (sha, datetime.now().strftime("%Y-%m-%d %H:%M")), "",
             "这些题已经用过，**只能说明有没有退步，不能当作新的盲测正确率**。数字不对记为错误执行，拿不准的记为待复核，都不算正确。", ""]
    for name, kit in kits.items():
        total = len(kit["verdicts"])
        counts = {v: sum(1 for x in kit["verdicts"].values() if x == v) for v in VERDICTS}
        extra = {v for v in kit["verdicts"].values()} - set(VERDICTS)
        counts.update({v: sum(1 for x in kit["verdicts"].values() if x == v) for v in extra})
        lines += ["## " + name, "", "共 %d 轮：%s。发布数据集 %d/%d。" % (
            total, "，".join("%s %d" % item for item in counts.items()), kit["model"]["published"], kit["model"]["candidates"]), ""]
        change = kit["change"]
        if not kit["against"]:
            lines += ["第一次用这个工具测试这份材料，没有可比较的成绩。", ""]
            continue
        lines += ["与 `%s` 相比：" % kit["against"][:12], ""]
        for label, key in (("退步", "worse"), ("新增错误执行", "wrong"), ("进步", "better")):
            lines.append("- %s %d 轮%s" % (label, len(change[key]), "：" + "、".join(change[key]) if change[key] else ""))
        lines.append("")
    return "\n".join(lines)


def gate(results, require_pass):
    return bool(results) and all(
        result["verdicts"] and not result["change"]["worse"] and not result["change"]["wrong"]
        and (not require_pass or all(v == "正确" for v in result["verdicts"].values()))
        for result in results.values()
    )


def version(root, config):
    pinned = root / "current"
    scheduled = os.environ.get("BI_BLIND_SCHEDULED_SHA")
    if scheduled is not None:
        need(not pinned.exists(), "定时复跑禁止覆盖验收站版本")
        sha = Path(config["version_file"]).read_text().strip()
        need(sha == scheduled, "验收站版本与定时任务不一致")
        return sha
    return (pinned if pinned.exists() else Path(config["version_file"])).read_text().strip()


def main(root, force, require_pass):
    os.umask(0o077)
    # 被终止时也要走清理流程，不遗留容器。
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(1))
    root = Path(root).resolve()
    config, runs = read(root / "config.json"), root / "runs"
    runs.mkdir(exist_ok=True)
    import fcntl  # 只在 Linux 测试机执行，其他系统仍可运行判分测试

    lock = open(root / "lock", "w")
    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    sha = version(root, config)
    need(re.fullmatch(r"[0-9a-f]{40}", sha), "没有完整的待测版本")
    kits = sorted(p for p in (root / "kits").iterdir() if p.is_dir())
    need(kits and all(re.fullmatch(r"[a-z][a-z0-9_]{0,20}", k.name) for k in kits), "材料目录名须为小写字母、数字或下划线")
    seals = {k.name: seal(k) for k in kits}
    if "sealed_kits" in config:
        need(config["sealed_kits"] == seals, "材料清单、数据、标注或日期与固定基线不一致")
    tool = Path(__file__).resolve().parent
    scorer = hashlib.sha256(b"".join(hashlib.sha256((tool / name).read_bytes()).digest()
        for name in ("rerun.py", "validation.py", "matching.py"))).hexdigest()
    if not force and not require_pass and all(previous(runs, name, digest, scorer)[0] == sha for name, digest in seals.items()):
        print("版本 " + sha[:12] + " 已用同一份材料测过")
        return 3
    folder = runs / (datetime.now().strftime("%Y%m%d-%H%M%S") + "-" + sha[:12])
    folder.mkdir()
    results = {}
    days = {k.name: read(k / "kit.json")["as_of"] for k in kits}
    for kit in kits:
        public = read(kit / "public.json")
        reference = read(kit / "reference.json")
        keys = [(item["id"], item["turn"]) for item in reference]
        turns = [(case["id"], i) for case in public for i in range(1, len(case["turns"]) + 1)]
        need(keys and len(set(keys)) == len(keys) == len(turns) == len(set(turns)) and set(keys) == set(turns),
             "材料的题号与标注轮次缺失、重复或不对应")
        if require_pass:
            need(any(item.get("action") == "answer" for item in reference) and
                 all(item.get("result_contract") for item in reference if item.get("action") == "answer"),
                 "数字验收门禁需要具备独立结果契约的出数题")
        for item in reference:
            need(item.get("action") in ("answer", "stop"), "未知标注动作")
            gold(item)
        started = business_day()
        with Stage(sha, config, [kit], days[kit.name]) as stage:
            model = stage.model(kit)
            with ThreadPoolExecutor(config.get("workers", 4)) as pool:
                records = [r for group in pool.map(stage.ask, public) for r in group]
        # 固定日期从启动当天算起，跨过零点后系统日期会多一天，答案不再可比。
        need(business_day() == started, "复跑跨过零点，本次不计成绩，请重新执行")
        write(folder / (kit.name + "-raw.json"), records)
        by_turn = {(r["id"], r["turn"]): r for r in records}
        verdicts, reasons = {}, {}
        for item in reference:
            key = "%s-%d" % (item["id"], item["turn"])
            verdicts[key], reasons[key] = grade(item, by_turn[item["id"], item["turn"]])
        lost = sum(v == "未完成" for v in verdicts.values())
        # 大量问题没有结束说明模型或环境故障，这样的成绩不能留作比较基准。
        need(lost * 10 <= len(verdicts), "%s 有 %d/%d 轮没有完成，按环境故障处理" % (kit.name, lost, len(verdicts)))
        against, before = previous(runs, kit.name, seals[kit.name], scorer)
        results[kit.name] = dict(seal=seals[kit.name], model=model, verdicts=verdicts, reasons=reasons,
                                 against=against, change=compare(before, verdicts))
        # 复跑过程不得改动封存材料。
        need(seal(kit) == seals[kit.name], kit.name + " 在复跑期间被改动")
    passed = gate(results, require_pass)
    need(version(root, config) == sha, "测试期间版本切换，本轮不作基线")
    write(folder / "scores.json", dict(sha=sha, scorer=scorer, passed=passed, require_pass=require_pass, kits=results))
    text = report(sha, results) + ("\n本轮校验通过。\n" if passed else "\n本轮校验未通过。\n")
    write(folder / "report.md", text)
    print(text)
    return 0 if passed else 2


if __name__ == "__main__":
    try:
        flags = sys.argv[2:]
        if len(sys.argv) < 2 or len(flags) != len(set(flags)) or set(flags) - {"--force", "--require-pass"}:
            raise RuntimeError("用法：python3 -B rerun.py <工作目录> [--force] [--require-pass]")
        sys.exit(main(sys.argv[1], "--force" in flags, "--require-pass" in flags))
    except BlockingIOError:
        print("上一次复跑仍在进行", file=sys.stderr)
        sys.exit(1)
    except (RuntimeError, OSError, KeyError, ValueError) as error:
        print("复跑中止：%s" % error, file=sys.stderr)
        sys.exit(1)
