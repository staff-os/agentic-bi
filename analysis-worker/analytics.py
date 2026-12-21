"""固定算法只接受等间距数值序列。"""
import itertools
import math
import random
import statistics


def predict(values, method, horizon, season):
    if method == "last":
        return [values[-1]] * horizon
    if method == "seasonal":
        return [values[-season + i % season] for i in range(horizon)]
    n = len(values)
    center = (n - 1) / 2
    mean = statistics.fmean(values)
    slope = sum((i - center) * (x - mean) for i, x in enumerate(values)) / (n * (n*n - 1) / 12)
    return [mean + slope * (n + i - center) for i in range(horizon)]


def permutation_test(values):
    # 两段均值差的双侧置换检验，小样本完全枚举，大样本固定随机种子。
    n = len(values)
    k = n // 2
    total = math.fsum(values)
    before = statistics.fmean(values[:k])
    after = statistics.fmean(values[k:])
    threshold = abs(after - before)
    exact = math.comb(n, k) <= 5000
    rng = random.Random(20261221)
    groups = itertools.combinations(values, k) if exact else (rng.sample(values, k) for _ in range(4095))
    hits = trials = 0 if exact else 1
    for sample in groups:
        part = math.fsum(sample)
        difference = abs(part / k - (total - part) / (n - k))
        hits += int(difference >= threshold or math.isclose(difference, threshold, rel_tol=1e-10))
        trials += 1
    return dict(before=before, after=after, difference=after-before, pValue=hits/trials,
                exact=exact, trials=trials, split=k)


def detect(values, season):
    """对重复周期优先比较同相位的历史误差，避免把固定周末高峰当作异常。"""
    anomalies = []
    warmup = 2 * season if len(values) >= 2 * season + 5 else 5
    for i in range(warmup, len(values)):
        prior = values[max(0, i-14):i]
        median = statistics.median(prior)
        deviations = [abs(x-median) for x in prior]
        mad = statistics.median(deviations)
        baseline = median
        if i >= 2 * season:
            residuals = [values[j] - values[j-season] for j in range(max(season, i-28), i)]
            shift = statistics.median(residuals)
            errors = [abs(x-shift) for x in residuals]
            if statistics.fmean(errors) < statistics.fmean(deviations):
                baseline = values[i-season] + shift
                mad = statistics.median(errors)
        scale = max(1.4826*mad, abs(baseline)*1e-9, 1e-12)
        score = (values[i]-baseline)/scale
        if abs(score) >= 3.5:
            anomalies.append(dict(index=i, actual=values[i], baseline=baseline, score=score))
    return anomalies


def analyze(payload):
    if not isinstance(payload, dict) or set(payload) != {"values", "horizon", "season"}:
        raise ValueError("参数无效")
    values, horizon, season = (payload[k] for k in ("values", "horizon", "season"))
    if not isinstance(values, list) or not 8 <= len(values) <= 180:
        raise ValueError("需要 8 至 180 个观测值")
    if type(horizon) is not int or not 1 <= horizon <= 12 or type(season) is not int or not 2 <= season <= 52:
        raise ValueError("参数超出范围")
    if any(type(x) not in (int, float) or abs(x) > 1e30 or not math.isfinite(x) for x in values):
        raise ValueError("需要有限数值")
    n = len(values)
    hold = min(24, max(3, n // 4))
    methods = ["last", "linear"]
    if n - hold >= 2 * season:
        methods.append("seasonal")
    # 逐期向前回测，每个预测只能使用更早的数据。
    errors = {m: [abs(values[i] - predict(values[:i], m, 1, season)[0])
                  for i in range(n-hold, n)] for m in methods}
    mae = {m: statistics.fmean(e) for m, e in errors.items()}
    method = min(mae, key=mae.get)
    radius = sorted(errors[method])[math.ceil(0.9 * hold) - 1]
    future = predict(values, method, horizon, season)
    anomalies = detect(values, season)
    return dict(method=method, mae=mae[method], candidates=mae, holdout=hold,
                forecast=[dict(value=x, low=x-radius*math.sqrt(i), high=x+radius*math.sqrt(i))
                          for i, x in enumerate(future, 1)],
                anomalies=anomalies, test=permutation_test(values))
