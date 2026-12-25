package io.staffos.app.intelligence;

/** 二项比例的精确下界（Clopper-Pearson），与盲测脚本 {@code validation.interval} 的单侧算法一致。 */
final class Binomial {
    /** 单侧 95%。 */
    private static final double TAIL = 0.05;

    /** 估算还差多少次时最多算到这里。 */
    private static final int LARGEST = 20_000;

    private Binomial() {}

    /** 观察到 {@code hits} 次正确、共 {@code n} 次时，真实正确率的单侧 95% 下界。 */
    static double lower(int hits, int n) {
        if (hits <= 0 || n <= 0) {
            return 0;
        }
        double low = 0;
        double high = 1;
        for (int i = 0; i < 60; i++) {
            double middle = (low + high) / 2;
            if (atLeast(hits, n, middle) < TAIL) {
                low = middle;
            } else {
                high = middle;
            }
        }
        return low;
    }

    /** 正确率为 {@code floor} 时，不多于 {@code misses} 次错误的概率是否已经小到可以排除。 */
    static boolean reaches(int misses, int n, double floor) {
        return n > misses && atLeast(n - misses, n, floor) <= TAIL;
    }

    /** 之后不再出错的话，总共需要多少次才能证明正确率不低于 {@code floor}。 */
    static int needed(int misses, double floor) {
        int low = misses;
        int high = misses + 1;
        while (high < LARGEST && !reaches(misses, high, floor)) {
            low = high;
            high *= 2;
        }
        while (high - low > 1) {
            int middle = (low + high) >>> 1;
            if (reaches(misses, middle, floor)) {
                high = middle;
            } else {
                low = middle;
            }
        }
        return high;
    }

    /** 正确率为 {@code p} 时，{@code n} 次中至少 {@code hits} 次正确的概率。 */
    private static double atLeast(int hits, int n, double p) {
        double odds = Math.log((1 - p) / p);
        double term = n * Math.log(p);
        double sum = Math.exp(term);
        for (int misses = 1; misses <= n - hits; misses++) {
            term += Math.log((n - misses + 1.0) / misses) + odds;
            sum += Math.exp(term);
        }
        return Math.min(1, sum);
    }
}
