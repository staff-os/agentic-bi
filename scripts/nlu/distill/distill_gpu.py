"""GPU 上生成教师分布并训练学生。不读取原句、校准题或验收题。"""
import argparse
import json
from pathlib import Path

import torch
import torch.nn.functional as F
from safetensors.torch import load_file, save_file

from student import Encoder, LABELS, ROUTES, STUDENTS, add_heads, digest, encode, read, tensors, train


def kernel_scores(query, train_x, head):
    x = F.normalize(train_x - head['center'], dim=1)
    z = F.normalize(query - head['center'], dim=1)
    return torch.cat([(((1 + part @ x.T) / 2).pow(3) @ head['alpha']) * 10
                      for part in z.split(256)])


@torch.no_grad()
def distill(root, pack):
    n = pack['n']
    # 从源头截断到训练分区，避免开发样本进入软标签。
    items = tensors({'ids': pack['ids'][:n], 'pad': pack['pad']}, 'cuda')
    spec = pack['teacher']
    outputs = {}
    for name in ROUTES:
        net = Encoder(root, 'base')
        if name == 'original':
            delta = root / 'top.safetensors'
            head = load_file(str(root / 'tuned.safetensors'))
            support = load_file(str(root / 'support.safetensors'))['x']
        else:
            delta = root / name / 'delta.safetensors'
            head = load_file(str(root / 'heads' / (name + '.safetensors')))
            support = load_file(str(root / name / 'cache.safetensors'))['x'][:len(head['alpha']), :768]
            if name == 'broaden':
                net.net.encoder.layer[-6:].requires_grad_(True)
            add_heads(net)
        net.load_delta(load_file(str(delta)))
        features = encode(net.cuda(), items, 48)
        del net
        logits = kernel_scores(features, support, head) / spec['temperature'][name]
        outputs[name] = logits.softmax(1)
    soft = sum(outputs[name] * weight for name, weight in zip(ROUTES, spec['weights'], strict=True))
    if soft.shape != (n, len(LABELS)) or not torch.isfinite(soft).all():
        raise ValueError('软标签异常')
    path = root / 'soft.safetensors'
    if path.exists():
        raise FileExistsError('教师输出已封存')
    save_file({'teacher': soft}, str(path))
    labels = torch.tensor(pack['y'][:n])
    top = soft.topk(2).values
    record = dict(rows=n, accepted=int((soft.argmax(1) == labels).sum()),
                  positive_weight=int(((soft.argmax(1) == labels) & (top[:, 0] > top[:, 1])).sum()),
                  tokens=digest(root / 'tokens.json'), soft=digest(path), **spec)
    (root / 'teacher.json').write_text(json.dumps(record, indent=2) + '\n', encoding='utf8')
    print(record, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('root', type=Path)
    parser.add_argument('job', choices=['teacher', *STUDENTS])
    args = parser.parse_args()
    if torch.cuda.device_count() != 1 or torch.cuda.mem_get_info()[0] < 8 * 2**30:
        raise RuntimeError('仅暴露一张空闲显存至少 8 GiB 的设备')
    torch.cuda.set_per_process_memory_fraction(.25)
    root = args.root
    for path, expected in read(root / 'manifest.json').items():
        if digest(root / path) != expected:
            raise ValueError('训练包不匹配 ' + path)
    pack = read(root / 'tokens.json')
    if pack['labels'] != LABELS or max(map(len, pack['ids'])) > 160:
        raise ValueError('标签不一致或输入过长')
    if args.job == 'teacher':
        distill(root, pack)
        return
    soft = None
    if args.job != 'direct9':
        teacher = read(root / 'teacher.json')
        if (teacher['tokens'] != digest(root / 'tokens.json')
                or teacher['soft'] != digest(root / 'soft.safetensors')):
            raise ValueError('教师样本顺序或权重发生变化')
        soft = load_file(str(root / 'soft.safetensors'))['teacher']
    train(root, args.job, pack, soft)


if __name__ == '__main__':
    main()
