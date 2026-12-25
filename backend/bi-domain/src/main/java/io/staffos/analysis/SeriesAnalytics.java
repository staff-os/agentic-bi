package io.staffos.analysis;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 仅计算已授权的连续数值序列，不访问数据源或执行外部脚本。 */
public final class SeriesAnalytics {
    /** 稳健偏差达到该值时视为异常。 */
    private static final double CUTOFF = 3.5;

    private SeriesAnalytics() {}

    public record Estimate(double value, double low, double high) {}

    public record Anomaly(int index, double actual, double baseline, double score) {}

    /**
     * 序列最后一点与历史基准的比较。
     *
     * @param actual 最后一点的数值
     * @param baseline 历史基准
     * @param low 正常区间下界
     * @param high 正常区间上界
     * @param score 稳健偏差，正值高于基准
     */
    public record Latest(double actual, double baseline, double low, double high, double score) {
        public boolean anomalous() {
            return Math.abs(score) >= CUTOFF;
        }
    }

    private record Reference(double baseline, double scale) {
        double score(double value) {
            return (value - baseline) / scale;
        }
    }

    public record MeanTest(
            double before,
            double after,
            double difference,
            double pValue,
            boolean exact,
            int trials,
            int split) {}

    public record Analytics(
            String method,
            double mae,
            Map<String, Double> candidates,
            int holdout,
            List<Estimate> forecast,
            List<Anomaly> anomalies,
            MeanTest test) {}

    public static Analytics analyze(List<Double> values, int horizon, int season) {
        if (horizon < 1 || horizon > 12) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "时序分析参数超出范围");
        }
        double[] series = checked(values, season);
        int n = series.length;
        int holdout = Math.min(24, Math.max(3, n / 4));
        Map<String, Double> errors = new LinkedHashMap<>();
        String best = "last";
        double mae = Double.POSITIVE_INFINITY;
        double radius = 0;
        // 每个回测点只使用该点之前的观测值。平局优先选择更简单的模型。
        for (String method : List.of("last", "linear", "seasonal")) {
            if ("seasonal".equals(method) && n - holdout < 2 * season) {
                continue;
            }
            double[] sample = new double[holdout];
            for (int i = 0; i < holdout; i++) {
                int end = n - holdout + i;
                sample[i] = Math.abs(series[end] - predict(series, end, method, season, 0));
            }
            double error = mean(sample);
            errors.put(method, error);
            if (error < mae) {
                best = method;
                mae = error;
                Arrays.sort(sample);
                radius = sample[(int) Math.ceil(0.9 * holdout) - 1];
            }
        }
        List<Estimate> forecast = new ArrayList<>();
        for (int i = 0; i < horizon; i++) {
            double value = predict(series, n, best, season, i);
            double span = radius * Math.sqrt(i + 1);
            forecast.add(new Estimate(value, value - span, value + span));
        }
        return new Analytics(
                best,
                mae,
                Map.copyOf(errors),
                holdout,
                List.copyOf(forecast),
                detect(series, season),
                PermutationTest.compare(series));
    }

    /** 只判断最后一点是否异常，口径与 {@link #analyze} 的异常点一致，并给出正常区间。 */
    public static Latest latest(List<Double> values, int season) {
        double[] series = checked(values, season);
        int last = series.length - 1;
        Reference r = reference(series, last, season);
        double span = CUTOFF * r.scale();
        return new Latest(
                series[last],
                r.baseline(),
                r.baseline() - span,
                r.baseline() + span,
                r.score(series[last]));
    }

    private static double[] checked(List<Double> values, int season) {
        if (values.size() < 8 || values.size() > 180 || season < 2 || season > 52) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "时序分析参数超出范围");
        }
        double[] series = new double[values.size()];
        for (int i = 0; i < series.length; i++) {
            Double x = values.get(i);
            if (x == null || !Double.isFinite(x) || Math.abs(x) > 1e30) {
                throw new BiException(ErrorCode.INVALID_REQUEST, "序列包含缺失或无效数值");
            }
            series[i] = x;
        }
        return series;
    }

    private static double predict(double[] x, int end, String method, int season, int step) {
        if ("last".equals(method)) {
            return x[end - 1];
        }
        if ("seasonal".equals(method)) {
            return x[end - season + step % season];
        }
        double center = (end - 1) / 2.0;
        double avg = Arrays.stream(x, 0, end).sum() / end;
        double[] products = new double[end];
        for (int i = 0; i < end; i++) {
            products[i] = (i - center) * (x[i] - avg);
        }
        double slope = Arrays.stream(products).sum() / (end * (end * end - 1) / 12.0);
        return avg + slope * (end + step - center);
    }

    private static List<Anomaly> detect(double[] x, int season) {
        List<Anomaly> found = new ArrayList<>();
        int warmup = x.length >= 2 * season + 5 ? 2 * season : 5;
        for (int i = warmup; i < x.length; i++) {
            Reference r = reference(x, i, season);
            double score = r.score(x[i]);
            if (Math.abs(score) >= CUTOFF) {
                found.add(new Anomaly(i, x[i], r.baseline(), score));
            }
        }
        return List.copyOf(found);
    }

    /** 第 i 点的历史基准和稳健尺度，只使用该点之前的观测值。 */
    private static Reference reference(double[] x, int i, int season) {
        double[] prior = Arrays.copyOfRange(x, Math.max(0, i - 14), i);
        double baseline = median(prior);
        double[] deviations = distances(prior, baseline);
        // 季节性残差更稳定时，以同期值加历史偏移作为基准。
        if (i >= 2 * season) {
            int start = Math.max(season, i - 28);
            double[] residuals = new double[i - start];
            for (int j = start; j < i; j++) {
                residuals[j - start] = x[j] - x[j - season];
            }
            double shift = median(residuals);
            double[] differences = distances(residuals, shift);
            if (mean(differences) < mean(deviations)) {
                baseline = x[i - season] + shift;
                deviations = differences;
            }
        }
        double scale =
                Math.max(1.4826 * median(deviations), Math.max(Math.abs(baseline) * 1e-9, 1e-12));
        return new Reference(baseline, scale);
    }

    private static double mean(double[] x) {
        return Arrays.stream(x).sum() / x.length;
    }

    private static double[] distances(double[] x, double center) {
        return Arrays.stream(x).map(v -> Math.abs(v - center)).toArray();
    }

    private static double median(double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        int n = sorted.length;
        return (sorted[(n - 1) / 2] + sorted[n / 2]) / 2.0;
    }
}
