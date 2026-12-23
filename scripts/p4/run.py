"""对已隔离的 BI 实例做配对验收，不向问数接口传递标注或业务库凭据。"""

import argparse
from collections import Counter
import json
import os
from pathlib import Path
import re
import time

import requests

from validation import (
    digest,
    indexed,
    load_pack,
    paired_cost,
    read_lines,
    normalize,
    require,
    same,
    score,
    summarize,
)


class BI:
    def __init__(self, port, actor, smoke):
        self.base = f"http://127.0.0.1:{port}/api/v1"
        self.session = requests.Session()
        self.session.trust_env = False
        if smoke:
            token = self.call("POST", "/dev/token/" + actor.lower())["token"]
        else:
            token = os.environ["P4_TOKEN_" + actor]
        self.session.headers["Authorization"] = "Bearer " + token

    def call(self, method, path, body=None):
        r = self.session.request(
            method, self.base + path, json=body, timeout=35, allow_redirects=False
        )
        if not 200 <= r.status_code < 300:
            raise RuntimeError("BI HTTP " + str(r.status_code))
        return r.json() if r.content else None

    def ask(self, case, model_id):
        sid = self.call("POST", "/sessions", {"title": "P4"})["id"]
        require(re.fullmatch("[A-Za-z0-9_-]+", sid), "无效的会话编号")
        path = "/sessions/" + sid
        try:
            self.call(
                "POST",
                path + "/messages",
                {
                    "text": case["question"],
                    "datasets": case["datasets"],
                    "modelId": model_id,
                    "fresh": True,
                },
            )
            deadline = time.monotonic() + 65
            while time.monotonic() < deadline:
                history = self.call("GET", path + "/history")
                if any(e["type"] == "turn_done" for e in history):
                    return history
                time.sleep(0.12)
            raise TimeoutError()
        finally:
            try:
                self.call("DELETE", path)
            except Exception as error:
                raise RuntimeError("临时会话清理失败，停止后续测试") from error

    def advice(self, key, source):
        require(re.fullmatch("[a-zA-Z0-9_-]+", key), "数据集编号有误")
        path = "/datasets/" + key
        view = self.call("GET", path)
        require(view["draft"]["dataSource"] == source, "草稿数据源与验收范围不符")
        return self.call(
            "POST", path + "/model-suggestions?version=" + str(view["version"]), view["draft"]
        )


def model_check(label, advice):
    # 精确比较复合键，不能只检查是否发现了目标表。
    def relation(r):
        return r["table"], tuple(sorted((k["baseColumn"], k["lookupColumn"]) for k in r["keys"]))

    wanted = Counter(relation(r) for r in label["relations"])
    found = Counter(relation(r) for r in advice["relations"] if r["status"] == "READY")
    fields = {f["key"]: f["name"] for f in advice["fields"]}
    expected = label["fields"]
    require(expected and label["reference"], "建模标注需要字段和依据")
    return dict(
        grain_ok=advice["grain"] == label["grain"],
        fields=len(expected),
        correct_fields=sum(fields.get(k) == v for k, v in expected.items()),
        expected_links=wanted.total(),
        correct_links=(wanted & found).total(),
        unexpected_links=(found - wanted).total(),
        missing_links=(wanted - found).total(),
    )


def extra_inputs(folder):
    models = folder / "models.jsonl"
    cost = folder / "maintenance.jsonl"
    return (
        indexed(read_lines(models)) if models.exists() else {},
        paired_cost(read_lines(cost)) if cost.exists() else None,
    )


def check_pair(clients, ports, steward, cases, smoke):
    versions = []
    excluded = set()
    for port, mode in zip(ports, ("OFF", "ACTIVE")):
        workspace = clients[port, steward].call("GET", "/semantic/hint-proposals")
        require(workspace["mode"] == mode, "实例本体开关与评测分组不符")
        versions.append(workspace["version"])
        for concept in workspace["active"]["concepts"]:
            for category in ("positive", "negative"):
                excluded.update(normalize(q) for q in concept[category])
    snapshots = {}
    for actor in {r["actor"] for r in cases.values()} | {steward}:
        pair = []
        for port in ports:
            client = clients[port, actor]
            identity = client.call("GET", "/auth/me")
            catalog = client.call("GET", "/semantic/catalog")
            holidays = client.call("GET", "/holidays")
            excluded.update(normalize(q) for q in catalog.get("verifiedQuestions", []))
            pair.append(
                (
                    {k: identity[k] for k in ("tenant", "userId", "roles", "clearance")},
                    catalog,
                    [(y["year"], y["days"]) for y in holidays["years"]],
                )
            )
        require(same(pair[0], pair[1]), "实例身份、权限、目录或节假日安排不一致")
        snapshots[actor] = digest(json.dumps(pair[0], sort_keys=True).encode())
    if not smoke:
        require(
            not any(normalize(c["question"]) in excluded for c in cases.values()),
            "命中已验证问句或本体示例，请从独立题集中移除",
        )
    return dict(versions=versions, catalogs=snapshots)


def execute(cases, answers, models, cost, ports, smoke, steward, model_id):
    require(ports[0] != ports[1] and all(0 < p <= 65535 for p in ports), "需要两个隔离实例")
    clients = {}
    for actor in {r["actor"] for r in cases.values()} | {steward}:
        require(re.fullmatch("[A-Z][A-Z0-9_]*", actor), "无效身份代号")
        for port in ports:
            client = BI(port, actor, smoke)
            clients[port, actor] = client

    snapshot = check_pair(clients, ports, steward, cases, smoke)
    modeling = {}
    for key, m in models.items():
        client = clients[ports[1], steward]
        modeling[key] = model_check(m, client.advice(m["dataset"], m["source"]))
    results = [{}, {}]
    for i, (key, case) in enumerate(cases.items()):
        # 交替请求顺序，减少负载或缓存热身只影响其中一组的情况。
        for side in (i % 2, 1 - i % 2):
            client = clients[ports[side], case["actor"]]
            try:
                history = client.ask(case, model_id)
                verdict = score(answers[key], history)
            except (requests.RequestException, TimeoutError):
                verdict = "运行失败"
            results[side][key] = verdict
    a, b = results
    require(snapshot == check_pair(clients, ports, steward, cases, smoke), "运行时目录或版本有变化")
    return dict(
        snapshot=snapshot,
        model_id=model_id,
        baseline=summarize(a),
        ontology=summarize(b),
        improved=[k for k in a if a[k] != "正确" and b[k] == "正确"],
        regressed=[k for k in a if a[k] == "正确" and b[k] != "正确"],
        details={k: [a[k], b[k]] for k in cases},
        modeling=modeling or None,
        maintenance=cost,
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("freeze", "run"))
    parser.add_argument("folder", type=Path)
    parser.add_argument("--ports", type=int, nargs=2, metavar=("OFF", "ACTIVE"))
    parser.add_argument("--smoke", action="store_true", help="仅限隔离的演示实例，不计入业务盲测")
    args = parser.parse_args()
    folder = args.folder.resolve()
    require(not folder.is_relative_to(Path(__file__).resolve().parents[2]), "验收材料须放在仓库外")
    cases, answers, manifest = load_pack(folder, args.smoke)
    models, cost = extra_inputs(folder)
    for filename in ("models.jsonl", "maintenance.jsonl"):
        if (folder / filename).exists():
            manifest["files"][filename] = digest((folder / filename).read_bytes())
    frozen = folder / "manifest.json"
    if args.action == "freeze":
        with frozen.open("x", encoding="utf8") as out:
            json.dump(manifest, out, indent=2)
        print("演练" if args.smoke else "待验收", len(cases), "题，输入已冻结")
        return
    require(
        args.ports and json.loads(frozen.read_text(encoding="utf8")) == manifest,
        "缺少端口或输入与冻结清单不同",
    )
    output = folder / ("smoke-report.json" if args.smoke else "report.json")
    require(not output.exists(), "已有结果，禁止覆盖")
    settings = json.loads((folder / "context.json").read_text(encoding="utf-8-sig"))
    report = execute(
        cases,
        answers,
        models,
        cost,
        args.ports,
        args.smoke,
        settings["steward"],
        settings.get("model_id", "rules"),
    )
    report["manifest"] = manifest
    report["status"] = (
        "仅演练"
        if args.smoke
        else "不完整"
        if any(report[k]["unresolved"] for k in ("baseline", "ontology"))
        or not models
        or not cost
        or cost["periods"] < 2
        else "待业务复核"
    )
    with output.open("x", encoding="utf8") as out:
        json.dump(report, out, ensure_ascii=False, indent=2)
    print(report["status"], len(cases), "题", output.name)


if __name__ == "__main__":
    main()
