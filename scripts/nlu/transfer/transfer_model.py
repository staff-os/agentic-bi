"""固定 E5-base 旧候选，比较连续训练和扩展可训练层数，独立校准接纳边界。"""
from safetensors.torch import load_file
import torch

from transfer_data import HERE, PROTECTED, partitions
from decision import NAMES, accept, calibrate, guard, mix, select
from ms_compare import fit, gram, normalize, read
from ms_encoder import encode, tensors, tokenize, digest
from train_gpu import outputs, TEACHER


def previous(prior):
    manifest = read(prior / 'locked.json')
    for path in ['run-base/top.safetensors', 'heads/tuned.safetensors',
                 'run-base/features.safetensors']:
        if digest(prior / path) != manifest['identity']['files'][path]:
            raise ValueError('基线文件变化')
    spec = manifest['spec']['tuned']
    if digest(prior / 'run-base/top.safetensors') != TEACHER:
        raise ValueError('增量权重版本不匹配')
    head = load_file(str(prior / 'heads/tuned.safetensors'))
    full = load_file(str(prior / 'run-base/features.safetensors'))['tuned'][:PROTECTED]
    if head['alpha'].shape != (PROTECTED, 8):
        raise ValueError('基线训练矩阵形状异常')
    return spec, full, head


def verify_inputs(root, prior, lib):
    data, dev, cal = partitions(lib)
    pack = read(root / 'tokens.json')
    combined = [r for r, _ in data] + dev
    if (pack['n'] != len(data) or pack['ids'] != tokenize(prior, 'base', [r.text for r in combined])['ids']
            or pack['y'] != [r.label for r in combined] or pack['source'] != [k for _, k in data]
            or pack['lang'] != [lib.LANGS.index(r.lang) for r in combined]):
        raise ValueError('训练输入与快照不符')
    for mode in NAMES[1:]:
        run = read(root / mode / 'train.json')
        if run['sha256'] != digest(root / 'tokens.json') or run['mode'] != mode or not run['delta'] > 0:
            raise ValueError('训练版本或更新记录错误')
        for path, h in run['files'].items():
            if digest(root / mode / path) != h:
                raise ValueError('传输文件校验失败')
    return data, dev, cal


def files(root, prior, snapshot):
    required = [root / 'tokens.json', root / 'counts.json', *root.glob('heads/*.safetensors')]
    for mode in NAMES[1:]:
        required.extend(root.joinpath(mode).glob('*.safetensors'))
        required.append(root / mode / 'train.json')
    sources = [*HERE.glob('*.py'), *HERE.glob('*.tsv'), HERE / 'contrast.txt',
               *[HERE.parent / 'modelscope' / (x + '.py') for x in ('ms_compare', 'ms_encoder', 'ms_materials')]]
    upstream = [prior / 'locked.json', prior / 'run-base/top.safetensors', prior / 'heads/tuned.safetensors',
                prior / 'run-base/features.safetensors', *[p for p in (prior / 'multilingual-e5-base').iterdir()
                                                           if p.is_file()]]
    return {name: {p.relative_to(base).as_posix(): digest(p) for p in paths}
            for name, base, paths in [('experiment', root, required), ('scripts', HERE.parent, sources),
                                      ('prior', prior, upstream), ('snapshot', snapshot,
                                       [p for p in (snapshot / 'scripts/nlu').rglob('*')
                                        if p.suffix in ('.py', '.tsv', '.txt')])]}


def cpu_features(root, prior, rows):
    import gc
    tokens = tensors(tokenize(prior, 'base', [r.text for r in rows]), 'cpu')
    # 原模型与连续训练版架构相同，载入同一个底座后再替换参数。
    from ms_encoder import Encoder
    net = Encoder(prior, 'base')
    net.load_delta(load_file(str(prior / 'run-base/top.safetensors')))
    result = {'original': encode(net, tokens)}
    del net
    for mode in NAMES[1:]:
        gc.collect()
        net = Encoder(prior, 'base')
        if mode == 'broaden':
            net.net.encoder.layer[-6:].requires_grad_(True)
        net.action = torch.nn.Sequential(torch.nn.LayerNorm(768), torch.nn.Dropout(.12), torch.nn.Linear(768, 2))
        net.load_delta(load_file(str(root / mode / 'delta.safetensors')))
        result[mode] = outputs(net, tokens)
        del net
    return result


def raw_scores(x, trained, head):
    center = head['center']
    return (gram(normalize(x, center), normalize(trained, center)) @ head['alpha']) * 10


def lock(root, prior, snapshot, lib):
    from policy import temperature, accepted
    from candidate import targets
    data, dev, cal = verify_inputs(root, prior, lib)
    n = len(data)
    old, original, head = previous(prior)
    features = cpu_features(root, prior, dev + cal)
    dev_y, dev_lang = targets(dev)
    cal_y, cal_lang = targets(cal)
    dev_views, cal_views, support = {}, {}, {}
    spec = {'temperatures': {'original': old['temp']}, 'parity': {}}
    raw = raw_scores(features['original'], original, head)
    all_probs = (raw / old['temp']).softmax(1)
    dev_views['original'], cal_views['original'] = all_probs.split([len(dev), len(cal)])
    # 新候选训练矩阵只取前 n 行，显式排除后面的开发样本。
    (root / 'heads').mkdir()
    for mode in NAMES[1:]:
        cached = load_file(str(root / mode / 'cache.safetensors'))['x']
        local = features[mode]
        if len(cached) != n + len(dev) or not torch.isfinite(cached).all():
            raise ValueError('训练缓存异常')
        parity = torch.nn.functional.cosine_similarity(local[:len(dev), :768], cached[n:, :768])
        same = (local[:len(dev), 768:776].argmax(1) == cached[n:, 768:776].argmax(1)).sum()
        if float(parity.min()) < .999 or int(same) != len(dev):
            raise ValueError('跨设备开发集核对不一致')
        spec['parity'][mode] = dict(same=int(same), min_cos=float(parity.min()))
        a, b = fit(root / 'heads' / (mode + '.safetensors'), cached[:n, :768],
                   torch.tensor([x.label for x, _ in data]), local[:len(dev), :768], local[len(dev):, :768])
        t = temperature(a, dev_y)
        spec['temperatures'][mode] = t
        dev_views[mode], cal_views[mode] = (a / t).softmax(1), (b / t).softmax(1)
        support[mode] = local[len(dev):]
    choice = select(dev_views, dev_y, dev_lang)
    spec['selection'] = choice
    combined = mix(cal_views, choice['best']['weights'])
    spec['old_limits'] = old['limits']
    spec['limits'] = {}
    spec['calibration'] = {}
    for mode, probs in {**cal_views, 'combined': combined, 'guarded': combined}.items():
        if mode == 'original':
            keep = accepted(probs, cal_lang, old['limits'], torch.ones_like(cal_y, dtype=torch.bool))
        else:
            mask = guard(cal_views, support, probs) if mode == 'guarded' else torch.ones_like(cal_y, dtype=torch.bool)
            limits = calibrate(probs, cal_y, cal_lang, mask)
            spec['limits'][mode] = limits
            keep = accept(probs, cal_lang, limits, mask)
        spec['calibration'][mode] = dict(accepted=int(keep.sum()), wrong=int((keep & (probs.argmax(1) != cal_y)).sum()))
    lib.save(root / 'lock.json', dict(primary='guarded', spec=spec, identity=files(root, prior, snapshot)))
    print(choice['best'], spec['calibration'], spec['parity'], flush=True)


def classify(root, prior, features, languages, spec):
    from policy import accepted
    from evaluate import record
    old, original, head = previous(prior)
    views, support = {}, {}
    views['original'] = (raw_scores(features['original'], original, head) / old['temp']).softmax(1)
    for mode in NAMES[1:]:
        trained = load_file(str(root / mode / 'cache.safetensors'))['x']
        kernel = load_file(str(root / 'heads' / (mode + '.safetensors')))
        z = raw_scores(features[mode][:, :768], trained[:len(kernel['alpha']), :768], kernel)
        views[mode] = (z / spec['temperatures'][mode]).softmax(1)
        support[mode] = features[mode]
    merged = mix(views, spec['selection']['best']['weights'])
    all_rows = torch.ones_like(languages, dtype=torch.bool)
    results = {'original': record(views['original'], accepted(views['original'], languages, old['limits'], all_rows))}
    for key in ('retain', 'broaden', 'combined', 'guarded'):
        prob = views.get(key, merged)
        mask = guard(views, support, prob) if key == 'guarded' else all_rows
        results[key] = record(prob, accept(prob, languages, spec['limits'][key], mask))
    return results
