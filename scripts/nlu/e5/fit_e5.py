"""单卡离线训练。只读取本地 E5 快照和训练、开发词元，不接收盲测材料。"""
import argparse
import hashlib
import json
import math
from pathlib import Path
import time

from safetensors.torch import save_file
import torch
from torch import nn
import torch.nn.functional as F
from transformers import AutoModel

BASE = '1a55775f53449dac10a2bcbc312469fac40b96d53198c407081a831f81c98477'
LABELS = 'CHAT HELP DISCOVERY METADATA UNKNOWN QUERY ANALYSIS REPORT'.split()
BATCH = 32
EPOCHS = 7


def sha(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


class IntentEncoder(nn.Module):
    """共享编码器，分别预测八类意图及是否属于数据动作。后者只用于拒判。"""
    def __init__(self, path):
        super().__init__()
        if sha(Path(path) / 'model.safetensors') != BASE:
            raise ValueError('预训练权重摘要不匹配')
        self.net = AutoModel.from_pretrained(path, local_files_only=True, use_safetensors=True,
                                             add_pooling_layer=False, attn_implementation='eager')
        self.net.embeddings.requires_grad_(False)
        self.head = nn.Sequential(nn.LayerNorm(384), nn.Dropout(0.15), nn.Linear(384, 10))

    def forward(self, ids, mask):
        hidden = self.net(input_ids=ids, attention_mask=mask).last_hidden_state.float()
        x = (hidden * mask.unsqueeze(2)).sum(1) / mask.sum(1, keepdim=True)
        return self.head(x), x

    def delta(self):
        # 只保存有梯度的权重，词嵌入仍由锁定的原始模型提供。
        return {k: p.detach().cpu().half().contiguous()
                for k, p in self.named_parameters() if p.requires_grad}

    def apply_delta(self, weights):
        missing, unexpected = self.load_state_dict(weights, strict=False)
        expected = {name for name, param in self.named_parameters() if not param.requires_grad}
        if set(missing) != expected or unexpected:
            raise ValueError('微调包与实际编码器不一致')


def contrast(features, labels, language):
    # 同意图的跨语言样本获得双倍正对权重，其他意图作为负对。
    x = F.normalize(features - features.mean(0).detach(), dim=-1)
    scores = x @ x.T / 0.12
    self_pair = torch.eye(len(x), device=x.device, dtype=torch.bool)
    pos = labels[:, None].eq(labels) & ~self_pair
    weight = pos.float() * (1 + language[:, None].ne(language).float())
    logp = scores.masked_fill(self_pair, -1e4).log_softmax(-1)
    return -(weight * logp).sum() / weight.sum().clamp_min(1)


def dev_metrics(truth, lang, logits):
    pred = logits[:, :8].argmax(1)
    f1 = []
    for i in range(3):
        mask = lang == i
        tab = torch.bincount(8 * truth[mask] + pred[mask], minlength=64).reshape(8, 8)
        f1.append((2 * tab.diag() / (tab.sum(0) + tab.sum(1)).clamp_min(1)).mean().item())
    risky = int(((pred >= 5) & (truth < 5)).sum())
    return f1, risky


def train(base, root, output, variant, device):
    data = json.loads((root / 'fit.json').read_text(encoding='utf-8'))
    if data['schema'] != 'bi-e5-intent/2.2' or data['labels'] != LABELS or data['base'] != BASE:
        raise ValueError('训练材料版本错误')
    seed = data['seed'] + int(variant == 'paired')
    torch.manual_seed(seed)
    model = IntentEncoder(base).to(device)
    n = data['n']
    lengths = torch.tensor([len(s) for s in data['ids']])
    if lengths.max() > 96 or lengths.min() < 2:
        raise ValueError('词元长度越界')
    ids = nn.utils.rnn.pad_sequence([torch.tensor(s) for s in data['ids']],
                                   batch_first=True, padding_value=data['pad']).to(device)
    y, lang = (torch.tensor(data[k], device=device) for k in ('y', 'lang'))
    source = torch.tensor(data['source'][:n])
    sample = torch.tensor([0.75, 2.2, 1.0])[source]
    sample *= torch.where(lang[:n].cpu() == 2, 1.35, 1.)
    classes = y[:n].cpu()
    sample /= torch.bincount(classes, weights=sample)[classes]
    optim = torch.optim.AdamW([{'params': model.net.encoder.parameters(), 'lr': 2.5e-5},
                               {'params': model.head.parameters(), 'lr': 7e-4}], weight_decay=0.01)
    steps = math.ceil(n / BATCH) * EPOCHS
    warm = math.ceil(steps * .08)
    schedule = torch.optim.lr_scheduler.LambdaLR(
        optim, lambda s: min((s + 1) / warm, 0.55 + .45 * math.cos(math.pi * max(0, s - warm) / (steps - warm))))
    length_device = lengths.to(device)
    positions = torch.arange(ids.size(1), device=device)

    def batch(index):
        width = lengths[index].max().item()
        subset = ids[index, :width]
        mask = positions[:width] < length_device[index, None]
        with torch.autocast(device.type, dtype=torch.bfloat16, enabled=device.type == 'cuda'):
            return model(subset, mask.long())

    @torch.no_grad()
    def export(tag):
        # 使用与本地校准相同的精度导出训练及开发表示，供核分类器拟合。
        model.eval()
        rows = []
        for idx in torch.arange(len(ids)).split(BATCH):
            width = lengths[idx].max().item()
            mask = positions[:width] < length_device[idx, None]
            logits, pooled = model(ids[idx, :width], mask.long())
            rows.append(torch.cat([pooled, logits], 1).cpu())
        save_file({'features': torch.cat(rows)}, str(output / (tag + '-features.safetensors')))

    if variant == 'plain':
        export('base')
    history, best = [], None
    start = time.monotonic()
    first = next(model.net.encoder.parameters())
    original = first.detach().clone()
    for epoch in range(1, EPOCHS + 1):
        model.train()
        for idx in torch.multinomial(sample, n, replacement=True).split(BATCH):
            optim.zero_grad(set_to_none=True)
            out, x = batch(idx)
            logits = out.float()
            target = y[idx]
            loss = F.cross_entropy(logits[:, :8], target, label_smoothing=.025)
            loss += .22 * F.cross_entropy(logits[:, 8:], (target >= 5).long())
            if variant == 'paired':
                loss += .12 * contrast(x, target, lang[idx])
            if not torch.isfinite(loss):
                raise ValueError('训练损失无效')
            loss.backward()
            nn.utils.clip_grad_norm_(model.parameters(), 1.)
            optim.step()
            schedule.step()
        model.eval()
        with torch.no_grad():
            out = torch.cat([batch(i)[0].float().cpu() for i in torch.arange(n, len(ids)).split(BATCH)])
        f1, risk = dev_metrics(y[n:].cpu(), lang[n:].cpu(), out)
        row = dict(epoch=epoch, f1=f1, risk=risk, seconds=round(time.monotonic() - start, 2))
        print(variant, row, flush=True)
        history.append(row)
        rank = (min(f1), sum(f1), -risk)
        if best is None or rank > best:
            best = rank
            selected = epoch
            checkpoint = model.delta()
            change = float((first.detach() - original).abs().max())
    if not change > 0:
        raise RuntimeError('编码层未更新')
    path = output / (variant + '.safetensors')
    save_file(checkpoint, str(path))
    model.apply_delta(checkpoint)
    export(variant)
    report = dict(variant=variant, seed=seed, history=history, epoch=selected, sha256=sha(path),
                  train_sha256=sha(root / 'fit.json'), torch=torch.__version__, delta=change,
                  trainable=sum(p.numel() for p in model.parameters() if p.requires_grad),
                  peak_mib=torch.cuda.max_memory_allocated() / 2**20 if device.type == 'cuda' else None)
    with (output / (variant + '.json')).open('x', encoding='utf-8') as f:
        json.dump(report, f, indent=2)
        f.write('\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('base', type=Path)
    parser.add_argument('root', type=Path)
    parser.add_argument('--device', choices=['cpu', 'cuda'], default='cuda')
    args = parser.parse_args()
    device = torch.device(args.device)
    if device.type == 'cuda':
        if torch.cuda.device_count() != 1 or torch.cuda.mem_get_info()[0] < 5 * 2**30:
            raise RuntimeError('请仅暴露一张有至少 5 GiB 余量的 GPU')
        torch.cuda.set_per_process_memory_fraction(.12, device=0)
        print('GPU', torch.cuda.get_device_name(0), flush=True)
    output = args.root / 'models22'
    output.mkdir()
    for variant in ('plain', 'paired'):
        train(args.base, args.root, output, variant, device)


if __name__ == '__main__':
    main()
