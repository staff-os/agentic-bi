"""同一 E5-base 底座的单模型学生。训练时读取软标签，推理时不依赖教师。"""
import json
import math
from pathlib import Path
import sys

import torch
from torch import nn
import torch.nn.functional as F
from safetensors.torch import load_file

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'modelscope'))
from ms_encoder import Encoder, LABELS, digest, tensors, encode

ROUTES = ('original', 'retain', 'broaden')
STUDENTS = ('direct9', 'distill9', 'distill12')
SEED = 20261231
BATCH = 48


def read(path):
    return json.loads(path.read_text(encoding='utf8'))


def add_heads(net):
    net.action = nn.Sequential(nn.LayerNorm(768), nn.Dropout(.12), nn.Linear(768, 2))


def student(base, variant, device, initial=None):
    if variant not in STUDENTS:
        raise ValueError('未登记的训练分支')
    net = Encoder(base, 'base')
    net.net.encoder.layer[-6:].requires_grad_(True)
    add_heads(net)
    if initial is not None:
        net.load_delta(load_file(str(initial)))
    if variant.endswith('9'):
        # 前六层保持原序，保留上层三段各自的最后一层。先载入教师起点再删层。
        encoder = net.net.encoder
        encoder.layer = nn.ModuleList([encoder.layer[i] for i in (*range(6), 7, 9, 11)])
        net.net.config.num_hidden_layers = 9
    net.net.encoder.layer[4:].requires_grad_(True)
    return net.to(device)


@torch.no_grad()
def evaluate(net, batch):
    x = encode(net, batch, BATCH)
    device = next(net.parameters()).device
    features = x.to(device)
    return torch.cat((x, net.head(features).cpu(), net.action(features).cpu()), 1)


def distillation(logits, target, soft, tau=2.0):
    # 教师只在正确训练样本上提供类别间关系。置信度低时缩小其影响。
    if soft.shape != logits.shape or not torch.isfinite(soft).all():
        raise ValueError('教师概率异常')
    best, second = soft.topk(2).values.unbind(1)
    reliability = (soft.argmax(1) == target).float() * (best - second)
    distribution = (soft.clamp_min(1e-9).log() / tau).softmax(1)
    kl = F.kl_div((logits / tau).log_softmax(1), distribution, reduction='none').sum(1)
    return tau**2 * (kl * reliability).mean()


def objective(net, x, labels, soft=None):
    logits = net.head(x)
    # 非执行类被误判为动作时加大惩罚。动作头使用同一次前向的表示。
    is_data = (labels >= LABELS.index('QUERY')).long()
    action = net.action(x)
    penalty = F.cross_entropy(action, is_data, label_smoothing=.02, reduction='none')
    hard = F.cross_entropy(logits, labels, label_smoothing=.025)
    loss = hard + .22 * (penalty * (2 - is_data)).mean()
    if soft is not None:
        loss = loss + .45 * distillation(logits, labels, soft)
    return loss


def weights(y, languages, source):
    # 平衡同语言的八个意图，再提高中文保留样本和新增手写样本的抽样权重。
    raw = torch.tensor([.8, 1.35, .95, 1.55, 1.05, 2., 1.1])[source]
    groups = languages * len(LABELS) + y
    return raw / torch.bincount(groups, weights=raw)[groups] * torch.where(languages == 0, 1.35, 1.)


def measure(logits, y, languages):
    pred = logits.argmax(1)
    values = []
    for i in range(3):
        rows = languages == i
        mat = torch.bincount(8 * y[rows] + pred[rows], minlength=64).view(8, 8)
        if not mat.sum(1).min():
            raise ValueError('开发材料缺少类别')
        values.append(float((2 * mat.diag() / (mat.sum(0) + mat.sum(1))).mean()))
    risk = int(((pred >= 5) & (y < 5)).sum())
    return values, risk


def train(root, variant, pack, teacher):
    import time
    from safetensors.torch import save_file
    start = time.monotonic()
    folder = root / variant
    folder.mkdir()
    torch.manual_seed(SEED)
    n = pack['n']
    net = student(root, variant, 'cuda', root / 'broaden/delta.safetensors')
    parts = tensors(pack, 'cuda')
    ids, mask, lengths = parts
    y, lang, src = (torch.tensor(pack[k]) for k in ('y', 'lang', 'source'))
    if not (len(src) == n < len(ids) == len(y) == len(lang)):
        raise ValueError('样本、标签、数据来源未对齐')
    if teacher is not None and teacher.shape != (n, len(LABELS)):
        raise ValueError('蒸馏数据只能覆盖训练分区')
    sample = weights(y[:n], lang[:n], src)
    blocks = net.net.encoder.layer[4:]
    optimizer = torch.optim.AdamW([
        {'params': blocks.parameters(), 'lr': 1.6e-5 if variant.endswith('9') else 9e-6},
        {'params': net.head.parameters(), 'lr': .00018},
        {'params': net.action.parameters(), 'lr': .00018},
    ], weight_decay=.01)
    epochs = 7
    steps = epochs * math.ceil(n / BATCH)
    schedule = torch.optim.lr_scheduler.LambdaLR(optimizer, lambda i: min(
        (i + 1) / (steps * .08), .55 + .45 * math.cos(math.pi * i / steps)))
    reference = next(blocks.parameters()).detach().clone()
    rows, best = [], None
    for epoch in range(1, epochs + 1):
        net.eval()
        blocks.train()
        net.head.train()
        net.action.train()
        for index in torch.multinomial(sample, n, replacement=True).split(BATCH):
            length = int(lengths[index].max())
            optimizer.zero_grad(set_to_none=True)
            with torch.autocast('cuda', dtype=torch.bfloat16):
                x = net(ids[index, :length], mask[index, :length])
            loss = objective(net, x, y[index].cuda(),
                             None if teacher is None else teacher[index].cuda())
            loss.backward()
            nn.utils.clip_grad_norm_(net.parameters(), 1., error_if_nonfinite=True)
            optimizer.step()
            schedule.step()
        dev = evaluate(net, tuple(v[n:] for v in parts))
        scores, risk = measure(dev[:, 768:776], y[n:], lang[n:])
        row = dict(epoch=epoch, f1=scores, risk=risk, seconds=time.monotonic() - start)
        rows.append(row)
        print(variant, row, flush=True)
        rank = (min(scores) - risk / len(dev), sum(scores), -risk)
        if best is None or rank > best:
            best, selected = rank, epoch
            delta = float((next(blocks.parameters()).detach() - reference).abs().max())
            state = {k: v.detach().cpu().clone() for k, v in net.named_parameters() if v.requires_grad}
    if not delta > 0:
        raise ValueError('参数未更新')
    net.load_delta(state)
    save_file(state, str(folder / 'delta.safetensors'))
    save_file({'x': evaluate(net, parts)}, str(folder / 'cache.safetensors'))
    report = dict(model=variant, epoch=selected, history=rows, seed=SEED, delta=delta,
                  trainable=sum(v.numel() for v in state.values()), gpu=torch.cuda.get_device_name(),
                  device_peak_mib=torch.cuda.max_memory_allocated() / 2**20, torch=torch.__version__,
                  tokens=digest(root / 'tokens.json'),
                  teacher=digest(root / 'soft.safetensors') if teacher is not None else None,
                  files={p.name: digest(p) for p in folder.glob('*.safetensors')})
    (folder / 'run.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
