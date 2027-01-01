#!/usr/bin/env python3
"""用独立测试环境的真实接口验收页面、登录、权限和结构化问数结果。"""
import csv
import hashlib
import io
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
from decimal import Decimal
from pathlib import Path

FILES = "/api/v1/question-files"
SESSIONS = "/api/v1/sessions"
ACCOUNTS = "/api/v1/accounts"
ANALYST = "bi.release-probe"
ANALYST_NAME = "发布验收分析师"
SAMPLE = "日期,区域,运费\n2017-01-02,甲,31.25\n,甲,12.50\n2018-02-01,乙,\n"


def need(condition, message):
    if not condition:
        raise RuntimeError(message)


class Site:
    def __init__(self, env):
        self.env = env
        host = env["BI_TEST_LISTEN"]
        self.base = "http://%s:%s" % ("127.0.0.1" if host == "0.0.0.0" else host, env["BI_TEST_PORT"])
        # 只直连测试机自己的端口。
        self.opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def request(self, method, path, body=None, token=None, status=200, content_type="application/json"):
        headers = {"Content-Type": content_type, "X-Requested-With": "fetch"}
        if token:
            headers["Authorization"] = "Bearer " + token
        if body is not None and not isinstance(body, bytes):
            body = json.dumps(body).encode()
        request = urllib.request.Request(self.base + path, data=body, headers=headers, method=method)
        try:
            with self.opener.open(request, timeout=20) as response:
                code, data = response.status, response.read()
        except urllib.error.HTTPError as error:
            code, data = error.code, b""
        # 错误只报告动作和状态码。路径可能包含临时会话和文件标识。
        allowed = (status,) if isinstance(status, int) else status
        need(code in allowed, f"{method} 请求返回 {code}，预期 {allowed}")
        return code, data

    def data(self, method, path, body=None, token=None, status=200):
        _, data = self.request(method, path, body, token, status)
        return json.loads(data, parse_float=Decimal) if data else None

    def login(self, user, password, temporary=None):
        path = "/api/v1/auth/login"
        credentials = {"username": user, "password": password}
        code, data = self.request("POST", path, credentials, status=(200, 401))
        if code == 200:
            return json.loads(data)["token"]
        if temporary is None:
            return None
        first = self.data("POST", path, {"username": user, "password": temporary})["token"]
        self.data("POST", "/api/v1/auth/password", {"currentPassword": temporary, "newPassword": password}, first)
        return self.data("POST", path, credentials)["token"]

    def analyst(self, admin):
        password = self.env["BI_TEST_ANALYST_PASSWORD"]
        accounts = self.data("GET", ACCOUNTS, token=admin)
        account = next((item for item in accounts if item["username"] == ANALYST), None)
        temporary = None
        if account is None:
            draft = {"username": ANALYST, "displayName": ANALYST_NAME, "roles": ["analyst"], "clearance": 0}
            temporary = self.data("POST", ACCOUNTS, draft, admin, 201)["password"]
        elif account.get("temporaryPassword"):
            # 创建账号后如果响应丢失，只为已识别的专用分析师重新签发初始密码。
            need(account.get("displayName") == ANALYST_NAME and account.get("roles") == ["analyst"]
                 and account.get("clearance") == 0 and account.get("enabled") is True,
                 "遇到无法识别的验收账号")
            temporary = self.data("POST", f"{ACCOUNTS}/{ANALYST}/password", token=admin)["password"]
        token = self.login(ANALYST, password, temporary)
        need(token, "专用分析师不能登录")
        self.request("GET", ACCOUNTS, token=token, status=403)
        roles = self.data("GET", "/api/v1/auth/me", token=token)["roles"]
        need("analyst" in roles and "admin" not in roles, "专用分析师角色不符")
        return token

    def upload(self, token):
        boundary = uuid.uuid4().hex
        parts = [
            'Content-Disposition: form-data; name="file"; filename="release.csv"\r\n'
            'Content-Type: text/csv\r\n\r\n' + SAMPLE,
            'Content-Disposition: form-data; name="measures"\r\n\r\nfield_3:SUM',
            'Content-Disposition: form-data; name="timeField"\r\n\r\nfield_1',
        ]
        body = (''.join(f"--{boundary}\r\n{part}\r\n" for part in parts) + f"--{boundary}--\r\n").encode()
        _, data = self.request("POST", FILES, body, token, content_type=f"multipart/form-data; boundary={boundary}")
        return json.loads(data)["key"]


def answer(events, dataset, expected):
    kinds = [event["type"] for event in events]
    if "turn_done" not in kinds:
        return False
    replies = [event["payload"] for event in events if event["type"] == "answer"]
    need(kinds.count("turn_done") == 1 and len(replies) == 1 and
         not {"error", "clarification", "plan_proposed"}.intersection(kinds), "问数没有正常完成一轮")
    payload = replies[0]
    result = payload.get("result") or {}
    scope = (result.get("lineage") or {}).get("datasets") or []
    need(scope == [dataset], "问数使用了其他数据范围")
    columns = result.get("columns") or []
    rows = result.get("rows") or []
    need(result.get("status") == "ok" and result.get("truncated") is False and
         result.get("rowCount") == 1 and len(rows) == 1 and len(columns) == 1 and
         columns[0].get("role") == "metric", "问数结果结构不符")
    value = rows[0].get(columns[0]["name"])
    need(isinstance(value, (int, Decimal)) and not isinstance(value, bool) and value == expected,
         "结构化问数金额与独立 CSV 合计不符")
    return True


def check(site, index_sha):
    _, index = site.request("GET", "/")
    need(hashlib.sha256(index).hexdigest() == index_sha, "服务返回的首页与运行镜像不一致")
    asset = re.search(rb'<script[^>]+src="\.?(/assets/[A-Za-z0-9._-]+\.js)"', index)
    need(asset, "首页缺少脚本入口")
    site.request("GET", asset[1].decode())
    site.request("GET", "/api/v1/auth/me", status=401)
    admin = site.login("admin", site.env["BI_TEST_PASSWORD"], site.env["BI_AUTH_BOOTSTRAP_PASSWORD"])
    need("admin" in site.data("GET", "/api/v1/auth/me", token=admin)["roles"], "管理员身份不正确")
    analyst = site.analyst(admin)
    key = site.upload(analyst)
    try:
        site.request("GET", FILES + "/" + key, token=admin, status=404)
        session = SESSIONS + "/" + site.data("POST", SESSIONS, {"title": "部署验收"}, analyst)["id"]
        try:
            site.request("POST", session + "/messages", {"text": "运费是多少", "datasets": [key]}, analyst, status=(200, 202))
            expected = sum(Decimal(row["运费"]) for row in csv.DictReader(io.StringIO(SAMPLE)) if row["运费"])
            deadline = time.monotonic() + 60
            while time.monotonic() < deadline:
                if answer(site.data("GET", session + "/history", token=analyst), key, expected):
                    break
                time.sleep(1)
            else:
                need(False, "问数 60 秒内没有完成")
        finally:
            site.request("DELETE", session, token=analyst, status=204)
    finally:
        site.request("DELETE", FILES + "/" + key, token=analyst, status=204)
    print('[测试环境] 验收通过：实际首页、静态脚本、管理员与分析师、越权反例、结构化金额和临时数据清理')


CHECKS = ["homepage", "script", "anonymous_401", "admin", "analyst_403", "other_owner_404",
          "amount", "cleanup"]


def runtime(project):
    """只取允许公开的容器字段，不读取完整的环境变量或挂载配置。"""
    def docker(*args):
        return subprocess.check_output(["docker", *args], text=True, timeout=8,
                                       stderr=subprocess.DEVNULL).strip()

    containers = docker("ps", "--filter", "label=com.docker.compose.project=" + project, "-q").split()
    template = ('{{index .Config.Labels "com.docker.compose.service"}} {{.Id}} {{.State.StartedAt}} '
                '{{.Image}} {{.State.Health.Status}}')
    result = {}
    for line in docker("inspect", "--format", template, *containers).splitlines():
        service, identity, started, image, health = line.split()
        need(service in ("bi-api", "bi-web", "bi-meta") and service not in result and health == "healthy",
             "无法确认唯一且健康的服务")
        result[service] = dict(container=identity, started=started, image=image)
    need(len(result) == 3, "缺少运行实例")
    return result


def accept(site, index_sha, report):
    root = report.parent.parent
    project = site.env["BI_TEST_PROJECT"]
    instances = runtime(project)
    check(site, index_sha)
    need(instances == runtime(project), "验收期间实例发生变化")
    evidence = dict(schema=1, project=project, commit=os.environ["BI_TEST_SHA"], checkedAt=int(time.time()),
                    port=int(site.env["BI_TEST_PORT"]), index=index_sha, instances=instances,
                    checks=CHECKS, log=report.name)
    data = json.dumps(evidence, sort_keys=True).encode()
    temp = root / "acceptance.json.tmp"
    temp.write_bytes(data)
    temp.replace(root / "acceptance.json")
    print("acceptance_sha256=" + hashlib.sha256(data).hexdigest())


def inspect_site(root):
    """和切换共用锁。读回执时只读取首页，禁止再次登录或创建问数会话。"""
    import fcntl
    if not (root / "lock").is_file():
        return dict(state="missing")
    with (root / "lock").open() as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_SH | fcntl.LOCK_NB)
        except BlockingIOError:
            return dict(state="in_progress")
        if (root / "pending").exists():
            return dict(state="in_progress")
        path = root / "acceptance.json"
        if not path.is_file():
            return dict(state="missing")
        data = path.read_bytes()
        evidence = json.loads(data)
        sha = (root / "current").read_text().strip()
        need(re.fullmatch("[0-9a-f]{40}", sha) and evidence["commit"] == sha, "当前版本不符")
        need(set(evidence) == {"schema", "project", "commit", "checkedAt", "port", "index", "instances",
                               "checks", "log"}, "回执字段异常")
        report = max((root / "checks").glob("*.log"))
        digest = hashlib.sha256(data).hexdigest()
        lines = report.read_text().splitlines()
        need(report.name == evidence["log"] and re.fullmatch(r"\d+-" + sha + r"\.log", report.name)
             and lines[-1] == "acceptance_sha256=" + digest, "验收记录不匹配")
        for part in ("api", "web"):
            image = evidence["instances"]["bi-" + part]["image"]
            need(f"[测试环境] {sha} {part} {image}" in lines, "缺少运行镜像核对记录")
        need(evidence["schema"] == 1 and evidence["checks"] == CHECKS, "验收项目不完整")
        if type(evidence["checkedAt"]) is not int or not 0 <= time.time() - evidence["checkedAt"] <= 86400:
            return dict(state="stale")
        site = Site(read_env(root / "env"))
        need(evidence["project"] == site.env["BI_TEST_PROJECT"]
             and evidence["port"] == int(site.env["BI_TEST_PORT"]), "环境不符")
        need(evidence["instances"] == runtime(evidence["project"]), "实例已更换或重启")
        _, page = site.request("GET", "/")
        need(hashlib.sha256(page).hexdigest() == evidence["index"], "首页已变化")
        return dict(state="verified", digest=digest, **evidence)


def read_env(path):
    return dict(line.split("=", 1) for line in path.read_text().splitlines() if "=" in line)


if __name__ == "__main__" and sys.argv[1:] == ["--evidence"]:
    try:
        print(json.dumps(inspect_site(Path.cwd())))
    except (RuntimeError, OSError, ValueError, IndexError, KeyError, TypeError, subprocess.SubprocessError):
        print('{"state":"invalid"}')
elif __name__ == "__main__":
    try:
        site = Site(read_env(Path(sys.argv[1])))
        if len(sys.argv) == 4:
            accept(site, sys.argv[2], Path(sys.argv[3]))
        else:
            check(site, sys.argv[2])
    except RuntimeError as error:
        sys.exit("验收失败：" + str(error))
    except (OSError, TypeError, ValueError, KeyError, IndexError, subprocess.SubprocessError) as error:
        sys.exit("验收失败：接口、配置或结果结构异常（" + type(error).__name__ + "）")
