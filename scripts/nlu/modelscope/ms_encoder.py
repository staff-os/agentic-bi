"""ModelScope 固定模型快照。训练端只收词元，禁止加载外部仓库代码。"""
import argparse
import hashlib
import json
import math
from pathlib import Path
import time

import torch
import torch.nn.functional as F
from torch import nn
from safetensors.torch import save_file
from transformers import AutoModel

NAMES = {'base': 'multilingual-e5-base', 'qwen': 'Qwen3-Embedding-0.6B'}
HASHES = {
    'base': 'a18a44fad1d0b46ded15928144138cff1135d5cc8233bdd90be5f18822de09a7',
    'qwen': '0437e45c94563b09e13cb7a64478fc406947a93cb34a7e05870fc8dcd48e23fd',
}
LABELS = 'CHAT HELP DISCOVERY METADATA UNKNOWN QUERY ANALYSIS REPORT'.split()
SEED = 20261229


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def tokenize(folder, name, texts):
    from transformers import AutoTokenizer
    tokenizer = AutoTokenizer.from_pretrained(folder / NAMES[name], local_files_only=True,
                                               trust_remote_code=False)
    prefix = ('query: ' if name == 'base' else
              'Instruct: Represent the requested action of a multilingual business analytics message. '
              'Distinguish requests for instructions or definitions from requests to execute.\nQuery:')
    ids = tokenizer([prefix + t for t in texts], truncation=False)['input_ids']
    if not ids or min(map(len, ids)) < 2 or max(map(len, ids)) > 160:
        raise ValueError('输入为空或过长，不允许截断后继续计分')
    return dict(ids=ids, pad=tokenizer.pad_token_id)


def tensors(pack, device):
    lengths = torch.tensor([len(s) for s in pack['ids']])
    ids = nn.utils.rnn.pad_sequence([torch.tensor(s) for s in pack['ids']], batch_first=True,
                                    padding_value=pack['pad']).to(device)
    mask = torch.arange(ids.size(1))[None, :] < lengths[:, None]
    return ids, mask.to(device), lengths


class Encoder(nn.Module):
    def __init__(self, folder, name):
        super().__init__()
        self.name = name
        path = folder / NAMES[name]
        if digest(path / 'model.safetensors') != HASHES[name]:
            raise ValueError('模型权重校验失败')
        kwargs = {'add_pooling_layer': False} if name == 'base' else {}
        self.net = AutoModel.from_pretrained(path, local_files_only=True, use_safetensors=True,
                                             trust_remote_code=False, dtype=torch.float32,
                                             attn_implementation='sdpa', **kwargs)
        self.net.requires_grad_(False)
        self.net.config.use_cache = False
        if name == 'base':
            self.net.encoder.layer[-3:].requires_grad_(True)
            self.head = nn.Sequential(nn.LayerNorm(768), nn.Dropout(.12), nn.Linear(768, 8))

    def forward(self, ids, mask):
        x = self.net(input_ids=ids, attention_mask=mask.long()).last_hidden_state.float()
        if self.name == 'base':
            return (x * mask.unsqueeze(2)).sum(1) / mask.sum(1, keepdim=True)
        # 右侧填充，取每个样本最后一个非填充位置。
        return x[torch.arange(len(ids), device=ids.device), mask.sum(1) - 1]

    def load_delta(self, state):
        expected = {name for name, p in self.named_parameters() if not p.requires_grad}
        missing, unknown = self.load_state_dict(state, strict=False)
        if set(missing) != expected or unknown:
            raise ValueError('增量参数与底座不一致')


@torch.no_grad()
def encode(net, parts, batch=32):
    net.eval()
    ids, mask, lengths = parts
    out = torch.empty(len(ids), net.net.config.hidden_size)
    for idx in lengths.argsort().split(batch):
        n = int(lengths[idx].max())
        out[idx] = net(ids[idx, :n], mask[idx, :n]).cpu()
    return out


def train_top(net, data, y, lang, source, n):
    # 使用原项目的 4,989 条问法微调。Gretel 只在核分类对照组中加入。
    ids, mask, lengths = data
    classes = y[:n].cpu()
    weight = torch.tensor([.75, 2.2, 1.])[source[:n]]
    weight *= torch.where(lang[:n].cpu() == 2, 1.35, 1.)
    weight /= torch.bincount(classes, weights=weight)[classes]
    optimizer = torch.optim.AdamW([{'params': net.net.encoder.layer[-3:].parameters(), 'lr': 2e-5},
                                   {'params': net.head.parameters(), 'lr': .0006}], weight_decay=.01)
    batch, epochs = 32, 6
    total = epochs * math.ceil(n / batch)
    schedule = torch.optim.lr_scheduler.LambdaLR(
        optimizer, lambda i: min((i + 1) / max(1, total * .08),
                                 .55 + .45 * math.cos(math.pi * i / total)))
    best = (-1, -1)
    history = []
    first = next(net.net.encoder.layer[-3].parameters())
    original = first.detach().clone()
    for epoch in range(1, epochs + 1):
        net.eval()
        net.net.encoder.layer[-3:].train()
        net.head.train()
        for idx in torch.multinomial(weight, n, replacement=True).split(batch):
            width = int(lengths[idx].max())
            optimizer.zero_grad(set_to_none=True)
            x = net(ids[idx, :width], mask[idx, :width])
            loss = F.cross_entropy(net.head(x), y[idx], label_smoothing=.025)
            loss.backward()
            nn.utils.clip_grad_norm_(net.parameters(), 1., error_if_nonfinite=True)
            optimizer.step()
            schedule.step()
        net.eval()
        dev = encode(net, tuple(v[n:len(y)] for v in data))
        with torch.no_grad():
            pred = net.head(dev.to(ids.device)).argmax(1)
            f1 = []
            for i in range(3):
                k = lang[n:] == i
                table = torch.bincount(y[n:][k] * 8 + pred[k], minlength=64).view(8, 8)
                f1.append(float((2 * table.diag() / (table.sum(0) + table.sum(1))).mean()))
        history.append(f1)
        print('epoch', epoch, f1, flush=True)
        if (min(f1), sum(f1)) > best:
            best = min(f1), sum(f1)
            selected = epoch
            delta = float((first.detach() - original).abs().max())
            checkpoint = {k: p.detach().cpu().clone() for k, p in net.named_parameters() if p.requires_grad}
    if not delta > 0:
        raise RuntimeError('编码层未更新')
    net.load_delta(checkpoint)
    return checkpoint, dict(epoch=selected, f1=history, delta=delta,
                             updated=sum(p.numel() for p in checkpoint.values()))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('name', choices=NAMES)
    parser.add_argument('root', type=Path)
    args = parser.parse_args()
    root, name = args.root, args.name
    if torch.cuda.device_count() != 1 or torch.cuda.mem_get_info()[0] < 8 * 2**30:
        raise RuntimeError('仅使用一张空闲 GPU，显存余量至少 8 GiB')
    torch.cuda.set_per_process_memory_fraction(.26)
    torch.manual_seed(SEED)
    torch.set_float32_matmul_precision('highest')
    started = time.monotonic()
    folder = root / ('run-' + name)
    folder.mkdir()
    path = root / (name + '-tokens.json')
    pack = json.loads(path.read_text(encoding='utf-8'))
    if pack['labels'] != LABELS or pack['name'] != name or len(pack['ids']) != pack['rows']:
        raise ValueError('输入契约不一致')
    parts = tensors(pack, 'cuda')
    net = Encoder(root, name).cuda()
    data = {'frozen': encode(net, parts)}
    report = dict(base=HASHES[name], tokens=digest(path), seed=SEED, rows=pack['rows'],
                  gpu=torch.cuda.get_device_name(0), torch=torch.__version__)
    if name == 'base':
        y = torch.tensor(pack['y'], device='cuda')
        lang = torch.tensor(pack['lang'], device='cuda')
        checkpoint, stats = train_top(net, parts, y, lang, torch.tensor(pack['source']), pack['n'])
        data['tuned'] = encode(net, parts)
        save_file(checkpoint, str(folder / 'top.safetensors'))
        report.update(stats)
    save_file(data, str(folder / 'features.safetensors'))
    report.update(seconds=time.monotonic() - started, peak_mib=torch.cuda.max_memory_allocated() / 2**20)
    report['files'] = {p.name: digest(p) for p in folder.glob('*.safetensors')}
    (folder / 'run.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(report)


if __name__ == '__main__':
    main()
