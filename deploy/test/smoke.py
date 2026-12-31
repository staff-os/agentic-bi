#!/usr/bin/env python3
"""测试环境验收：页面、登录、身份和一次真实问数。只用演示数据，结束后删除验收会话。"""
import json
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

env = dict(
    line.split("=", 1) for line in open(sys.argv[1], encoding="utf-8").read().splitlines() if "=" in line
)
host = env["BI_TEST_LISTEN"]
base = "http://%s:%s" % ("127.0.0.1" if host == "0.0.0.0" else host, env["BI_TEST_PORT"])
# 直连测试机自己的端口，不经过系统代理。
opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))


def call(method, path, body=None, token=None):
    headers = {"Content-Type": "application/json", "X-Requested-With": "fetch"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = None if body is None else json.dumps(body).encode()
    request = urllib.request.Request(base + path, data=data, headers=headers, method=method)
    try:
        with opener.open(request, timeout=30) as response:
            return response.status, response.read().decode("utf-8")
    except urllib.error.HTTPError as error:
        return error.code, error.read().decode("utf-8", "replace")


def need(condition, message):
    if not condition:
        raise SystemExit("验收失败：" + message)


def sign_in():
    account = {"username": "admin", "password": env["BI_TEST_PASSWORD"]}
    status, text = call("POST", "/api/v1/auth/login", account)
    if status == 401:
        # 首次启动时系统要求修改初始密码，改成另一个只保存在测试机的密码。
        first = {"username": "admin", "password": env["BI_AUTH_BOOTSTRAP_PASSWORD"]}
        status, text = call("POST", "/api/v1/auth/login", first)
        need(status == 200, "初始账号无法登录，状态码 %s" % status)
        change = {"currentPassword": first["password"], "newPassword": account["password"]}
        status, text = call("POST", "/api/v1/auth/password", change, json.loads(text)["token"])
        need(status == 200, "无法修改初始密码，状态码 %s" % status)
        status, text = call("POST", "/api/v1/auth/login", account)
    need(status == 200, "无法登录，状态码 %s" % status)
    return json.loads(text)["token"]


def answered(events):
    """本轮结束后核对回答，未结束时返回否。"""
    if not any(event["type"] == "turn_done" for event in events):
        return False
    answers = [event["payload"] for event in events if event["type"] == "answer"]
    need(answers, "问数没有得到回答，事件为 " + "、".join(event["type"] for event in events))
    metrics = [item["metric"] for item in answers[-1].get("query", {}).get("metrics", [])]
    need(metrics == ["gmv"] and re.search(r"\d", answers[-1]["text"]), "问数结果不正确")
    return True


status, text = call("GET", "/")
need(status == 200 and '<div id="root"' in text, "首页无法打开，状态码 %s" % status)
asset = re.search(r'<script[^>]+src="([^"]+\.js)"', text)
script = asset and urllib.parse.urlparse(urllib.parse.urljoin(base + "/", asset.group(1))).path
need(script and call("GET", script)[0] == 200, "页面脚本无法加载")
need(call("GET", "/api/v1/auth/me")[0] == 401, "未登录也能读取身份")
token = sign_in()
status, text = call("GET", "/api/v1/auth/me", token=token)
need(status == 200 and "admin" in json.loads(text)["roles"], "管理员身份不正确")
status, text = call("POST", "/api/v1/sessions", {"title": "部署验收"}, token)
need(status == 200, "无法创建会话，状态码 %s" % status)
session = "/api/v1/sessions/" + json.loads(text)["id"]
try:
    status, text = call("POST", session + "/messages", {"text": "上月GMV"}, token)
    need(status in (200, 202), "无法提问，状态码 %s" % status)
    deadline = time.time() + 60
    done = False
    while time.time() < deadline and not done:
        time.sleep(1)
        status, text = call("GET", session + "/history", token=token)
        need(status == 200, "无法读取回答，状态码 %s" % status)
        done = answered(json.loads(text))
    need(done, "问数 60 秒内没有完成")
finally:
    call("DELETE", session, token=token)
print("[测试环境] 验收通过：页面、登录、身份、问数")
