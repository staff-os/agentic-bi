"""冻结第二批训练的独立源码快照。初次实验的脚本、语料和模型全部保留。"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil

HERE = Path(__file__).resolve().parent
NLU = HERE.parents[1]


def append_copy(source, addition, dest):
    original = source.read_text(encoding='utf-8')
    more = addition.read_text(encoding='utf-8')
    if not original.endswith('\n') or not more.endswith('\n'):
        raise ValueError('输入缺少结尾换行')
    with dest.open('x', encoding='utf-8', newline='\n') as out:
        out.write(original + more)


def snapshot(root):
    if root.is_relative_to(NLU.parents[1]):
        raise ValueError('实验快照必须在仓库外')
    dest = root / 'snapshot' / 'scripts' / 'nlu'
    dest.mkdir(parents=True)
    for folder in [NLU, NLU / 'experiments', NLU / 'e5']:
        target = dest / folder.relative_to(NLU)
        target.mkdir(exist_ok=True)
        for p in folder.iterdir():
            if p.suffix not in ('.py', '.txt', '.tsv'):
                continue
            if folder == NLU / 'e5' and p.name in ('varied.tsv', 'pairs.txt'):
                addition = 'boundary.tsv' if p.name == 'varied.tsv' else 'directions.txt'
                append_copy(p, HERE / addition, target / p.name)
            else:
                shutil.copyfile(p, target / p.name)
    manifest = {p.relative_to(dest).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest()
                for p in sorted(dest.rglob('*')) if p.is_file()}
    with (root / 'snapshot.json').open('x', encoding='utf-8') as out:
        json.dump(manifest, out, indent=2)
        out.write('\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('root', type=Path)
    snapshot(parser.parse_args().root.resolve())
