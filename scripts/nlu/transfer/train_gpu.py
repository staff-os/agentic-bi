"""E5-base 单卡训练。两条路线独立启动，训练进程只使用训练和开发词元。"""
import argparse
import json
import math
from pathlib import Path
import sys
import time

import torch
from torch import nn
import torch.nn.functional as F
from safetensors.torch import load_file, save_file

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'modelscope'))
from ms_encoder import Encoder, LABELS, digest, encode, tensors

TEACHER = '62ef14cfc7832b1df841efbb9f3e9ec24f2a24ff4384b6c5ba4f0c3d1ff9c573'
SEED = 20261230
EPOCHS = 7
BATCH = 48


def model_for(base, mode, device):
    net = Encoder(base, 'base')
    if mode == 'retain':
        path = base / 'top.safetensors'
        if digest(path) != TEACHER:
            raise ValueError('上轮增量权重摘要不匹配')
        net.load_delta(load_file(str(path)))
    elif mode == 'broaden':
        net.net.encoder.layer[-6:].requires_grad_(True)
    else:
        raise ValueError('未知训练路线')
    # 额外判断是否需要触发业务动作。永远不能用这个预测直接派发查询。
    net.action = nn.Sequential(nn.LayerNorm(768), nn.Dropout(.12), nn.Linear(768, 2))
    return net.to(device)


def objective(net, x, y, lang, teacher, old):
    logits = net.head(x)
    ce = F.cross_entropy(logits, y, label_smoothing=.025)
    loss = ce + .25 * F.cross_entropy(net.action(x), (y >= 5).long(), label_smoothing=.02)
    if teacher is not None:
        # 只在旧训练样本且教师判对时蒸馏，避免把错误标签当软目标。
        keep = old & (teacher.argmax(1) == y)
        distill = F.kl_div((logits / 2).log_softmax(1), (teacher / 2).softmax(1),
                           reduction='none').sum(1)
        return loss + .8 * (keep * distill).sum() / keep.sum().clamp_min(1)
    # 同类跨语种样本为正对。额外区分相近任务，不按行业或原问句做匹配。
    z = F.normalize(x - x.mean(0).detach(), dim=1)
    diagonal = torch.eye(len(x), dtype=torch.bool, device=x.device)
    positives = ((y[:, None] == y) & ~diagonal).float() * (1. + (lang[:, None] != lang))
    logp = ((z @ z.T) / .15).masked_fill(diagonal, -1e4).log_softmax(1)
    return loss - .12 * (positives * logp).sum() / positives.sum().clamp_min(1)


def choose_weights(y, lang, src):
    # 用采样平衡语种和意图，不依据历史题的个别错题加权。
    raw = torch.tensor([.8, 1.4, .95, 1.9, 1.1])[src]
    groups = lang * 8 + y
    return raw / torch.bincount(groups, weights=raw)[groups] * torch.where(lang == 0, 1.4, 1.)


@torch.no_grad()
def outputs(net, data):
    x = encode(net, data)
    device = next(net.parameters()).device
    z = x.to(device)
    return torch.cat((x, net.head(z).cpu(), net.action(z).cpu()), 1)


def rank(logits, lang, y):
    result = []
    pred = logits.argmax(1)
    for i in range(3):
        subset = lang == i
        table = torch.bincount(8 * y[subset] + pred[subset], minlength=64).view(8, 8)
        result.append(float((2 * table.diag() / (table.sum(0) + table.sum(1))).mean()))
    risk = int(((y < 5) & (pred >= 5)).sum())
    return result, risk


def train(root, mode):
    if torch.cuda.device_count() != 1 or torch.cuda.mem_get_info()[0] < 8 * 2**30:
        raise RuntimeError('每进程只使用一张至少有 8 GiB 余量的 GPU')
    torch.cuda.set_per_process_memory_fraction(.25)
    torch.manual_seed(SEED)
    started = time.monotonic()
    dest = root / mode
    dest.mkdir()
    pack = json.loads((root / 'tokens.json').read_text(encoding='utf-8'))
    if pack['labels'] != LABELS or max(map(len, pack['ids'])) > 160:
        raise ValueError('数据版本或长度不匹配')
    data = tensors(pack, 'cuda')
    ids, mask, lengths = data
    n = pack['n']
    y, lang, src = (torch.tensor(pack[k]) for k in ('y', 'lang', 'source'))
    if not (n == len(src) < len(y) == len(ids) == len(lang)):
        raise ValueError('样本和标签没有对齐')
    weights = choose_weights(y[:n], lang[:n], src)
    net = model_for(root, mode, 'cuda')
    teacher = None
    if mode == 'retain':
        teacher = outputs(net, tuple(v[:n] for v in data))[:, 768:776].cuda()
    blocks = net.net.encoder.layer[-3 if mode == 'retain' else -6:]
    optim = torch.optim.AdamW([{'params': blocks.parameters(), 'lr': 9e-6 if teacher is not None else 1.8e-5},
                               {'params': net.head.parameters(), 'lr': 1.8e-4 if teacher is not None else 5e-4},
                               {'params': net.action.parameters(), 'lr': 5e-4}], weight_decay=.01)
    total = EPOCHS * math.ceil(n / BATCH)
    schedule = torch.optim.lr_scheduler.LambdaLR(optim, lambda i: min(
        (i + 1) / (total * .08), .55 + .45 * math.cos(math.pi * i / total)))
    best, history = None, []
    first = next(blocks.parameters())
    original = first.detach().clone()
    for epoch in range(1, EPOCHS + 1):
        net.eval()
        blocks.train()
        net.head.train()
        net.action.train()
        for idx in torch.multinomial(weights, n, replacement=True).split(BATCH):
            width = int(lengths[idx].max())
            optim.zero_grad(set_to_none=True)
            with torch.autocast('cuda', dtype=torch.bfloat16):
                x = net(ids[idx, :width], mask[idx, :width])
            loss = objective(net, x, y[idx].cuda(), lang[idx].cuda(),
                             teacher[idx] if teacher is not None else None, (src[idx] < 3).cuda())
            loss.backward()
            nn.utils.clip_grad_norm_(net.parameters(), 1., error_if_nonfinite=True)
            optim.step()
            schedule.step()
        dev = outputs(net, tuple(v[n:] for v in data))
        f1, risk = rank(dev[:, 768:776], lang[n:], y[n:])
        history.append(dict(epoch=epoch, f1=f1, risk=risk, seconds=time.monotonic() - started))
        print(mode, history[-1], flush=True)
        # 先照顾最弱的语言组，再比较均值和误触发风险。
        merit = (min(f1), sum(f1), -risk)
        if best is None or merit > best:
            best = merit
            selected = epoch
            change = float((first.detach() - original).abs().max())
            state = {k: p.detach().cpu().clone() for k, p in net.named_parameters() if p.requires_grad}
    if not change > 0:
        raise ValueError('编码层未更新')
    net.load_delta(state)
    save_file(state, str(dest / 'delta.safetensors'))
    save_file({'x': outputs(net, data)}, str(dest / 'cache.safetensors'))
    report = dict(mode=mode, history=history, selected=selected, seed=SEED,
                  trainable=sum(v.numel() for v in state.values()), delta=change,
                  peak_mib=torch.cuda.max_memory_allocated() / 2**20, device=torch.cuda.get_device_name(),
                  torch=torch.__version__, sha256=digest(root / 'tokens.json'),
                  files={p.name: digest(p) for p in dest.glob('*.safetensors')})
    (dest / 'train.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('root', type=Path)
    parser.add_argument('mode', choices=['retain', 'broaden'])
    args = parser.parse_args()
    train(args.root, args.mode)
