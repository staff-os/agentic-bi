"""仅在本地 CPU 上训练意图分类头和编码器最后两层。"""
import argparse
import json
import time

import torch
from torch import nn
import torch.nn.functional as F
from safetensors.torch import load_file, save_file
from transformers import AutoModel, AutoTokenizer, __version__ as transformers_version

from corpus import LABELS, LANGS, SEED, blind, digest, external, fingerprint, save, splits, training

MODELS = {
    'e5': ('multilingual-e5-small', '1a55775f53449dac10a2bcbc312469fac40b96d53198c407081a831f81c98477'),
    'xlmr': ('xlm-roberta-base', '6fd4797bc397c3b8b55d6bb5740366b57e6a3ce91c04c77f22aafc0c128e6feb'),
}
BATCH = 32
MAX_LENGTH = 96


def load(root, name):
    folder, expected = MODELS[name]
    path = external(root) / folder
    if digest(path / 'model.safetensors') != expected:
        raise ValueError('预训练权重版本不匹配')
    tokenizer = AutoTokenizer.from_pretrained(path, local_files_only=True)
    net = AutoModel.from_pretrained(path, local_files_only=True, use_safetensors=True,
                                    add_pooling_layer=False, attn_implementation='eager')
    if len(net.encoder.layer) != 12 or net.config.hidden_size != (384 if name == 'e5' else 768):
        raise ValueError('意外的编码器结构')
    return tokenizer, net.eval().requires_grad_(False)


def pool(x, mask):
    weights = mask.unsqueeze(-1).to(x.dtype)
    return (x * weights).sum(1) / weights.sum(1)


@torch.no_grad()
def encode(name, tokenizer, net, rows):
    # 保留未截断的文本，超长时显式中止，不能静默删掉否定或后半句。
    prefix = 'query: ' if name == 'e5' else ''
    inputs = tokenizer([prefix + r.text for r in rows], padding=True, return_tensors='pt',
                       return_token_type_ids=False, truncation=False)
    mask = inputs['attention_mask']
    if mask.size(1) > MAX_LENGTH:
        raise ValueError('输入超长，不能截断后参评')
    # 按长度分桶，恢复原始顺序。固定底层输出只计算一次，缓存不含可训练层的梯度。
    n, width = mask.shape
    lower = torch.zeros(n, width, net.config.hidden_size)
    pooled = torch.empty(n, net.config.hidden_size)
    start = time.perf_counter()
    for k, idx in enumerate(torch.argsort(mask.sum(1)).split(BATCH)):
        size = int(mask[idx].sum(1).max())
        part = {key: val[idx, :size] for key, val in inputs.items()}
        result = net(**part, output_hidden_states=True)
        lower[idx, :size] = result.hidden_states[-3]
        pooled[idx] = pool(result.last_hidden_state, part['attention_mask'])
        if k % 20 == 0:
            print('encode', name, k * BATCH, '/', n, round(time.perf_counter() - start, 2), flush=True)
    return lower, mask, pooled


class Top(nn.Module):
    def __init__(self, net):
        super().__init__()
        self.layers = net.encoder.layer[-2:]
        self.head = nn.Linear(net.config.hidden_size, len(LABELS))
        self.register_buffer('center', torch.zeros(net.config.hidden_size))

    def forward(self, hidden, mask):
        bias = (1.0 - mask[:, None, None, :].float()) * torch.finfo(torch.float32).min
        for layer in self.layers:
            hidden = layer(hidden, attention_mask=bias)[0]
        return pool(hidden, mask)

    def classify(self, features):
        centered = F.layer_norm(features - self.center, [features.size(1)])
        return self.head(F.dropout(centered, p=0.12, training=self.training))


def batches(mask, shuffle):
    # 训练只混合相近长度的小批，避免长尾句子拖慢全部步骤。
    order = torch.argsort(mask.sum(1) + (torch.rand(len(mask)) * 6 if shuffle else 0))
    parts = list(order.split(BATCH))
    if shuffle:
        return [parts[i] for i in torch.randperm(len(parts))]
    return parts


def representation(model, hidden, mask, idx):
    width = int(mask[idx].sum(1).max())
    return model(hidden[idx, :width], mask[idx, :width])


@torch.no_grad()
def logits(model, data, tuned):
    model.eval()
    hidden, mask, frozen = data
    if not tuned:
        return model.classify(frozen)
    out = torch.empty(len(mask), len(LABELS))
    for idx in batches(mask, False):
        out[idx] = model.classify(representation(model, hidden, mask, idx))
    return out


def evaluate(scores, items):
    actual = scores.argmax(1)
    values = []
    for lang in LANGS:
        matrix = torch.zeros(len(LABELS), len(LABELS))
        for row, label in zip(items, actual.tolist(), strict=True):
            if row.lang == lang:
                matrix[row.label, label] += 1
        values.append(float((2 * matrix.diag() / (matrix.sum(0) + matrix.sum(1)).clamp_min(1)).mean()))
    return values


def store_top(top, path, tuned):
    state = {k: v.contiguous() for k, v in top.state_dict().items()
             if tuned or not k.startswith('layers.')}
    save_file(state, str(path))


def restore(top, path, tuned):
    state = load_file(str(path))
    if not tuned:
        state.update({k: v for k, v in top.state_dict().items() if k.startswith('layers.')})
    top.load_state_dict(state)


def fit(name, model, train, dev, train_data, dev_data, directory, probe):
    y = torch.tensor([r.label for r in train])
    weights = torch.bincount(y).float().rsqrt()
    weights /= weights.mean()
    hidden, mask, frozen = train_data
    if probe:
        model.center.copy_(frozen.mean(0))
        optimizer = torch.optim.AdamW(model.head.parameters(), lr=0.003, weight_decay=0.05)
    else:
        model.layers.requires_grad_(True)
        encoder_lr = 5e-5 if name == 'e5' else 2e-5
        optimizer = torch.optim.AdamW([{'params': model.layers.parameters(), 'lr': encoder_lr},
                                       {'params': model.head.parameters(), 'lr': 0.0006}], weight_decay=0.01)
    epochs = 16 if probe else 6
    schedule = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, epochs, eta_min=1e-6)
    path = directory / ('probe.safetensors' if probe else 'tuned.safetensors')
    history, best = [], (-1, -1)
    start = time.perf_counter()
    for epoch in range(1, epochs + 1):
        model.train()
        for idx in batches(mask, True):
            optimizer.zero_grad(set_to_none=True)
            x = frozen[idx] if probe else representation(model, hidden, mask, idx)
            loss = F.cross_entropy(model.classify(x), y[idx], weight=weights, label_smoothing=0.025)
            loss.backward()
            nn.utils.clip_grad_norm_(model.parameters(), 1.)
            optimizer.step()
        schedule.step()
        scores = evaluate(logits(model, dev_data, not probe), dev)
        # 选择最弱语言更稳的轮次。只用开发集，与校准、独立验收隔离。
        rank = (min(scores), sum(scores))
        history.append({'epoch': epoch, 'f1': scores})
        if rank > best:
            best = rank
            store_top(model, path, not probe)
            selected = epoch
        print(path.name, epoch, [round(x, 4) for x in scores],
              round(time.perf_counter() - start, 2), flush=True)
    restore(model, path, not probe)
    return dict(epoch=selected, history=history, sha256=digest(path),
                seconds=time.perf_counter() - start)


def merge(*arrays):
    width = max(data[1].size(1) for data in arrays)
    hidden = torch.cat([F.pad(a, (0, 0, 0, width - b.size(1))) for a, b, _ in arrays])
    mask = torch.cat([F.pad(b, (0, width - b.size(1))) for _, b, _ in arrays])
    return hidden, mask, torch.cat([d[2] for d in arrays])


def prepare(name, tokenizer, net, folder):
    rows = training()
    data = encode(name, tokenizer, net, rows)
    save_file(dict(zip(('lower', 'mask', 'pooled'), data)), str(folder / 'base.safetensors'),
              metadata={'rows': fingerprint(rows), 'name': name, 'code': digest(__file_path())})


def __file_path():
    from pathlib import Path
    return Path(__file__)


def fit_all(name, tokenizer, net, model, folder):
    train, dev, calibration = splits()
    path = folder / 'base.safetensors'
    if path.exists():
        from safetensors import safe_open
        with safe_open(str(path), framework='pt') as bundle:
            meta = bundle.metadata()
            if meta != {'rows': fingerprint(training()), 'name': name, 'code': digest(__file_path())}:
                raise ValueError('底层缓存版本不匹配')
            cached = tuple(bundle.get_tensor(k) for k in ('lower', 'mask', 'pooled'))
        index = {r: i for i, r in enumerate(training())}
        kept = [index[r] for r in train if r in index]
        new = [r for r in train if r not in index]
        train = [r for r in train if r in index] + new
        train_data = merge(tuple(t[kept] for t in cached), encode(name, tokenizer, net, new))
        del cached
    else:
        train_data = encode(name, tokenizer, net, train)
    dev_data = encode(name, tokenizer, net, dev)
    cal_data = encode(name, tokenizer, net, calibration)
    # 验证缓存重放与完整编码器一致，保证掩码、位置及层边界正确。
    model.eval()
    with torch.no_grad():
        check = representation(model, *dev_data[:2], torch.arange(min(8, len(dev))))
        torch.testing.assert_close(check, dev_data[2][:len(check)], rtol=2e-4, atol=2e-5)
    initial = next(model.layers.parameters()).detach().clone()
    summary = dict(name=name, seed=SEED, torch=torch.__version__, transformers=transformers_version,
                   train=fingerprint(train), dev=fingerprint(dev), calibration=fingerprint(calibration),
                   counts=[len(train), len(dev), len(calibration)], layers=[10, 11],
                   encoder_parameters=sum(p.numel() for p in model.layers.parameters()))
    for kind in ['probe', 'tuned']:
        summary[kind] = fit(name, model, train, dev, train_data, dev_data, folder, kind == 'probe')
        cal_logits = logits(model, cal_data, kind == 'tuned')
        save(folder / (kind + '-cal.json'), cal_logits.tolist())
    delta = float((initial - next(model.layers.parameters()).detach()).abs().max())
    if not delta > 0:
        raise ValueError('编码器参数未更新')
    summary['encoder_delta'] = delta
    save(folder / 'training.json', summary)


def predict(name, tokenizer, net, model, folder, inputs):
    ids, rows = blind(inputs)
    info = json.loads((folder / 'training.json').read_text())
    data = encode(name, tokenizer, net, rows)
    for kind in ['probe', 'tuned']:
        path = folder / (kind + '.safetensors')
        if info[kind]['sha256'] != digest(path):
            raise ValueError('分类模型摘要不匹配')
        restore(model, path, kind == 'tuned')
        raw = logits(model, data, kind == 'tuned')
        save(folder / (kind + '-blind.json'), dict(zip(ids, raw.tolist(), strict=True)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['prepare', 'train', 'predict'])
    parser.add_argument('name', choices=MODELS)
    parser.add_argument('root', type=external)
    parser.add_argument('--inputs')
    parser.add_argument('--threads', type=int, default=5)
    args = parser.parse_args()
    torch.manual_seed(SEED)
    torch.set_num_threads(args.threads)
    folder = args.root / args.name
    folder.mkdir(exist_ok=True, parents=True)
    tokenizer, net = load(args.root / 'models', args.name)
    if args.action == 'prepare':
        prepare(args.name, tokenizer, net, folder)
    elif args.action == 'train':
        if (folder / 'training.json').exists():
            raise FileExistsError('请为新实验使用独立目录')
        fit_all(args.name, tokenizer, net, Top(net), folder)
    else:
        predict(args.name, tokenizer, net, Top(net), folder, args.inputs)


if __name__ == '__main__':
    main()
