"""补充实验。相同主题的对照问法只参与训练，模型选择仍只使用开发集。"""
import argparse
import json

import torch
from torch.nn import functional as F
from safetensors.torch import load_file, save_file

from corpus import LABELS, SEED, augmented, blind, digest, external, fingerprint, save, styled
from encoder import MODELS, Top, batches, encode, evaluate, load, representation, restore


@torch.no_grad()
def features(top, data):
    h, mask, frozen = data
    tuned = torch.empty_like(frozen)
    for idx in batches(mask, False):
        tuned[idx] = representation(top, h, mask, idx)
    return torch.stack((frozen, tuned))


def kernel(train, samples, mix, power):
    # 中心只从训练数据估计。组合微调前后的余弦相似度，不使用盲测集的分布。
    mean = train.mean(1, keepdim=True)
    cosine = F.normalize(samples - mean, dim=-1) @ F.normalize(train - mean, dim=-1).transpose(1, 2)
    similarity = cosine[0] * (1 - mix) + cosine[1] * mix
    return ((1 + similarity) / 2).pow(power)


def fit(folder, train, dev, cal, features_all, variant):
    x, v, c = torch.split(features_all, [len(train), len(dev), len(cal)], dim=1)
    labels = torch.tensor([r.label for r in train])
    y = F.one_hot(labels, len(LABELS)).float()
    weight = torch.bincount(labels)[labels].float()
    penalty = weight / weight.mean()
    best = (-1, -1)
    for mix in (0., 0.5, 1.):
        for power in (1, 3):
            gram = kernel(x, x, mix, power)
            test = kernel(x, v, mix, power)
            for reg in (0.03, 0.3, 3.):
                alpha = torch.linalg.solve(gram + torch.diag(penalty * reg), y)
                f1 = evaluate(test @ alpha, dev)
                rank = (min(f1), sum(f1))
                if rank > best:
                    best = rank
                    settings = dict(mix=mix, power=power, reg=reg, f1=f1, count=len(train),
                                    train=fingerprint(train), dev=fingerprint(dev), calibration=fingerprint(cal))
                    selected = alpha
    path = folder / (variant + '.safetensors')
    save_file({'x': x.contiguous(), 'alpha': selected.contiguous()}, str(path))
    settings['sha256'] = digest(path)
    save(folder / (variant + '.json'), settings)
    logits = kernel(x, c, settings['mix'], settings['power']) @ selected
    save(folder / (variant + '-cal.json'), (logits * 10).tolist())
    print(settings, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['train', 'predict'])
    parser.add_argument('name', choices=MODELS)
    parser.add_argument('root', type=external)
    parser.add_argument('--inputs')
    parser.add_argument('--style', action='store_true')
    parser.add_argument('--threads', type=int, default=4)
    args = parser.parse_args()
    torch.manual_seed(SEED)
    torch.set_num_threads(args.threads)
    folder = args.root / args.name
    variant = 'style' if args.style else 'contrast'
    tokenizer, net = load(args.root / 'models', args.name)
    top = Top(net).eval()
    if digest(folder / 'tuned.safetensors') != json.loads((folder / 'training.json').read_text())['tuned']['sha256']:
        raise ValueError('微调层摘要不符')
    if args.action == 'train':
        if (folder / (variant + '.safetensors')).exists():
            raise FileExistsError('该目录已有对照训练产物')
        train, dev, cal = styled() if args.style else augmented()
        data = encode(args.name, tokenizer, net, train + dev + cal)
        # 加载微调层只影响缓存之后的计算，底层与原始池化结果沿用同一个预训练版本。
        restore(top, folder / 'tuned.safetensors', True)
        fit(folder, train, dev, cal, features(top, data), variant)
    else:
        ids, rows = blind(args.inputs)
        data = encode(args.name, tokenizer, net, rows)
        restore(top, folder / 'tuned.safetensors', True)
        x = features(top, data)
        info = json.loads((folder / (variant + '.json')).read_text())
        path = folder / (variant + '.safetensors')
        if info['sha256'] != digest(path):
            raise ValueError('模型摘要不一致')
        params = load_file(str(path))
        raw = kernel(params['x'], x, info['mix'], info['power']) @ params['alpha']
        save(folder / (variant + '-blind.json'), dict(zip(ids, (raw * 10).tolist(), strict=True)))


if __name__ == '__main__':
    main()
