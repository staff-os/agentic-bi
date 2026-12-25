package io.staffos.app.intelligence;

import io.staffos.common.Hashing;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 无模型部署使用字符一至三元组、业务词扩展和逆文档频率加权。 */
final class TermVectors {
    private static final List<List<String>> CONCEPTS =
            List.of(
                    List.of("销售额", "交易额", "成交额", "成交金额", "销售金额", "销售收入", "gmv"),
                    List.of("订单量", "成交笔数", "下单笔数", "订单数", "单量"),
                    List.of("退款金额", "退款额", "退货金额", "退了多少钱"),
                    List.of("支付转化率", "支付成功率", "支付转化", "付款转化率"),
                    List.of("库存", "存货", "结存", "库存量"));
    private final Map<String, Double> idf = new HashMap<>();

    TermVectors(List<CatalogGraph.Document> docs) {
        for (var d : docs) {
            terms(d.text()).keySet().forEach(k -> idf.merge(k, 1.0, Double::sum));
        }
        idf.replaceAll((key, n) -> 1 + Math.log((1.0 + docs.size()) / (1 + n)));
    }

    static String clean(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ");
    }

    private static Map<String, Double> terms(String input) {
        String text = clean(input);
        Map<String, Double> out = new HashMap<>();
        for (int i = 0; i < CONCEPTS.size(); i++) {
            if (CONCEPTS.get(i).stream().anyMatch(text::contains)) {
                out.put("concept" + i, 8.0);
            }
        }
        for (String word : text.split(" ")) {
            for (int n = 1; n <= 3; n++) {
                for (int i = 0; i + n <= word.length(); i++) {
                    out.merge(word.substring(i, i + n), n == 1 ? 0.55 : 1.0, Double::sum);
                }
            }
        }
        return out;
    }

    double[] encode(String text) {
        double[] v = new double[512];
        terms(text)
                .forEach((k, count) -> {
                    int hash = Hashing.sha256(k).substring(0, 8).hashCode();
                    v[Math.floorMod(hash, v.length)] +=
                            (hash < 0 ? -1 : 1) * Math.sqrt(count) * idf.getOrDefault(k, 1.0);
                });
        return normalize(v);
    }

    static double[] normalize(double[] v) {
        double square = 0;
        for (double x : v) {
            square += x * x;
        }
        if (square > 0 && Double.isFinite(square)) {
            double scale = Math.sqrt(square);
            for (int i = 0; i < v.length; i++) {
                v[i] /= scale;
            }
        }
        return v;
    }

    static double score(double[] a, double[] b) {
        double dot = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
        }
        return dot;
    }
}
