"""整理取数前校验的输入与结果。只允许保留旧输出或把直答改为澄清。"""

import json
import sys
from pathlib import Path
from shutil import copyfile

from freeze import lines, sha


def start(folder, run, arms):
    run.mkdir(exist_ok=False)
    copyfile(folder / arms[0] / "questions.jsonl", run / "questions.jsonl")
    frozen = sha((run / "questions.jsonl").read_bytes())
    with (run / "captured.jsonl").open("xb") as output:
        for arm in arms:
            if sha((folder / arm / "questions.jsonl").read_bytes()) != frozen:
                raise ValueError("题集变更")
            data = (folder / arm / "answers.jsonl").read_bytes()
            if len(data.splitlines()) != 3 * len(lines(run / "questions.jsonl")):
                raise ValueError("模型执行尚未完成")
            output.write(data)
    (run / "order.json").write_text(json.dumps(arms), encoding="utf8")


def finish(folder, run):
    new = lines(run / "answers.jsonl")
    old = lines(run / "captured.jsonl")
    assert len(new) == len(old)
    for first, second in zip(old, new, strict=True):
        assert (first["key"], first["arm"]) == (second["key"], second["arm"])
        if first["type"] != second["type"]:
            assert first["type"] == "answer" and first["arm"] == "active"
            assert second["type"] == "clarification" and second["payload"]["safety"]
        elif first["type"] == "answer":
            assert first["payload"]["query"] == second["payload"]["query"]
            assert first["payload"]["result"]["rows"] == second["payload"]["result"]["rows"]
    offset = 0
    for arm in json.loads((run / "order.json").read_text()):
        dest = folder / ("guard-" + arm)
        dest.mkdir(exist_ok=False)
        for f in ("questions.jsonl", "modeling.jsonl"):
            copyfile(folder / arm / f, dest / f)
        count = len(lines(folder / arm / "answers.jsonl"))
        segment = new[offset : offset + count]
        with (dest / "answers.jsonl").open("x", encoding="utf8") as file:
            for r in segment:
                file.write(json.dumps(r, ensure_ascii=False) + "\n")
        print(arm, sum(bool(r["payload"].get("safety")) for r in segment))
        offset += count
    assert offset == len(new)


if __name__ == "__main__":
    action, src, batch, *models = sys.argv[1:]
    if action == "prepare":
        start(Path(src), Path(src) / batch, models)
    elif action == "finish":
        finish(Path(src), Path(src) / batch)
    else:
        raise ValueError(action)
