"""只用开发与校准材料确定发布候选，拒判不改变八类首选。"""
import torch

LANGS = ('zh', 'en', 'mixed')
# 单个编码器前向，两个八分类头和一个动作头；不使用教师参与学生在线投票。
BLENDS = (0., .25, .50, .75, 1.)


def probabilities(neural, kernel, config):
    a = (neural / config['head_temperature']).softmax(1)
    b = (kernel / config['kernel_temperature']).softmax(1)
    return a, b, config['weight'] * a + (1 - config['weight']) * b


def select(neural, kernel, y, lang, old):
    from policy import evaluate, temperature
    config = {'head_temperature': temperature(neural, y),
              'kernel_temperature': temperature(kernel, y)}
    options = []
    for w in BLENDS:
        config['weight'] = w
        a, b, prob = probabilities(neural, kernel, config)
        pred = prob.argmax(1)
        scores = evaluate(y, lang, prob)
        wrong = pred != y
        regress = wrong & (old == y)
        high = wrong & (prob.max(1).values >= .90)
        risk = (pred >= 5) & (y < 5)
        # 新题泛化、旧模型正确题保持和误触发风险一起决定选型，三个语言用同一配比。
        value = (.45 * min(scores) + .25 * scores[0] + .30 * sum(scores) / 3
                 - (regress.sum() + high.sum() + 2 * risk.sum()).item() / len(y))
        options.append(dict(weight=w, f1=scores, value=value, old_correct_lost=int(regress.sum()),
                            high_wrong=int(high.sum()), action_risk=int(risk.sum())))
    chosen = max(options, key=lambda item: item['value'])
    config.update(weight=chosen['weight'], value=chosen['value'], dev=options)
    return config


def veto(linear, kernel, action_logits, prob):
    if action_logits.shape != (len(prob), 2) or not torch.isfinite(action_logits).all():
        raise ValueError('动作头必须提供有限的两列原始分数')
    action = action_logits.softmax(1)[:, 1]
    label = prob.argmax(1)
    same = (linear.argmax(1) == label) & (kernel.argmax(1) == label)
    # 动作执行风险高，要求两路头一致。两者共享表示，不能以一致作为授权。
    return torch.where(label >= 5, same & (action >= .95), (action <= .25))


def fit_gate(neural, kernel, action, config, y, lang):
    from decision import calibrate
    a, b, prob = probabilities(neural, kernel, config)
    return calibrate(prob, y, lang, veto(a, b, action, prob))


def decide(neural, kernel, action, config, lang):
    from decision import accept
    a, b, prob = probabilities(neural, kernel, config)
    return prob, accept(prob, lang, config['limits'], veto(a, b, action, prob))
