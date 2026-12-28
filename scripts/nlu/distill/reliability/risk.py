"""十二层学生的附加检查。只改变是否建议，不改变分类标签或原始分数。"""
import math
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1]))
import train as lexical


def evidence(text, raw, weights):
    label, peak, gap, _ = raw
    p = lexical.predict(lexical.encode(text, weights))
    other = max(v for i, v in enumerate(p) if i != label)
    action = sum(p[5:])
    # 对数胜算截断，防止一个极端分数压过其他证据。
    odds = math.log((peak + 1e-5) / (1.00001 - peak))
    values = [min(5., max(-5., odds)), gap, p[label] - other,
              action if label >= 5 else 1. - action]
    return values, action


def fit(examples, records, weights):
    import torch
    from torch.nn import functional as F
    inputs = torch.tensor([evidence(r.text, raw, weights)[0]
                           for r, raw in zip(examples, records, strict=True)], dtype=torch.float64)
    target = torch.tensor([float(r.label == raw[0]) for r, raw in zip(examples, records, strict=True)],
                          dtype=torch.float64)
    if len(inputs) < 100 or target.min() == target.max():
        raise ValueError('可靠性拟合需要充分的正确和错误样本')
    mean = inputs.mean(0)
    std = inputs.std(0).clamp_min(.05)
    x = (inputs - mean) / std
    params = torch.zeros(5, dtype=torch.float64, requires_grad=True)
    opt = torch.optim.Adam([params], lr=.04)
    for _ in range(400):
        opt.zero_grad()
        z = x @ params[1:] + params[0]
        loss = F.binary_cross_entropy_with_logits(z, target) + .003 * params[1:].square().sum()
        loss.backward()
        opt.step()
        with torch.no_grad():
            # 约束方向，不能靠降低预测置信度来增加接纳率。
            params[1:].clamp_(min=0)
    coeff = params[1:] / std
    return dict(coeff=coeff.tolist(), bias=float((params[0] - mean @ coeff).detach()))


def confidence(text, raw, weights, logistic):
    inputs, action = evidence(text, raw, weights)
    value = logistic['bias'] + sum(x * c for x, c in zip(inputs, logistic['coeff'], strict=True))
    p = 1 / (1 + math.exp(-max(-40., min(40., value))))
    # 对执行意图需额外得到独立的词面支持。强烈相反的动作判断也不提供非执行建议。
    safe = raw[3] and (action >= .65 if raw[0] >= 5 else action <= .70)
    return p, safe


def calibrate(items, records, weights, logistic):
    candidates = [(x, raw, *confidence(x.text, raw, weights, logistic))
                  for x, raw in zip(items, records, strict=True)]
    rules = {}
    for lang in ('zh', 'en', 'mixed'):
        rules[lang] = []
        for action in (False, True):
            chosen = dict(limit=1., n=0, wrong=0)
            for threshold in ([.985, .99, .995, .997, .999] if action else [.94, .95, .97, .98, .99, .995]):
                subset = [(x.label, raw[0]) for x, raw, score, safe in candidates
                          if safe and score >= threshold and x.lang == lang and (raw[0] >= 5) == action]
                errors = sum(y != pred for y, pred in subset)
                danger = sum(y < 5 <= pred for y, pred in subset)
                if len(subset) >= 16 and not danger and errors <= .015 * len(subset):
                    chosen = dict(limit=threshold, n=len(subset), wrong=errors)
                    break
            rules[lang].append(chosen)
    return rules


def check(text, language, raw, weights, policy):
    score, safe = confidence(text, raw, weights, policy['logistic'])
    threshold = policy['rules'][language][int(raw[0] >= 5)]['limit']
    return score, bool(safe and threshold < 1. and score >= threshold)
