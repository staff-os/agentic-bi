"""同组单条交替计时，核对导出的学生与原教师的批量标签。"""
import argparse
import math
from statistics import median
import time

import torch
from safetensors.torch import load_file
from transformers import AutoTokenizer

from infer import LocalStudent, external, read
from corpus import blind, save
from decision import accept, guard, mix, NAMES, LANGS
from ms_compare import normalize, gram
from ms_encoder import Encoder, LABELS, digest
from student import add_heads
from transfer_model import previous


class Teacher:
    def __init__(self, base, teacher):
        self.net, self.kernels = {}, {}
        _, x, head = previous(base)
        self.tokenizer = AutoTokenizer.from_pretrained(base / 'multilingual-e5-base', local_files_only=True)
        self.config = read(teacher / 'lock.json')['spec']
        for name in NAMES:
            net = Encoder(base, 'base')
            if name == 'original':
                net.load_delta(load_file(str(base / 'run-base/top.safetensors')))
            else:
                if name == 'broaden':
                    net.net.encoder.layer[-6:].requires_grad_(True)
                add_heads(net)
                net.load_delta(load_file(str(teacher / name / 'delta.safetensors')))
                net.net.embeddings = self.net['original'].net.embeddings
                head = load_file(str(teacher / 'heads' / (name + '.safetensors')))
                x = load_file(str(teacher / name / 'cache.safetensors'))['x'][:len(head['alpha']), :768]
            self.net[name] = net.eval()
            self.kernels[name] = (normalize(x, head['center']), head['center'], head['alpha'])

    @torch.inference_mode()
    def predict(self, text, language):
        fields = self.tokenizer('query: ' + text, return_tensors='pt', return_token_type_ids=False)
        views, features = {}, {}
        for name, net in self.net.items():
            x = net(fields.input_ids, fields.attention_mask)
            train, center, alpha = self.kernels[name]
            raw = gram(normalize(x, center), train) @ alpha * 10
            views[name] = (raw / self.config['temperatures'][name]).softmax(1)
            if name != 'original':
                features[name] = torch.cat((x, net.head(x), net.action(x)), dim=1)
        merged = mix(views, self.config['selection']['best']['weights'])
        permitted = guard(views, features, merged)
        allowed = accept(merged, torch.tensor([LANGS.index(language)]),
                         self.config['limits']['guarded'], permitted)
        i = int(merged.argmax(1))
        return dict(label=LABELS[i], confidence=float(merged[0, i]), accepted=bool(allowed[0]))


def benchmark(root, teacher, prior, inputs, second=False, replay=False):
    run = root / ('review' if second else 'fresh')
    if read(run / 'sealed.json')['inputs'] != digest(inputs):
        raise ValueError('计时输入与正式预测不一致')
    ids, rows = blind(inputs)
    reference = read(run / 'predictions.json')
    chosen = read(root / 'locked.json')['chosen']
    methods = {'teacher': Teacher(prior, teacher), chosen: LocalStudent(prior, root / 'bundle')}
    methods[chosen].net.net.embeddings = methods['teacher'].net['original'].net.embeddings
    if second or replay:
        methods['review'] = LocalStudent(prior, root / 'bundle12')
        methods['review'].net.net.embeddings = methods['teacher'].net['original'].net.embeddings
    if replay:
        check, lexical, policy = methods['review'].review
        for i, row in enumerate(rows):
            raw = reference[ids[i]]['distill12']
            _, accepted = check(row.text, row.lang, raw, lexical, policy)
            reference[ids[i]]['review'] = [*raw[:3], accepted]
    by_lang = [[i for i, r in enumerate(rows) if r.lang == lang][:48] for lang in LANGS]
    order = [i for group in zip(*by_lang, strict=True) for i in group]
    times = {k: [] for k in methods}
    for pos, i in enumerate(order[:12] + order):
        sequence = list(methods)
        shift = (pos // len(LANGS)) % len(methods)
        for name in sequence[shift:] + sequence[:shift]:
            before = time.perf_counter_ns()
            answer = methods[name].predict(rows[i].text, rows[i].lang)
            elapsed = (time.perf_counter_ns() - before) / 1e6
            target = reference[ids[i]][name]
            if answer['label'] != LABELS[target[0]] or answer['accepted'] != target[3]:
                raise ValueError('单条预测与批量不一致')
            if pos >= 12:
                times[name].append(elapsed)
    stats = {k: dict(n=len(v), p50_ms=median(v), p95_ms=sorted(v)[math.ceil(.95 * len(v)) - 1])
             for k, v in times.items()}
    destination = run if second else root
    if replay:
        destination = root / 'replay'
        destination.mkdir()
    save(destination / 'times.json', times)
    save(destination / 'latency.json', stats)
    print(stats)


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    for key in ('root', 'teacher', 'prior', 'inputs'):
        p.add_argument(key, type=external)
    mode = p.add_mutually_exclusive_group()
    mode.add_argument('--second', action='store_true')
    mode.add_argument('--replay', action='store_true', help='首轮题面追加计时，单独保存')
    torch.set_num_threads(4)
    args = p.parse_args()
    benchmark(args.root, args.teacher, args.prior, args.inputs, args.second, args.replay)
