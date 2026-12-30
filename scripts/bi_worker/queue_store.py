"""本地队列。文件锁保证同一收件箱只有一个执行者，状态与事件同事务更新。"""
from contextlib import contextmanager
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import sqlite3
from time import time
import unicodedata

from sandbox import check


def stamp():
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def save(path, data):
    tmp = path.with_suffix(path.suffix + "." + os.urandom(6).hex() + ".tmp")
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf8")
    os.replace(tmp, path)


@contextmanager
def exclusive(root):
    with (root / "worker.lock").open("a+b") as lock:
        if not lock.tell():
            lock.write(b"0")
            lock.flush()
        lock.seek(0)
        try:
            if os.name == "nt":
                import msvcrt
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as ex:
            raise ValueError("本队列已有执行者") from ex
        yield


class Queue:
    def __init__(self, root):
        self.root = Path(root).resolve()
        self.root.mkdir(parents=True, exist_ok=True, mode=0o700)
        for d in ("inbox", "rejected", "archive", "jobs"):
            (self.root / d).mkdir(mode=0o700, exist_ok=True)
        self.db = sqlite3.connect(self.root / "queue.sqlite", timeout=10)
        self.db.row_factory = sqlite3.Row
        self.db.executescript("""
            PRAGMA journal_mode=WAL;
            CREATE TABLE IF NOT EXISTS jobs(
                id TEXT PRIMARY KEY, task TEXT NOT NULL, base TEXT NOT NULL, kind TEXT NOT NULL,
                state TEXT NOT NULL, attempt INTEGER DEFAULT 0, calls INTEGER DEFAULT 0,
                wake REAL DEFAULT 0, created TEXT, updated TEXT, detail TEXT, stop INTEGER DEFAULT 0);
            CREATE TABLE IF NOT EXISTS approvals(
                id TEXT PRIMARY KEY, execution INTEGER NOT NULL, manifest TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS events(
                n INTEGER PRIMARY KEY, id TEXT, at TEXT, event TEXT, detail TEXT);
            CREATE TABLE IF NOT EXISTS flags(k TEXT PRIMARY KEY,v INTEGER);
            """)

    def event(self, uid, name, detail=""):
        self.db.execute("INSERT INTO events(id,at,event,detail) VALUES(?,?,?,?)",
                        (uid, stamp(), name, detail))

    def add(self, task, base, kind="incident"):
        check(isinstance(task, dict) and set(task) <= {"summary", "role", "layer", "intent", "ticket"},
              "只接受脱敏反馈，不接收命令、路径、版本或授权")
        check(all(isinstance(v, str) and 0 < len(v.strip()) <= 1200 for v in task.values()) and "summary" in task,
              "无效反馈")
        task = {k: " ".join(unicodedata.normalize("NFKC", v).split()) for k, v in task.items()}
        raw = json.dumps(task, sort_keys=True, ensure_ascii=False)
        identity = json.dumps({k: v for k, v in task.items() if k != "ticket"}, sort_keys=True, ensure_ascii=False)
        uid = hashlib.sha256((kind + base + identity).encode()).hexdigest()[:24]
        with self.db:
            created = self.db.execute(
                "INSERT OR IGNORE INTO jobs(id,task,base,kind,state,created,updated,detail) VALUES(?,?,?,?,'QUEUED',?,?,?)",
                (uid, raw, base, kind, stamp(), stamp(), "等待执行")).rowcount
            self.event(uid, "SUBMIT" if created else "DUPLICATE")
        return uid

    def row(self, uid):
        row = self.db.execute("SELECT * FROM jobs WHERE id=?", (uid,)).fetchone()
        check(row is not None, "没有这个工单")
        return dict(row)

    def pause(self, enabled):
        with self.db:
            self.db.execute("INSERT OR REPLACE INTO flags VALUES('pause',?)", (int(enabled),))
            self.event("-", "PAUSE" if enabled else "RESUME")

    def paused(self):
        return bool(self.db.execute("SELECT 1 FROM flags WHERE k='pause' AND v=1").fetchone())

    def cancel(self, uid):
        with self.db:
            ok = self.db.execute("""UPDATE jobs SET stop=1,updated=?,
                state=CASE WHEN state='RUNNING' THEN state ELSE 'CANCELLED' END
                WHERE id=? AND state IN ('QUEUED','RUNNING','RETRY')""", (stamp(), uid)).rowcount
            check(ok, "任务已结束或不存在")
            self.event(uid, "CANCEL_REQUEST")

    def recover(self):
        with self.db:
            for r in self.db.execute("SELECT * FROM jobs WHERE state='RUNNING'").fetchall():
                status = "CANCELLED" if r["stop"] else ("QUEUED" if r["attempt"] < 2 and not r["calls"] else "HUMAN")
                self.db.execute("UPDATE jobs SET state=?,updated=?,detail=? WHERE id=?",
                                (status, stamp(), "上轮中断，按次数上限恢复", r["id"]))
                self.event(r["id"], "RECOVER", status)

    def claim(self, only=None):
        with self.db:
            self.db.execute("BEGIN IMMEDIATE")
            if self.paused():
                return None
            row = self.db.execute("""SELECT id FROM jobs WHERE state IN ('QUEUED','RETRY')
                AND wake<=? AND stop=0 AND (? IS NULL OR id=?) ORDER BY rowid LIMIT 1""",
                                  (time(), only, only)).fetchone()
            if not row:
                return None
            uid = row["id"]
            self.db.execute("UPDATE jobs SET state='RUNNING',attempt=attempt+1,updated=? WHERE id=?", (stamp(), uid))
            self.event(uid, "START")
        return self.row(uid)

    def mark(self, uid, stage, detail=""):
        with self.db:
            self.db.execute("UPDATE jobs SET updated=?,detail=? WHERE id=?", (stamp(), stage, uid))
            self.event(uid, stage, detail)

    def reserve(self, uid, daily):
        with self.db:
            self.db.execute("BEGIN IMMEDIATE")
            check(not self.paused(), "已暂停，停止调用模型")
            total = self.db.execute("SELECT COUNT(*) FROM events WHERE event='MODEL' AND at>=?",
                                    (stamp()[:10],)).fetchone()[0]
            check(total < daily, "已达每日模型调用上限")
            ok = self.db.execute("UPDATE jobs SET calls=calls+1 WHERE id=? AND state='RUNNING' AND calls<4 AND stop=0",
                                 (uid,)).rowcount
            check(ok, "工单已停止或模型次数耗尽")
            self.event(uid, "MODEL")

    def finish(self, uid, status, detail, approval=None):
        with self.db:
            self.db.execute("BEGIN IMMEDIATE")
            row = self.row(uid)
            check(row["state"] == "RUNNING", "任务状态已变化")
            if row["stop"]:
                status, detail = "CANCELLED", "已取消，不再推进交付"
            if status == "RETRY" and (row["attempt"] >= 2 or row["calls"] > 0):
                status = "HUMAN"
            if status in ("READY", "DRILL_PASS") and self.paused():
                status, detail = "HUMAN", "生成期间暂停，交付需复核"
            # 以本轮内存里的过审结果为准，文件不能自行授予交接资格。
            if status in ("READY", "DRILL_PASS"):
                if approval is None:
                    status, detail = "HUMAN", "缺失审核凭据，禁止交接"
                else:
                    self.db.execute("INSERT INTO approvals VALUES(?,?,?)",
                                    (uid, row["attempt"], json.dumps(approval, sort_keys=True)))
            self.db.execute("UPDATE jobs SET state=?,detail=?,updated=?,wake=? WHERE id=?",
                            (status, detail, stamp(), time()+30 if status == "RETRY" else 0, uid))
            self.event(uid, status, detail)

    def report(self):
        rows = [dict(r) for r in self.db.execute(
            "SELECT id,kind,base,state,attempt,calls,created,updated,detail FROM jobs ORDER BY rowid")]
        events = [dict(e) for e in self.db.execute("SELECT * FROM events ORDER BY n")]
        return {"generated": stamp(), "paused": self.paused(), "jobs": rows, "events": events}
