"""融合与保守接纳分离。拒判不得修改分类结果或成为执行授权。"""
import torch

NAMES = ('original', 'retain', 'broaden')
MIXES = [(1/3, 1/3, 1/3), (.2, .4, .4), (.1, .45, .45), (.4, .3, .3),
         (.2, .55, .25), (.2, .25, .55), (0., .5, .5), (.5, .25, .25)]
LANGS = ('zh', 'en', 'mixed')


def mix(views, weights):
    return sum(views[k] * v for k, v in zip(NAMES, weights, strict=True))


def guard(views, features, prob):
    top = prob.argmax(1)
    hits = torch.stack([v.argmax(1) == top for v in views.values()]).sum(0)
    # 两个模型始终交付原始的 768 维表示、8 类分数和 2 类动作分数。
    # 只在此处转换概率，避免校准与推理分别做二次归一化。
    if set(features) != set(NAMES[1:]) or any(v.shape != (len(top), 778) for v in features.values()):
        raise ValueError('缺少原始动作分数')
    action = torch.stack([v[:, 776:].softmax(1)[:, 1] for v in features.values()])
    # 请求数据动作的误判代价较高。两路动作头均须支持，且三路八分类结论相同。
    return torch.where(top >= 5, (hits == 3) & (action.min(0).values >= .90),
                       (hits >= 2) & (action.max(0).values <= .35))


def select(views, labels, langs):
    from policy import evaluate
    rows = []
    for weights in MIXES:
        prob = mix(views, weights)
        pred = prob.argmax(1)
        scores = evaluate(labels, langs, prob)
        wrong = (pred != labels) & (prob.max(1).values >= .90)
        risky = (pred >= 5) & (labels < 5)
        # 同一全局权重，优先保护中文和最弱语言，再考虑高分错误和业务动作误判。
        value = (.45 * min(scores) + .30 * scores[0] + .25 * sum(scores) / 3
                 - (int(wrong.sum()) + 2 * int(risky.sum())) / len(labels))
        rows.append(dict(weights=weights, f1=scores, high_errors=int(wrong.sum()),
                         action_errors=int(risky.sum()), value=value))
    best = max(rows, key=lambda x: x['value'])
    return {'best': best, 'candidates': rows}


def calibrate(prob, y, lang, permitted):
    # 按语言单独控制动作与非动作。非动作不因为某条数据动作错判而整组失效。
    top = prob.topk(2, dim=1)
    pred = top.indices[:, 0]
    high, gap = top.values[:, 0], top.values[:, 0] - top.values[:, 1]
    result = []
    for j, name in enumerate(LANGS):
        for action in (False, True):
            mask = (lang == j) & ((pred >= 5) == action) & permitted
            best = dict(lang=name, action=action, n=0, wrong=0, peak=1., gap=1.)
            for p in (.5, .6, .7, .8, .85, .9, .925, .95, .975, .99):
                for margin in (.1, .25, .4, .6, .8, .9):
                    keep = mask & (high > p) & (gap > margin)
                    n = int(keep.sum())
                    errors = int((keep & (pred != y)).sum())
                    danger = int((keep & (y < 5) & (pred >= 5)).sum())
                    if n >= 16 and n > best['n'] and not danger and errors / n <= .02:
                        best.update(n=n, wrong=errors, peak=p, gap=margin)
            result.append(best)
    return result


def accept(prob, languages, thresholds, permitted):
    top = prob.topk(2, dim=1)
    label, peak = top.indices[:, 0], top.values[:, 0]
    gap = peak - top.values[:, 1]
    keep = torch.zeros_like(permitted)
    for rule in thresholds:
        keep |= ((languages == LANGS.index(rule['lang'])) & ((label >= 5) == rule['action'])
                 & (peak > rule['peak']) & (gap > rule['gap']))
    return keep & permitted
