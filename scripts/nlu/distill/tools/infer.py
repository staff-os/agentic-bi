"""封装并试跑单学生。部署端只需本地 E5-base 快照和学生包，不装载教师。"""
import argparse
import shutil
from pathlib import Path
import sys

from safetensors.torch import load_file, save_file
import torch
from transformers import AutoTokenizer

HERE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(HERE.parent / 'e5'))
sys.path.insert(0, str(HERE.parent / 'experiments'))
from corpus import external, save
from model import classify_student, read, support
from student import digest, LABELS, STUDENTS, student
from screen import LANGS


def export(root, directory, review=False):
    lock = read(root / 'locked.json')
    name = 'distill12' if review else lock['chosen']
    if name not in ('distill9', 'distill12'):
        raise ValueError('尚未选定学生')
    for relative, expected in lock['identity']['experiment'].items():
        if digest(root / relative) != expected:
            raise ValueError('封装前实验文件发生变化')
    base = {Path(k).name: v for k, v in lock['identity']['upstream']['prior'].items()
            if k.startswith('multilingual-e5-base/') and Path(k).suffix in ('.json', '.model', '.safetensors')
            and Path(k).name != 'source.json'}
    if not {'model.safetensors', 'config.json', 'tokenizer.json'}.issubset(base):
        raise ValueError('缺少底座摘要')
    x, center, alpha = support(root, name)
    # 不复制完整训练缓存、标签、样本文本或教师权重。核支持向量仍是受控模型资产。
    payload = {'x': x.contiguous(), 'center': center.contiguous(), 'alpha': alpha.contiguous()}
    for key, value in load_file(str(root / name / 'delta.safetensors')).items():
        payload['student.' + key] = value
    directory.mkdir()
    path = directory / 'model.safetensors'
    save_file(payload, str(path))
    extra = {}
    if review:
        policy = read(root / 'review/policy.json')
        if (policy['variant'] != name or policy['versions']['locked.json'] != digest(root / 'locked.json')
                or policy['versions']['risk.py'] != digest(HERE / 'reliability/risk.py')):
            raise ValueError('复核配置与学生不匹配')
        for file in ['lexical.json', 'policy.json']:
            shutil.copyfile(root / 'review' / file, directory / file)
            extra[file] = digest(directory / file)
        if extra['lexical.json'] != policy['versions']['lexical.json']:
            raise ValueError('词面分类器版本不符合要求')
    save(directory / 'student.json', dict(version='distill/v1', variant=name, labels=LABELS, base=base,
                                          review=extra, thresholds=lock['candidates'][name], sha256=digest(path)))


class LocalStudent:
    def __init__(self, base, directory):
        info = read(directory / 'student.json')
        path = directory / 'model.safetensors'
        if (info['version'] != 'distill/v1' or info['variant'] not in STUDENTS[1:]
                or info['labels'] != LABELS or info['sha256'] != digest(path)):
            raise ValueError('版本、任务或权重不匹配')
        for filename, expected in info['base'].items():
            if filename != Path(filename).name or digest(base / 'multilingual-e5-base' / filename) != expected:
                raise ValueError('基础模型快照不匹配')
        self.tokenizer = AutoTokenizer.from_pretrained(base / 'multilingual-e5-base', local_files_only=True,
                                                       trust_remote_code=False)
        weights = load_file(str(path))
        self.net = student(base, info['variant'], 'cpu')
        self.net.load_delta({k.removeprefix('student.'): v for k, v in weights.items() if k.startswith('student.')})
        self.net.eval()
        self.config = info['thresholds']
        self.kernel = (weights['x'], weights['center'], weights['alpha'])
        self.review = None
        if info.get('review'):
            sys.path.insert(0, str(HERE / 'reliability'))
            from risk import check
            if set(info['review']) != {'lexical.json', 'policy.json'}:
                raise ValueError('复核包不完整')
            for file, h in info['review'].items():
                if digest(directory / file) != h:
                    raise ValueError('复核包校验失败')
            self.review = (check, read(directory / 'lexical.json'), read(directory / 'policy.json'))

    @torch.inference_mode()
    def predict(self, text, language):
        if language not in LANGS or not text.strip() or len(text) > 512:
            raise ValueError('语种或长度不符合要求')
        fields = self.tokenizer('query: ' + text, truncation=False, return_tensors='pt',
                                return_token_type_ids=False)
        if fields.input_ids.size(1) > 160:
            raise ValueError('词元过长，请拆分')
        x = self.net(fields.input_ids, fields.attention_mask)
        packed = torch.cat((x, self.net.head(x), self.net.action(x)), 1)
        p, keep = classify_student(packed, torch.tensor([LANGS.index(language)]), self.config, self.kernel)
        index = int(p.argmax(1))
        result = dict(label=LABELS[index], confidence=float(p[0, index]), accepted=bool(keep[0]))
        if self.review:
            check, lexical, policy = self.review
            first, second = p.topk(2, dim=1).values[0]
            raw = [index, float(first), float(first - second), result['accepted']]
            result['reliability'], result['accepted'] = check(text, language, raw, lexical, policy)
        return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['export', 'predict'])
    parser.add_argument('bundle', type=external)
    parser.add_argument('source', type=external)
    parser.add_argument('--lang', choices=LANGS)
    parser.add_argument('--review', action='store_true')
    args = parser.parse_args()
    torch.set_num_threads(4)
    if args.action == 'export':
        export(args.source, args.bundle, args.review)
    else:
        # 从标准输入读入，避免把问句写入命令行历史。
        engine = LocalStudent(args.source, args.bundle)
        print(engine.predict(sys.stdin.read().strip(), args.lang))
