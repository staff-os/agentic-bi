"""本地按需入口。只提供一次性任务，退出时不会登记定时任务。"""
from pathlib import Path
import subprocess
import sys

from queue_store import Queue
from worker import main_sha


def main():
    q = Queue(Path(sys.argv[1]))
    print("智析 BI  •  本地工单")
    print("收件箱", q.root / "inbox")
    print("1 处理收件箱     2 新建诊断     3 新建修复候选     4 巡检一次     5 查看状态")
    choice = input("选择操作，直接回车退出 > ").strip()
    if choice not in ("1", "2", "3", "4", "5"):
        return
    if choice == "5":
        for row in q.report()["jobs"]:
            print(row["id"], row["state"], row["detail"])
        return
    if choice in ("2", "3"):
        print("仅输入脱敏后的后端复现现象。页面、权限和不确定的问题会转人工。")
        if choice == "3":
            print("已支持的低风险缺陷可调用 Codex 生成补丁并独立审查，仅留在本地。")
        text = input("现象 > ").strip()
        if not text:
            return
        uid = q.add({"summary": text, "layer": "backend",
                     "intent": "repair" if choice == "3" else "verify-only"}, main_sha())
        print("工单", uid)
    runner = [sys.executable, "-B", str(Path(__file__).with_name("worker.py")), "--home", str(q.root)]
    if choice == "4":
        uid = subprocess.check_output(runner + ["sweep"], text=True).strip()
    selected = [] if choice == "1" else ["--only", uid]
    subprocess.run(runner + ["drain", *selected], check=True)
    print("本轮执行已结束。报告", q.root / "report.md")


if __name__ == "__main__":
    main()
