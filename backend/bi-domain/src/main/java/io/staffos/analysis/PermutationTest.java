package io.staffos.analysis;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.util.Arrays;
import org.apache.commons.math3.random.MersenneTwister;

/** 双侧均值置换检验，前段长度向下取整。 */
final class PermutationTest {
    private static final int SIMULATIONS = 4095;

    private PermutationTest() {}

    static SeriesAnalytics.MeanTest compare(double[] values) {
        int n = values.length;
        int k = n / 2;
        double total = sum(values, n);
        double before = sum(values, k) / k;
        double after = sum(Arrays.copyOfRange(values, k, n), n - k) / (n - k);
        double threshold = Math.abs(after - before);
        int count = combinations(n, k);
        boolean exact = count <= 5000;
        int trials = exact ? count : SIMULATIONS;
        int hits = 0;
        int[] indices = new int[k];
        for (int i = 0; i < k; i++) {
            indices[i] = i;
        }
        double[] pool = new double[n];
        double[] sample = new double[k];
        var generator = new MersenneTwister(new int[] {20261221});
        for (int trial = 0; trial < trials; trial++) {
            if ((trial & 255) == 0 && Thread.currentThread().isInterrupted()) {
                throw new BiException(ErrorCode.QUERY_TIMEOUT, "时序检验已中断");
            }
            if (exact) {
                for (int i = 0; i < k; i++) {
                    sample[i] = values[indices[i]];
                }
                advance(indices, n);
            } else {
                System.arraycopy(values, 0, pool, 0, n);
                for (int i = 0; i < k; i++) {
                    int index = choose(generator, n - i);
                    sample[i] = pool[index];
                    pool[index] = pool[n - i - 1];
                }
            }
            double part = sum(sample, k);
            double diff = Math.abs(part / k - (total - part) / (n - k));
            if (diff >= threshold
                    || Math.abs(diff - threshold) <= 1e-10 * Math.max(diff, threshold)) {
                hits++;
            }
        }
        if (!exact) {
            trials++;
            hits++;
        }
        return new SeriesAnalytics.MeanTest(
                before, after, after - before, (double) hits / trials, exact, trials, k);
    }

    // 组合数超过完全枚举阈值即可停止，避免大样本溢出。
    private static int combinations(int n, int k) {
        int result = 1;
        for (int i = 1; i <= k; i++) {
            result = result * (n - i + 1) / i;
            if (result > 5000) {
                break;
            }
        }
        return result;
    }

    private static void advance(int[] indexes, int n) {
        for (int i = indexes.length - 1; i >= 0; i--) {
            if (indexes[i] < n - indexes.length + i) {
                indexes[i]++;
                for (int j = i + 1; j < indexes.length; j++) {
                    indexes[j] = indexes[j - 1] + 1;
                }
                return;
            }
        }
    }

    // 沿用旧版固定种子和高位拒绝抽样，使同一组观测的模拟结果可复现。
    private static int choose(MersenneTwister generator, int bound) {
        int shift = Integer.numberOfLeadingZeros(bound);
        int value;
        do {
            value = generator.nextInt() >>> shift;
        } while (value >= bound);
        return value;
    }

    // 保存逐次相加的舍入误差，避免临界值附近相同样本出现不同检验结果。
    private static double sum(double[] values, int length) {
        double sum = 0;
        double compensation = 0;
        for (int i = 0; i < length; i++) {
            double x = values[i];
            double next = sum + x;
            compensation += Math.abs(sum) >= Math.abs(x) ? (sum - next) + x : (x - next) + sum;
            sum = next;
        }
        return sum + compensation;
    }
}
