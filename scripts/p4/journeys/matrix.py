"""在已初始化的隔离演示实例上成组评测。仅回环地址，仅练习，禁止写入准入。"""

from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import random
from time import monotonic

from run import BI, SWITCHES
from validation import (
    judge,
    load_pack,
    picked_dataset,
    picking,
    require,
    same,
    summarize,
)
from journeys.evidence import canonical, digest, identifier, load, outside, verify


MODES = ("OFF", "SHADOW", "ACTIVE")
TYPES = (
    "answer",
    "clarification",
    "error",
    "out_of_scope",
    "dialogue",
    "plan_proposed",
    "report",
)


def fingerprint(data):
    return hashlib.sha256(
        json.dumps(data, sort_keys=True, allow_nan=False).encode()
    ).hexdigest()


def shadow_view(events):
    """只忽略运行实例标识和易变时间，不放过显示文字、候选、日期、排序或返回值。"""
    replies = []
    for event in events:
        if event["type"] not in TYPES:
            continue
        payload = dict(event["payload"])
        payload.pop("evidenceId", None)
        if event["type"] == "answer":
            result = dict(payload["result"])
            for key in ("resultId", "executedAt", "cached"):
                result.pop(key, None)
            payload["result"] = result
        replies.append((event["type"], payload))
    return replies


def changed(off, shadow):
    """不把‘两侧都没有回复’当成影子模式没有影响的证据。"""
    left, right = shadow_view(off), shadow_view(shadow)
    if not left or not right:
        return ["MISSING_REPLY"]
    if [kind for kind, _ in left] != [kind for kind, _ in right]:
        return ["EVENT_TYPE"]
    keys = set()
    for (_, a), (_, b) in zip(left, right):
        for key in set(a) | set(b):
            if key not in a or key not in b or canonical(a[key]) != canonical(b[key]):
                keys.add(
                    key
                    if key
                    in (
                        "query",
                        "result",
                        "options",
                        "text",
                        "question",
                        "conditions",
                        "frame",
                        "dataset",
                        "understood",
                        "suggestions",
                        "code",
                    )
                    else "OTHER"
                )
    return sorted(keys)


def snapshot(clients, modes, actors, steward):
    config = {}
    for mode in modes:
        admin = clients[mode, steward]
        switches = {name: admin.call("GET", path) for name, path in SWITCHES.items()}
        choice = switches["dataset-choice"]
        require(choice["mode"] == mode, "自动选择模式与端口顺序不匹配")
        hint = switches["hints"]
        result = dict(
            hintMode=hint["mode"],
            hintVersion=hint["version"],
            concepts=fingerprint(hint["active"]["concepts"]),
            actors={},
            choiceRevision=choice.get("revision"),
        )
        for actor in actors:
            client = clients[mode, actor]
            me = client.call("GET", "/auth/me")
            catalog = client.call("GET", "/semantic/catalog")
            holidays = client.call("GET", "/holidays")
            identity = {
                k: me.get(k)
                for k in (
                    "tenant",
                    "userId",
                    "roles",
                    "clearance",
                    "workspace",
                    "groups",
                    "attributes",
                )
            }
            require(identity["tenant"] and identity["userId"], "缺少身份信息")
            result["actors"][actor] = fingerprint(
                [identity, catalog, [(y["year"], y["days"]) for y in holidays["years"]]]
            )
        config[mode] = result
        require(same(result, config[modes[0]]), "实例身份、目录、词义或日历不一致")
    # 单实例对照按顺序运行，已核实模式，摘要只比较不应随模式变化的部分。
    return fingerprint(config[modes[0]] if len(modes) == 1 else config)


def score_modes(cases, families, results):
    per_mode = {}
    for mode, runs in results.items():
        require(runs.keys() == cases.keys(), "未完成全部问题")
        verdicts = {k: v["verdict"] for k, v in runs.items()}
        stats = summarize(verdicts)
        executed = sum(v["executed"] for v in runs.values())
        stats["executions"] = executed
        stats["wrongPerExecution"] = (
            stats["counts"].get("错误执行", 0) / executed
            if executed and not stats["unresolved"]
            else None
        )
        stats["replies"] = dict(Counter(v["reply"] for v in runs.values()))
        stats["selection"] = picking(
            verdicts, {k: True for k, v in runs.items() if v["picked"]}
        )
        clusters = defaultdict(list)
        for k, v in verdicts.items():
            clusters[families[k]["cluster"]].append(v == "正确")
        stats["clusters"] = len(clusters)
        stats["allCorrectClusters"] = sum(all(values) for values in clusters.values())
        stats["byTask"] = {}
        stats["byOrigin"] = {}
        for label, field in (("stratum", "byTask"), ("domain", "byOrigin")):
            for group in sorted(
                {v.get(label, "unclassified") for v in families.values()}
            ):
                stats[field][identifier(group)] = dict(
                    Counter(
                        value
                        for key, value in verdicts.items()
                        if families[key].get(label, "unclassified") == group
                    )
                )
        stats["cases"] = runs
        per_mode[mode] = stats
    return per_mode


def output_json(path, data):
    with path.open("x", encoding="utf8", newline="\n") as out:
        json.dump(data, out, ensure_ascii=False, allow_nan=False, indent=2)
        out.write("\n")


def run_matrix(args):
    ports = args.ports
    require(
        len(ports) in (2, 3)
        and len(set(ports)) == len(ports)
        and all(0 < p < 65536 for p in ports),
        "需要回环 OFF、SHADOW 和可选 ACTIVE 端口",
    )
    modes = MODES[: len(ports)]
    root, path, output = map(outside, [args.frozen_root, args.pack, args.output])
    require(
        path.is_relative_to(root) and not output.is_relative_to(root),
        "输入必须已冻结，输出必须另存",
    )
    verify(root, args.manifest)
    pack_digest = load(args.manifest)["packDigest"]
    build = digest(args.jar)
    require(args.expected_build == build, "候选 JAR 摘要不匹配")
    cases, gold, manifest = load_pack(path / "input", smoke=True)
    require(same(manifest, load(path / "input/manifest.json")), "原 P4 清单不符")
    settings = load(path / "input/context.json")
    require(settings.get("model_id") == "rules", "本运行器只支持隔离规则实例")
    families_file = path / "families.json"
    if args.first:
        require(
            "ACTIVE" in modes and families_file.is_file(),
            "首次留出需三种模式和共享题族索引",
        )
    families = (
        load(families_file)
        if families_file.is_file()
        else {k: {"cluster": v["family"]} for k, v in cases.items()}
    )
    require(
        families.keys() == cases.keys()
        and all(x["cluster"] for x in families.values()),
        "题族索引不完整",
    )
    pack_id = identifier(args.pack_id)
    actors = {identifier(c["actor"]) for c in cases.values()} | {
        identifier(settings["steward"])
    }
    clients = {
        (mode, actor): BI(port, actor, True)
        for mode, port in zip(modes, ports)
        for actor in actors
    }
    begin = snapshot(clients, modes, actors, settings["steward"])
    config = dict(
        schema="JourneyMatrix/v1",
        packId=pack_id,
        packDigest=pack_digest,
        questionDigest=manifest["files"]["cases.jsonl"],
        modelId="rules",
        clock=settings["as_of"],
        build=build,
        modes=modes,
        startSnapshot=begin,
        seed=args.seed,
        exercise=True,
        first=args.first,
        familySource="cluster" if families_file.is_file() else "legacy-item",
    )
    output.mkdir()
    if args.first:
        output_json(root.parent / ("first-" + pack_digest + ".json"), config)
    output_json(output / "started.json", config)
    keys = list(cases)
    random.Random(args.seed).shuffle(keys)
    results = {mode: {} for mode in modes}
    drift = {}
    missing = []
    with (
        (output / "observations.jsonl").open("x", encoding="utf8", newline="\n") as log,
        ThreadPoolExecutor(max_workers=len(modes)) as pool,
    ):
        for n, key in enumerate(keys):
            case = cases[key]
            calls = {}
            started = monotonic()
            for mode in modes[n % len(modes) :] + modes[: n % len(modes)]:
                calls[mode] = pool.submit(
                    clients[mode, case["actor"]].ask, case, "rules"
                )
            try:
                captures = {mode: call.result() for mode, call in calls.items()}
            except Exception as error:
                output_json(
                    output / "interrupted.json",
                    dict(caseId=key, error=type(error).__name__),
                )
                raise ValueError("请求失败或清理未完成，已封存本次尝试") from None
            for mode, events in captures.items():
                verdict, _ = judge(gold[key], events)
                replies = [e for e in events if e["type"] in TYPES]
                if not replies:
                    missing.append((mode, key))
                results[mode][key] = dict(
                    verdict=verdict,
                    reply=replies[-1]["type"] if replies else "missing",
                    executed=any(e["type"] == "answer" for e in replies),
                    picked=bool(picked_dataset(events)),
                )
                log.write(
                    json.dumps(
                        dict(caseId=key, mode=mode, replies=replies),
                        ensure_ascii=False,
                        allow_nan=False,
                    )
                    + "\n"
                )
            log.flush()
            changes = changed(captures["OFF"], captures["SHADOW"])
            if changes:
                drift[key] = changes
            if (n + 1) % 20 == 0:
                print(
                    pack_id,
                    n + 1,
                    "/",
                    len(cases),
                    "last round",
                    round(monotonic() - started, 2),
                    flush=True,
                )
    end = snapshot(clients, modes, actors, settings["steward"])
    require(
        begin == end and digest(args.jar) == build, "构建、目录、授权或开关发生变化"
    )
    verify(root, args.manifest)
    summaries = score_modes(cases, families, results)
    for mode, stats in summaries.items():
        print(mode, stats["counts"])
    print("OFF / SHADOW differences", len(drift))
    ok = (
        not drift
        and not missing
        and all(
            not s["unresolved"] and not s["counts"].get("错误执行")
            for s in summaries.values()
        )
    )
    transitions = {}
    if "ACTIVE" in modes:
        for key in keys:
            before = results["OFF"][key]
            after = results["ACTIVE"][key]
            if (
                before["reply"] != after["reply"]
                or before["verdict"] != after["verdict"]
            ):
                transitions[key] = [
                    before["reply"],
                    before["verdict"],
                    after["reply"],
                    after["verdict"],
                ]
    output_json(
        output / "matrix.json",
        dict(
            config,
            endSnapshot=end,
            summary=summaries,
            missing=missing,
            shadowChanges=drift,
            switchChanges=transitions,
            observationsDigest=digest(output / "observations.jsonl"),
            safetyPassed=ok,
        ),
    )
    return 0 if ok else 1
