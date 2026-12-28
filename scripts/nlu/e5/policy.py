"""分语言的选型与置信度校准。拒判永远不会改写分类标签。"""
import torch
import torch.nn.functional as F

from materials import LABELS, LANGS

# 每次只从预先给定的全局配比中选择，不能看盲题后再挑各语种的赢家。
WEIGHTS = [
    (.50, .00, .25, .25),
    (.40, .20, .20, .20),
    (.25, .25, .25, .25),
    (.20, .00, .40, .40),
    (.60, .20, .10, .10),
    (.00, .40, .30, .30),
]
VIEWS = ('kernel', 'joint', 'plain', 'paired')


def metrics(truth, predicted):
    count = len(LABELS)
    matrix = torch.bincount(truth * count + predicted, minlength=count**2).reshape(count, count)
    support = matrix.sum(1)
    if (support == 0).any():
        raise ValueError('语言组中存在没有样本的意图')
    f1 = 2 * matrix.diag().double() / (support + matrix.sum(0))
    return float(f1.mean()), f1.tolist(), matrix.tolist()


def evaluate(y, languages, scores):
    guesses = scores.argmax(1)
    return [metrics(y[languages == i], guesses[languages == i])[0] for i in range(3)]


def rank(values):
    return min(values), sum(values)


def temperature(logits, y):
    if logits.shape != (len(y), len(LABELS)) or not torch.isfinite(logits).all():
        raise ValueError('缺失或无效的分数')
    return min((.4, .5, .65, .8, 1., 1.2, 1.5, 2., 2.5, 3., 4.),
               key=lambda t: F.cross_entropy(logits / t, y).item())


def combine(views, weights):
    return sum(views[k] * w for k, w in zip(VIEWS, weights, strict=True))


def choose(views, y, languages):
    history = [evaluate(y, languages, combine(views, w)) for w in WEIGHTS]
    best = max(range(len(history)), key=lambda i: rank(history[i]))
    return dict(weights=WEIGHTS[best], dev=history[best], history=history)


def confidence(prob):
    top = prob.topk(2, dim=1).values
    return top[:, 0], top[:, 0] - top[:, 1]


def consensus(views, binary, scores):
    # 动作类需全部视图同意，而且两个独立动作头都支持。其他类别至少三个视图同意。
    top = scores.argmax(1)
    votes = torch.stack([views[k].argmax(1) for k in VIEWS])
    count = votes.eq(top[None, :]).sum(0)
    action = top >= 5
    support = torch.stack([binary[k][:, 1] for k in ('plain', 'paired')])
    safe = torch.where(action, (count == 4) & (support.min(0).values >= .8),
                       (count >= 3) & (support.max(0).values <= .5))
    return safe, count


def calibrate(prob, y, languages, safe):
    # 不接受有校准错误的阈值组合。样本不足就保持拒判，绝不把拒判计为正确。
    high, gap = confidence(prob)
    correct = prob.argmax(1) == y
    limits = {}
    for i, lang in enumerate(LANGS):
        best = (0, 1., 1.)
        for p in (.5, .6, .7, .8, .9, .95, .975, .99, .995):
            for g in (.15, .25, .4, .55, .7, .85, .93):
                keep = safe & (languages == i) & (high > p) & (gap > g)
                n = int(keep.sum())
                if n >= 12 and n > best[0] and bool(correct[keep].all()):
                    best = n, p, g
        limits[lang] = best[1:]
    return limits


def accepted(prob, languages, limits, safe):
    high, gap = confidence(prob)
    value = torch.tensor([limits[k] for k in LANGS], dtype=prob.dtype)[languages]
    return safe & (high > value[:, 0]) & (gap > value[:, 1])
