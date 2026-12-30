"""智析 BI 受控任务执行器，无提交、推送、账号写入和发布接口。"""
import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import subprocess
import time

from monitor import measure
from proposer import propose, review
from queue_store import Queue, exclusive, save, stamp
from sandbox import BACKEND, ROOT, TRIAGE, blob, check, digest, git, test_path, verify

# 旧版仅覆盖已确认的测试方法所在文件，禁止向提案会话提供修复版业务源码。
DRILLS = {
    "metrics": ("1ad743302c68ffbc9ebb646af0e3bb64b95c1f3b", "aec287a6a7870b203858930d601cdc11b60833c3",
                "9/80000 的百分比精度有误，显示成0.01%"),
    "stream": ("a29359eb86916037dba297078b1345df0d6be8cd", "14a45f6d2e4803e4b38aa9f202789b525ae54ba4",
               "切换模型后旧连接中断，新的标签页也收不到回复"),
}
SAFE = {"precision", "ranking"}


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def main_sha():
    return git("rev-parse", "--verify", "refs/remotes/origin/main^{commit}").decode().strip()


def incoming(q):
    for file in sorted((q.root / "inbox").glob("*.json"))[:50]:
        dest = "rejected"
        try:
            check(not file.is_symlink() and file.is_file() and file.stat().st_size < 8192, "文件无效")
            q.add(read(file), main_sha())
            dest = "archive"
        except (ValueError, UnicodeError, RecursionError):
            with q.db:
                q.event("-", "REJECT", "无效输入已隔离")
        except (OSError, subprocess.SubprocessError):
            with q.db:
                q.event("-", "INGEST_DEFERRED", "文件或主线暂不可用，下轮重试")
            continue
        try:
            file.rename(q.root / dest / (os.urandom(10).hex() + ".json"))
        except OSError:
            with q.db:
                q.event("-", "ARCHIVE_DEFERRED", "归档延迟，重复投递将去重")


def stage(q, uid, label):
    check(not q.row(uid)["stop"] and not q.paused(), "暂停或取消后停止推进")
    q.mark(uid, label)


def evaluate(out):
    proc = subprocess.run(["node", "e2e/agent-eval/cli.mjs", "replay",
                           "e2e/agent-eval/regression", ".", str(out)],
                          cwd=ROOT, capture_output=True, timeout=480)
    check(proc.returncode == 0 and read(out / "report.json")["pass"] is True, "P2 评测未通过")


def diagnose(task, base, folder, evidence=None, installed=None):
    ticket = folder / "ticket.json"
    save(ticket, {**task, "version": installed or base})
    out = folder / ("diagnosis" if evidence else "plan")
    cmd = ["node", str(TRIAGE / "triage.mjs"), str(ticket), str(out), "--target", base]
    if evidence:
        incident = folder / "installed" if installed else evidence
        cmd += ["--incident", str(incident), "--current", str(evidence)]
        if installed:
            cmd += ["--deployed", str(incident), "--site", str(folder / "site.json")]
    subprocess.run(cmd, cwd=ROOT, capture_output=True, timeout=100, check=False)
    return read(out / "diagnosis.json")


def compare(keys, red, green):
    for k in keys:
        old, new = [read(d / (k + ".json")) for d in (red, green)]
        for part in ("control", "method"):
            check(old[part]["digest"] == new[part]["digest"] and new[part]["signal"] == "pass",
                  "复验用例不一致或未通过")
        if old["method"]["signal"] != "pass":
            check(old["source"] != new["source"], "失败用例对应实现未发生改变")


def validate_patch(base, patch, directory):
    index = directory / "scratch.index"
    env = {**os.environ, "GIT_INDEX_FILE": str(index)}
    try:
        for args in (["read-tree", base], ["apply", "--cached", "--check", "--whitespace=error", "-"]):
            r = subprocess.run(["git", *args], cwd=ROOT, env=env, input=patch.encode(),
                               capture_output=True, timeout=60)
            check(r.returncode == 0, "补丁无法在原始提交干净应用")
    finally:
        index.unlink(missing_ok=True)


def deployment(cfg):
    host = cfg["host"]
    root = cfg["deployment"]
    check(re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9@._-]{0,120}", host) and
          re.fullmatch(r"/[a-zA-Z0-9_./-]+", root) and ".." not in root, "无效测试环境配置")
    sha = subprocess.check_output(["ssh", "-T", "-o", "BatchMode=yes", "-o", "ConnectTimeout=8",
                                   host, "cat " + root + "/DEPLOYED_COMMIT"],
                                  stderr=subprocess.PIPE, timeout=25).decode().strip()
    check(re.fullmatch("[a-f0-9]{40}", sha), "部署记录缺失")
    return sha


def snapshot(cfg):
    before = deployment(cfg)
    root = cfg["deployment"]
    out = subprocess.check_output(["ssh", "-T", "-o", "BatchMode=yes", "-o", "ConnectTimeout=8", cfg["host"],
                                   "cd " + root + " && sha256sum bi-app.jar dist/index.html && cat dist/index.html"],
                                  stderr=subprocess.PIPE, timeout=45).decode()
    a, b, html = out.split("\n", 2)
    asset = re.search(r'/(index-[a-zA-Z0-9_-]+[.]js)["\x27]', html)
    check(asset and a.split()[0] and digest(html.encode()) == b.split()[0] and deployment(cfg) == before,
          "站点版本或入口资源无法确认")
    return {"version": before, "confirmed": before, "jar": a.split()[0], "index": b.split()[0],
            "asset": asset.group(1), "captured": int(time.time() * 1000)}


def may_propose(task, kind, keys, cfg):
    if cfg.get("model") is not True:
        return False
    if kind in DRILLS:
        return True
    if cfg.get("allowCandidates") is not True or not set(keys) <= SAFE:
        return False
    if task.get("intent") != "repair":
        return False
    return not re.search(r"只看|仅看|(?:只|仅)(?:分析|排查|调查|定位)|别动|只读|只查|仅诊断|不要|不改|禁止|别改|勿改|只做|只诊断|先查|暂不|no changes|read.only|do not", task["summary"], re.I)


def process(q, job, cfg, folder):
    task, uid, base = json.loads(job["task"]), job["id"], job["base"]
    kind = job["kind"]
    if kind == "sweep":
        stage(q, uid, "EVALUATE")
        evaluate(folder / "evaluation")
        stage(q, uid, "READINESS")
        site = snapshot(cfg)
        save(folder / "site.json", site)
        check(main_sha() == base, "巡检期间主线已变化")
        result = measure(q, cfg, folder)
        for key in ("precision", "stream"):
            stage(q, uid, "SMOKE_" + key.upper())
            keys = [key, *BACKEND[key]["related"]]
            tests = {test_path(key): blob(base, test_path(key))}
            check(verify(cfg, base, keys, tests, {}, folder / key) == 0, "主线专项退化")
        check(main_sha() == base and deployment(cfg) == site["version"], "巡检期间版本变化")
        if result["breach"]:
            return "HUMAN", "就绪接口延迟超过巡检门槛，需复核"
        return "CHECKED", ("固定评测、就绪延迟与主线专项通过" +
                           ("，测试服版本不同" if site["version"] != base else ""))
    stage(q, uid, "ROUTE")
    plan = diagnose(task, base, folder)
    key = plan.get("profile")
    if key not in BACKEND or plan["state"] != "INVESTIGATE" or task.get("layer") != "backend":
        return "HUMAN", "需确认复现入口、身份、层级或拆分问题"
    installed = None
    if kind in DRILLS:
        check(base == DRILLS[kind][0], "演练提交错误")
        test_ref = DRILLS[kind][1]
        file = test_path(key)
        (folder / "regression.patch").write_bytes(git("diff", "--no-ext-diff", base, test_ref, "--", file))
    else:
        test_ref = base
        check(base == main_sha(), "主线已变化，需要重新受理")
        site = snapshot(cfg)
        save(folder / "site.json", site)
        if site["version"] != base:
            installed = site["version"]
            git("merge-base", "--is-ancestor", installed, base)
    keys = [key, *BACKEND[key]["related"]]
    tests = {test_path(k): blob(test_ref, test_path(k)) for k in keys}
    stage(q, uid, "REPRODUCE")
    red = folder / "before"
    if installed:
        verify(cfg, installed, keys, tests, {}, folder / "installed")
        stage(q, uid, "COMPARE_MAIN")
    verify(cfg, base, keys, tests, {}, red)
    result = diagnose(task, base, folder, red, installed)
    if kind not in DRILLS:
        check(deployment(cfg) == (installed or base) and main_sha() == base, "复现期间版本变化，保留原版本证据，禁止交付")
    if result["state"] == "RELEASE_GAP":
        return "HUMAN", "部署提交副本复现、主线已修，需核对发版，不重复修改"
    if result["state"] == "NOT_REPRODUCED":
        return "NO_REPRO", "专项未复现，不修改代码"
    if result["state"] != "REPRODUCED":
        return "HUMAN", "证据或适用范围不完整，不进入修复"
    if installed:
        return "HUMAN", "版本不同且目标仍存在异常，不自动交接"
    if not may_propose(task, kind, keys, cfg):
        return "HUMAN", "已复现，模型未启用或超出自动修复范围"
    feedback = ""
    for attempt in (1, 2):
        step = folder / ("candidate-" + str(attempt))
        step.mkdir()
        stage(q, uid, "PROPOSE")
        q.reserve(uid, cfg["dailyCalls"])
        try:
            changes, patch = propose(base, keys, tests, feedback, step)
            validate_patch(base, patch, step)
        except ValueError as e:
            if not (step / "proposal-usage.json").is_file() or read(step / "proposal-usage.json")["exit"]:
                raise
            feedback = str(e)
            q.mark(uid, "PROPOSAL_REJECTED")
            continue
        stage(q, uid, "RETEST")
        green = step / "after"
        try:
            if verify(cfg, base, keys, tests, changes, green):
                feedback = "相同场景仍有失败，请重新检查所有原始断言"
                q.mark(uid, "STILL_FAILING")
                continue
        except ValueError:
            if (green / "blocked.json").exists() and "COMPILATION ERROR" in read(green / "blocked.json"):
                feedback = "上一方案编译失败，请检查名称、作用域、导入和语法"
                q.mark(uid, "COMPILE_FAILED")
                continue
            raise
        compare(keys, red, green)
        stage(q, uid, "REVIEW")
        q.reserve(uid, cfg["dailyCalls"])
        decision = review(base, keys, tests, patch, step)
        if not decision["approved"]:
            feedback = decision["reason"][:400]
            q.mark(uid, "REVIEW_FAILED")
            continue
        stage(q, uid, "EXTENDED")
        try:
            verify(cfg, base, keys, tests, changes, step / "extended", wide=True)
        except ValueError:
            checks = step / "extended/checks.json"
            if not checks.is_file():
                raise
            failures = [c["case"] for c in read(checks) if not c["passed"]]
            if not failures:
                raise
            feedback = "扩展回归失败，保持已有行为。失败用例：" + "、".join(failures)[:360]
            q.mark(uid, "EXTENDED_FAILED")
            continue
        compare(keys, red, step / "extended")
        stage(q, uid, "EVALUATE")
        evaluate(step / "evaluation")
        check((step / "candidate.patch").read_bytes() == patch.encode(), "补丁发生变化")
        stage(q, uid, "HANDOFF")
        if kind not in DRILLS:
            check(base == main_sha() == deployment(cfg), "交付前版本已变化")
        approval = {"job": uid, "base": base, "kind": kind, "execution": job["attempt"],
             "profiles": keys, "attempt": attempt, "sha256": digest(patch.encode()),
             "candidate": (step.relative_to(folder) / "candidate.patch").as_posix(),
             "diagnosticGate": read(step / "evaluation/report.json")["metrics"],
             "extended": len(read(step / "extended/checks.json")),
             "limitations": ["非全仓回归", "未运行线上写操作", "未部署"],
             "remoteWrite": False, "deployment": False, "reviewRequired": True}
        save(folder / "pending.json", approval)
        if kind in DRILLS:
            return "DRILL_PASS", "历史副本已验证，禁止向主线应用", approval
        return "READY", "候选已通过专项、独立审查和评测，待人工审阅", approval
    return "HUMAN", "已达两轮修复上限"


def publish(q, uid):
    # 交接按队列已提交的终态生成，取消、暂停和中断时没有有效交付单。
    job = q.row(uid)
    if job["state"] not in ("READY", "DRILL_PASS") or job["stop"]:
        return
    directory = q.root / "jobs" / uid / str(job["attempt"])
    bound = q.db.execute("SELECT manifest FROM approvals WHERE id=? AND execution=?",
                         (uid, job["attempt"])).fetchone()
    handoff = read(directory / "pending.json")
    check(bound and bound["manifest"] == json.dumps(handoff, sort_keys=True), "交接清单与审核记录不一致")
    check(handoff["job"] == uid and handoff["execution"] == job["attempt"] and
          handoff["base"] == job["base"] and handoff["kind"] == job["kind"], "交接来源不一致")
    candidate = "candidate-" + str(handoff["attempt"]) + "/candidate.patch"
    check(handoff["candidate"] == candidate and digest((directory / candidate).read_bytes()) == handoff["sha256"],
          "交接补丁校验失败")
    save(directory / "handoff.json", {**handoff, "state": job["state"]})


def recover_deliveries(q):
    # 在终态事务提交后意外中断，也要补齐交接单并重新核对摘要。
    for row in q.db.execute("SELECT id FROM jobs WHERE state IN ('READY','DRILL_PASS')").fetchall():
        uid = row["id"]
        try:
            publish(q, uid)
        except (ValueError, KeyError, TypeError, OSError):
            with q.db:
                q.db.execute("UPDATE jobs SET state='HUMAN',detail=?,updated=? WHERE id=?",
                             ("交接证据缺失或变化，原交接失效", stamp(), uid))
                q.event(uid, "HANDOFF_REVOKED")


def run_one(q, cfg, only=None):
    job = q.claim(only)
    if not job:
        return False
    uid = job["id"]
    folder = q.root / "jobs" / uid / str(job["attempt"])
    approved = []
    try:
        folder.mkdir(parents=True)
        status, detail, *approved = process(q, job, cfg, folder)
    except ValueError as e:
        status, detail = "HUMAN", str(e) if type(e) is ValueError else "输入或执行结果无效"
    except (subprocess.SubprocessError, OSError) as e:
        status, detail = "RETRY", "环境异常 " + type(e).__name__
    except Exception as e:
        status, detail = "HUMAN", "执行中断 " + type(e).__name__
    q.finish(uid, status, detail[:160], *approved)
    if status in ("READY", "DRILL_PASS"):
        recover_deliveries(q)
    return True


def report(q):
    data = q.report()
    today = data["generated"][:10]
    totals = {"input": 0, "output": 0, "recorded": 0}
    for item in data["jobs"]:
        jobdir = q.root / "jobs" / item["id"]
        for receipt in jobdir.glob("*/candidate-*/*-usage.json"):
            try:
                usage = read(receipt)["usage"]
                if usage is not None:
                    totals["input"] += int(usage["input_tokens"])
                    totals["output"] += int(usage["output_tokens"])
                    totals["recorded"] += 1
            except (OSError, ValueError, TypeError, KeyError):
                continue
    data["usage"] = totals
    save(q.root / "status.json", data)
    save(q.root / ("attention-" + stamp()[:10] + ".json"),
         [r for r in data["jobs"] if r["state"] in ("HUMAN", "READY")])
    lines = ["# 智析 BI 任务日报", "", data["generated"] + " UTC", "",
             "| 工单 | 类型 | 状态 | 尝试 | 模型调用预留 | 说明 |", "|---|---|---|---|---|---|"]
    for row in data["jobs"]:
        lines.append("| {id} | {kind} | {state} | {attempt} | {calls} | {detail} |".format(**row))
    lines.extend(["", "已记录用量（队列累计）　输入 {input}，输出 {output}，{recorded} 次回执。缺失回执不计费估算。".format(**totals),
                  "", "## 今日需关注", ""])
    for row in data["jobs"]:
        if row["updated"][:10] == today and row["state"] in ("HUMAN", "READY", "RETRY"):
            lines.append("- {id}　{state}　{detail}".format(**row))
    text = "\n".join(lines) + "\n"
    (q.root / ("daily-" + today + ".md")).write_text(text, encoding="utf8")
    tmp = q.root / "report.tmp"
    tmp.write_text(text, encoding="utf8")
    os.replace(tmp, q.root / "report.md")
    print(text, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--home", required=True, type=Path)
    sub = parser.add_subparsers(required=True, dest="cmd")
    sub.add_parser("submit").add_argument("file", type=Path)
    sub.add_parser("drill").add_argument("case", choices=DRILLS)
    sub.add_parser("cancel").add_argument("id")
    for name in ("pause", "resume", "status", "sweep"):
        sub.add_parser(name)
    for name in ("drain", "watch"):
        node = sub.add_parser(name)
        node.add_argument("--limit", type=int, default=20)
        if name == "drain":
            node.add_argument("--only", help="只处理指定工单，不读取收件箱")
    args = parser.parse_args()
    q = Queue(args.home)
    if args.cmd == "submit":
        print(q.add(read(args.file), main_sha()))
    elif args.cmd == "drill":
        sha, _, text = DRILLS[args.case]
        print(q.add({"summary": text, "layer": "backend"}, sha, args.case))
    elif args.cmd == "sweep":
        print(q.add({"summary": stamp()[:10]}, main_sha(), "sweep"))
    elif args.cmd == "cancel":
        q.cancel(args.id)
    elif args.cmd in ("pause", "resume"):
        q.pause(args.cmd == "pause")
    elif args.cmd == "status":
        print(json.dumps(q.report(), ensure_ascii=False))
    else:
        with exclusive(q.root):
            cfg = read(q.root / "policy.json")
            check(type(cfg.get("dailyCalls")) is int and 0 <= cfg["dailyCalls"] <= 50, "调用上限无效")
            check(type(cfg.get("model")) is bool and 1 <= args.limit <= 100, "运行策略无效")
            check(type(cfg.get("readinessLimitMs")) is int and 0 < cfg["readinessLimitMs"] <= 5000,
                  "需要指定就绪延迟告警阈值")
            only = getattr(args, "only", None)
            if only is not None:
                q.row(only)
            q.recover()
            recover_deliveries(q)
            while True:
                if not q.paused():
                    if args.cmd == "watch" and cfg.get("nightlyHourUTC") == datetime.now(timezone.utc).hour:
                        try:
                            q.add({"summary": stamp()[:10]}, main_sha(), "sweep")
                        except (OSError, subprocess.SubprocessError):
                            with q.db:
                                q.event("-", "SCHEDULE_DEFERRED")
                    if only is None:
                        incoming(q)
                    for _ in range(1 if only else args.limit):
                        if not run_one(q, cfg, only):
                            break
                        report(q)
                if args.cmd == "drain":
                    report(q)
                    break
                time.sleep(30)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, subprocess.SubprocessError) as exc:
        raise SystemExit(str(exc) if type(exc) is ValueError else "未能完成，请核对收件箱、配置与环境")
