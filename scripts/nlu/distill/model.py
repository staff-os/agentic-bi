"""在 CPU 复核开发集，选择单个学生。线上候选一次前向产生意图、动作及核分类特征。"""
import gc
from safetensors.torch import load_file
import torch

from pack import HERE, corpus, read, digest
from ms_encoder import tokenize, tensors, LABELS
from ms_compare import fit, normalize, gram
from transfer_model import classify, files
from student import STUDENTS, student, evaluate
from screen import decide, select, fit_gate, LANGS


def identity(root, teacher, prior, snapshot):
    exp = [root / f for f in ('manifest.json', 'counts.json', 'tokens.json', 'teacher.json', 'dev-reference.json',
                               'soft.safetensors', 'support.safetensors')]
    for name in STUDENTS:
        exp.extend(root / name / k for k in ['run.json', 'delta.safetensors', 'cache.safetensors'])
        exp.append(root / 'kernels' / (name + '.safetensors'))
    return {'experiment': {k.relative_to(root).as_posix(): digest(k) for k in exp},
            'sources': {k.name: digest(k) for k in HERE.iterdir()
                        if k.suffix in ('.py', '.txt', '.tsv')},
            'frozen_teacher': digest(teacher / 'lock.json'),
            'upstream': files(teacher, prior, snapshot)}


def check_training(root, teacher, prior, lib):
    data, dev, cal = corpus(lib)
    packed = read(root / 'tokens.json')
    rows = [r for r, _ in data] + dev
    manifest = read(root / 'manifest.json')
    truth = read(teacher / 'lock.json')['spec']
    if (packed['n'] != len(data) or packed['labels'] != LABELS
            or packed['ids'] != tokenize(prior, 'base', [x.text for x in rows])['ids']
            or packed['y'] != [r.label for r in rows] or packed['source'] != [x for r, x in data]
            or packed['lang'] != [LANGS.index(r.lang) for r in rows]
            or packed['teacher']['weights'] != truth['selection']['best']['weights']
            or packed['teacher']['temperature'] != truth['temperatures']):
        raise ValueError('教师、分区、样本或输入顺序不符')
    for key, path in [('student.py', HERE / 'student.py'), ('distill_gpu.py', HERE / 'distill_gpu.py'),
                      ('tokens.json', root / 'tokens.json'), ('support.safetensors', root / 'support.safetensors')]:
        if digest(path) != manifest[key]:
            raise ValueError('训练清单不符')
    t = read(root / 'teacher.json')
    soft = load_file(str(root / 'soft.safetensors'))['teacher']
    if (t['tokens'] != manifest['tokens.json'] or t['soft'] != digest(root / 'soft.safetensors')
            or soft.shape != (len(data), 8) or not torch.isfinite(soft).all()
            or (soft < 0).any() or not torch.allclose(soft.sum(1), torch.ones(len(soft)), atol=1e-5)):
        raise ValueError('教师监督不完整')
    for name in STUDENTS:
        run = read(root / name / 'run.json')
        if (run['tokens'] != t['tokens'] or run['model'] != name or not run['delta'] > 0
                or run['teacher'] != (None if name == 'direct9' else t['soft'])):
            raise ValueError('学生对照或监督来源不匹配')
        for k, h in run['files'].items():
            if digest(root / name / k) != h:
                raise ValueError('参数传输不完整')
    return data, dev, cal


def restore(root, prior, name):
    net = student(prior, name, 'cpu')
    net.load_delta(load_file(str(root / name / 'delta.safetensors')))
    return net.eval()


def support(root, name):
    head = load_file(str(root / 'kernels' / (name + '.safetensors')))
    samples = load_file(str(root / name / 'cache.safetensors'))['x'][:len(head['alpha']), :768]
    return normalize(samples, head['center']), head['center'], head['alpha']


def classify_student(features, lang, config, kernel):
    train, center, alpha = kernel
    raw = gram(normalize(features[:, :768], center), train) @ alpha * 10
    return decide(features[:, 768:776], raw, features[:, 776:], config, lang)


def reference(root, teacher, prior, snapshot, lib):
    from candidate import targets
    from corpus import fingerprint
    from transfer_model import cpu_features
    if files(teacher, prior, snapshot) != read(teacher / 'lock.json')['identity']:
        raise ValueError('教师资产已变更')
    _, dev, _ = corpus(lib)
    x = cpu_features(teacher, prior, dev)
    decision = classify(teacher, prior, x, targets(dev)[1], read(teacher / 'lock.json')['spec'])
    lib.save(root / 'dev-reference.json',
             dict(teacher=digest(teacher / 'lock.json'), development=fingerprint(dev),
                  predicted=[entry[0] for entry in decision['guarded']]))


def lock(root, teacher, prior, snapshot, lib):
    from corpus import fingerprint
    from candidate import targets
    data, dev, cal = check_training(root, teacher, prior, lib)
    n, d = len(data), len(dev)
    y = torch.tensor([r.label for r, _ in data])
    dev_y, dev_lang = targets(dev)
    cal_y, cal_lang = targets(cal)
    # 只在开发问法上做教师对照，未读历史预测和金标。
    evidence = read(root / 'dev-reference.json')
    if evidence['teacher'] != digest(teacher / 'lock.json') or evidence['development'] != fingerprint(dev):
        raise ValueError('开发集或教师版本变化')
    baseline = torch.tensor(evidence['predicted'])
    result = {}
    (root / 'kernels').mkdir()
    parts = tensors(tokenize(prior, 'base', [x.text for x in dev + cal]), 'cpu')
    for name in STUDENTS:
        net = restore(root, prior, name)
        x = evaluate(net, parts)
        del net
        gc.collect()
        cache = load_file(str(root / name / 'cache.safetensors'))['x']
        if cache.shape != (n + d, 778) or not torch.isfinite(cache).all():
            raise ValueError('训练输出有缺失或非有限值')
        similarity = torch.nn.functional.cosine_similarity(x[:d, :768], cache[n:, :768])
        same = int((x[:d, 768:776].argmax(1) == cache[n:, 768:776].argmax(1)).sum())
        if same != d or float(similarity.min()) < .999:
            raise ValueError(f'开发表示重放不一致 {name} {same}/{d}')
        a, b = fit(root / 'kernels' / (name + '.safetensors'), cache[:n, :768], y,
                   x[:d, :768], x[d:, :768])
        config = select(x[:d, 768:776], a, dev_y, dev_lang, baseline)
        config['limits'] = fit_gate(x[d:, 768:776], b, x[d:, 776:], config, cal_y, cal_lang)
        config['parity'] = dict(same=same, min_cos=float(similarity.min()))
        result[name] = config
        print(name, config['value'], config['weight'], config['parity'], flush=True)
    # 只在两个蒸馏模型间选择。极小差异优先减少三层计算；无蒸馏分支只用于归因。
    selected = ('distill9' if result['distill9']['value'] + .005 >= result['distill12']['value']
                else 'distill12')
    lib.save(root / 'locked.json', dict(chosen=selected, candidates=result, labels=LABELS,
                                        identity=identity(root, teacher, prior, snapshot)))
    print('开发集选定', selected, flush=True)
