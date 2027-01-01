#!/usr/bin/env python3
"""用独立测试环境的真实接口验收页面、登录、权限和结构化问数结果。"""
import csv
import hashlib
import io
import json
import re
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


if __name__ == "__main__":
    try:
        env = dict(line.split("=", 1) for line in Path(sys.argv[1]).read_text().splitlines() if "=" in line)
        check(Site(env), sys.argv[2])
    except RuntimeError as error:
        sys.exit("验收失败：" + str(error))
    except (OSError, TypeError, ValueError, KeyError, IndexError) as error:
        sys.exit("验收失败：接口、配置或结果结构异常（" + type(error).__name__ + "）")
