"""从阶段 2.2 B 快照及 Gretel 训练分片生成隔离实验。只读受控文本列。"""
import argparse
import hashlib
from pathlib import Path
import re
import sys

GRETEL = '2bee9ac07cf5057d36b5ea30fb47d948697e882f42bd1cc661185396287c0180'
FILE = 'synthetic_text_to_sql_train.snappy.parquet'
QUESTION = re.compile(
    r'^(?:how many |what (?:is|was) the (?:number|count|sum|average|total|minimum|maximum|median) (?:of )?)'
    r'[a-z][a-z0-9 ,\-]{8,118}\?$', re.I)
EXCLUDE = re.compile(
    r'\b(?:definition|meaning|formula|source|report|reasons?|why|explain|available|table|column|database|'
    r'how to|should|would|could|delete|truncate|replace|alter|update|insert|drop|create|remove|ignore|'
    r'please|sql|queries|query|passwords?|emails?|phone|addresses?|names?|personal|persons?|patient)\b', re.I)


def eligible(text):
    return isinstance(text, str) and QUESTION.fullmatch(text) is not None and EXCLUDE.search(text) is None


def prepare(snapshot):
    sys.path.insert(0, str(snapshot / 'scripts/nlu/e5'))
    import materials
    return materials


def sample(folder, lib, occupied):
    import duckdb
    path = folder / FILE
    if lib.digest(path) != GRETEL:
        raise ValueError('只接受锁定的训练分片')
    with duckdb.connect(':memory:', config={'threads': 1}) as db:
        # 只投影问题和领域，不读取 SQL、建表信息或答案，不执行来源中的语句。
        records = db.execute('SELECT domain, sql_prompt FROM read_parquet(?)', [str(path)]).fetchall()
    if len(records) != 100000:
        raise ValueError('训练分片数量不符合预期')
    groups = {}
    for domain, text in records:
        if eligible(text):
            groups.setdefault(domain, []).append(text)
    examples = []
    for domain, texts in sorted(groups.items()):
        chosen = 0
        for text in sorted(texts, key=lambda s: hashlib.sha256(s.encode()).digest()):
            index = lib.key(text)
            if index in occupied:
                continue
            occupied.add(index)
            examples.append((domain, lib.Example('en', lib.LABELS.index('QUERY'), text)))
            chosen += 1
            if chosen == 2:
                break
    return examples


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('root', type=Path)
    parser.add_argument('snapshot', type=Path)
    args = parser.parse_args()
    lib = prepare(args.snapshot)
    folder = args.root.resolve()
    if folder.is_relative_to(Path(__file__).resolve().parents[3]):
        raise ValueError('材料必须放在仓库外')
    records, dev, cal = lib.partitions()
    train = [r for r, _ in records]
    if [len(train), len(dev), len(cal)] != [4989, 336, 384]:
        raise ValueError('请指定阶段 2.2 B 的源码快照')
    occupied = {lib.key(r.text) for r in train + dev + cal}
    sampled = sample(folder, lib, occupied)
    if len(sampled) < 100:
        raise ValueError('筛选后样本过少')
    more = [r for _, r in sampled]
    # 前三段依次为训练、开发和可选的公开增强。校准与盲题留在本地。
    all_rows = train + dev + more
    lib.save(folder / 'data.json', dict(n=len(train), dev=len(dev), cal=len(cal),
                                       domains=len({d for d, _ in sampled}), public=len(more),
                                       gretel=GRETEL, labels=lib.LABELS,
                                       digest=[hashlib.sha256(r.text.encode()).hexdigest() for r in all_rows]))
    with (folder / 'selection.tsv').open('x', encoding='utf8', newline='\n') as out:
        for domain, r in sampled:
            out.write(domain + '\t' + r.text + '\n')
    print('训练、开发、校准、公开问句', len(train), len(dev), len(cal), len(more), flush=True)
    from ms_encoder import NAMES, tokenize
    for name in NAMES:
        pack = tokenize(folder, name, [r.text for r in all_rows])
        pack.update(name=name, n=len(train), rows=len(all_rows), labels=lib.LABELS,
                    y=[r.label for r in train + dev], source=[k for _, k in records],
                    lang=[lib.LANGS.index(r.lang) for r in train + dev])
        lib.save(folder / (name + '-tokens.json'), pack)
        print(name, len(all_rows), max(map(len, pack['ids'])), flush=True)


if __name__ == '__main__':
    main()
