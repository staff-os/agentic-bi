"""固定入口的只读巡检，分别记录健康探针延迟和评测程序耗时。"""
import json
import re
from statistics import median
import subprocess

from queue_store import save
from sandbox import check


def health(cfg):
    host, root = cfg["host"], cfg["deployment"]
    check(re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9@._-]{0,120}", host) and
          re.fullmatch(r"/[a-zA-Z0-9_./-]+", root) and ".." not in root, "无效测试环境配置")
    request = ("cd " + root + " && docker compose exec -T bi-api sh -ec '"
               'for i in 1 2 3 4 5 6; do curl -fsS --max-time 5 -o /dev/null '
               '-w "%{http_code} %{time_total}\\n" http://127.0.0.1:8080/actuator/health/readiness; done' + "'")
    output = subprocess.check_output(["ssh", "-T", "-o", "BatchMode=yes", "-o", "ConnectTimeout=8",
                                      host, request], stderr=subprocess.PIPE, timeout=80).decode()
    values = []
    for line in output.splitlines():
        check(re.fullmatch(r"200 \d+\.\d+", line), "就绪接口异常")
        values.append(round(float(line.split()[1]) * 1000, 3))
    check(len(values) == 6, "健康探针缺少样本")
    return values[1:]


def check_trend(values, baseline, limit):
    current = median(values)
    ref = median(baseline[-7:]) if len(baseline) >= 3 else None
    return {"samplesMs": values, "medianMs": current, "baselineMs": ref,
            "limitMs": limit, "breach": current > limit or
            (ref is not None and current > 2 * ref and current - ref > 50)}


def measure(q, cfg, folder):
    records = q.db.execute("SELECT id,attempt FROM jobs WHERE kind='sweep' AND state='CHECKED' ORDER BY rowid")
    prior = []
    for row in records:
        file = q.root / "jobs" / row["id"] / str(row["attempt"]) / "health.json"
        if file.is_file():
            prior.append(json.loads(file.read_text(encoding="utf8"))["medianMs"])
    result = check_trend(health(cfg), prior, cfg["readinessLimitMs"])
    save(folder / "health.json", result)
    return result
