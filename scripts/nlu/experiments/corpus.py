"""离线实验的数据边界。训练和校准只允许使用仓库内显式列出的练习文件。"""
from dataclasses import dataclass
from hashlib import file_digest, sha256
from pathlib import Path
import json
import random
import sys
import unicodedata

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import train as legacy

LABELS = tuple(legacy.LABELS)
LANGS = ('zh', 'en', 'mixed')
SEED = 20261228
SOURCES = [HERE.parent / 'training.txt', HERE.parent / 'calibration.txt',
           HERE / 'train-extra.tsv', HERE / 'dev.tsv']


@dataclass(frozen=True)
class Example:
    lang: str
    label: int
    text: str


def digest(path):
    with path.open('rb') as stream:
        return file_digest(stream, 'sha256').hexdigest()


def key(text):
    normalized = unicodedata.normalize('NFKC', text).casefold().strip()
    # 纯标点也是需要拒判的输入，不能把不同符号都折叠成空串。
    return ''.join(ch for ch in normalized if ch.isalnum()) or normalized


def external(path):
    path = Path(path).resolve()
    if path.is_relative_to(HERE.parents[2]):
        raise ValueError('模型、独立问句和成绩须保存在仓库外')
    return path


def save(path, obj):
    # 新建文件，保留首次记录。
    with path.open('x', encoding='utf-8', newline='\n') as out:
        json.dump(obj, out, ensure_ascii=False, indent=2, allow_nan=False)
        out.write('\n')


def rows(path, fields):
    for i, line in enumerate(path.read_text(encoding='utf-8-sig').splitlines(), 1):
        parts = line.split('\t')
        if len(parts) != fields or not all(x.strip() for x in parts):
            raise ValueError(f'{path.name} 第 {i} 行字段数不对或缺值')
        yield parts


def extra(path):
    for lang, label, text in rows(path, 3):
        lang = lang.lower()
        if lang not in LANGS or label not in LABELS:
            raise ValueError(f'{path.name} 语言或意图无效')
        yield Example(lang, LABELS.index(label), text)


def training():
    # 每个旧模板取同语种与跨语种各两个主题，防止同一句式的重复改写支配训练。
    rng = random.Random(SEED)
    original = []
    for lang, label, template in legacy.corpus('training.txt'):
        if '{}' not in template:
            original.append(Example(lang.lower(), label, template))
            continue
        for family, choices in legacy.SUBJECTS.items():
            for subject in rng.sample(choices, 2):
                original.append(Example(lang.lower() if lang == family else 'mixed',
                                        label, template.format(subject)))
    return original


def splits():
    train = training() + list(extra(SOURCES[2]))
    dev = list(extra(SOURCES[3]))
    cal = [Example(lang.lower(), y, x) for lang, y, x in legacy.corpus('calibration.txt')]
    # 校准和开发优先，训练中重复的同义标点变体只计一次。
    seen = {}
    distinct = []
    for name, items in [('cal', cal), ('dev', dev), ('train', train)]:
        group = []
        for item in items:
            k = key(item.text)
            if not k:
                raise ValueError('空文本特征')
            if k in seen:
                if seen[k] != item.label:
                    raise ValueError(f'{name} 语料存在冲突标签')
                continue
            seen[k] = item.label
            group.append(item)
        for lang in LANGS:
            if {r.label for r in group if r.lang == lang} != set(range(len(LABELS))):
                raise ValueError(f'{name} {lang} 未覆盖全部意图')
        distinct.append(group)
    return tuple(reversed(distinct))


def augmented():
    train, dev, cal = splits()
    seen = {key(r.text) for r in train + dev + cal}
    additional = list(extra(HERE / 'contrast.tsv'))
    if not additional or len({key(r.text) for r in additional} - seen) != len(additional):
        raise ValueError('补充材料重复或缺失')
    return train + additional, dev, cal


def styled():
    train, dev, cal = augmented()
    seen = {key(r.text) for r in train + dev + cal}
    result = list(train)
    subjects = {'zh': ('复检合格率', '空置时长'), 'en': ('response time', 'redemption rate'),
                'mixed': ('使用率', 'refund amount')}
    for line in (HERE / 'style.txt').read_text(encoding='utf-8').splitlines():
        if not line or line.startswith('#'):
            continue
        lang, label, phrases = line.split(' ', 2)
        for phrase in phrases.split('|'):
            for name in subjects[lang] if '{}' in phrase else ('',):
                text = phrase.format(name)
                if key(text) not in seen:
                    result.append(Example(lang, LABELS.index(label), text))
                    seen.add(key(text))
    return result, dev, cal


def fingerprint(items):
    return sha256(json.dumps([(x.lang, x.label, x.text) for x in items],
                             ensure_ascii=False).encode()).hexdigest()


def blind(path):
    # 预测进程看不到金标。输入只允许行号、语言、原文。
    ids, items = [], []
    for ident, lang, text in rows(external(path), 3):
        if lang not in LANGS or len(text) > 512 or ident in ids:
            raise ValueError('独立材料语言、长度或编号无效')
        ids.append(ident)
        items.append(Example(lang, -1, text))
    if not ids:
        raise ValueError('独立材料不能为空')
    return ids, items
