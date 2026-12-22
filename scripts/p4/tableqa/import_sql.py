"""从已冻结的公开表生成单事务 PostgreSQL 装载文件，不读取问题或答案。"""

from pathlib import Path
import json
import sys
import re
from freeze import lines, sha


def literal(value):
    if value is None:
        return "NULL"
    if type(value) in (int, float):
        return json.dumps(value, allow_nan=False)
    return "'" + str(value).replace("'", "''") + "'"


def export(root):
    hashes = json.loads((root / "freeze.json").read_text())["hashes"]
    schema, records = [(root / name) for name in ["schema.jsonl", "records.jsonl"]]
    for file in (schema, records):
        assert sha(file.read_bytes()) == hashes[file.name]
    with (root / "load.sql").open("w", encoding="utf8", newline="\n") as f:
        print("BEGIN; SET LOCAL standard_conforming_strings=on;", file=f)
        for item, data in zip(lines(schema), lines(records), strict=True):
            key = item["key"]
            assert key == data["key"] and re.fullmatch("p[0-9]{4}", key)
            columns = [
                f"col_{i} " + {"real": "double precision", "text": "text"}[typ]
                for i, typ in enumerate(item["types"], 1)
            ]
            print(f"CREATE TABLE {key} ({','.join(columns)});", file=f)
            print(f"COMMENT ON TABLE {key} IS {literal(item['title'])};", file=f)
            for i, col in enumerate(item["header"], 1):
                print(f"COMMENT ON COLUMN {key}.col_{i} IS {literal(col)};", file=f)
            rows = ["(" + ",".join(map(literal, r)) + ")" for r in data["rows"]]
            print(f"INSERT INTO {key} VALUES {','.join(rows)};", file=f)
            print(f"GRANT SELECT ON {key} TO p4_reader;", file=f)
        print("COMMIT;", file=f)


if __name__ == "__main__":
    export(Path(sys.argv[1]))
