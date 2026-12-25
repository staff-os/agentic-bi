package io.staffos.app.eval.unfamiliar;

import io.staffos.query.protocol.SemanticQuery;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 按标准答案的取数结果评分，不看平台生成的查询。返回了数据但对不上，一律记为错误执行。 */
final class BlindScorer {
    enum Verdict {
        CORRECT,
        WRONG,
        REFUSED
    }

    private BlindScorer() {}

    static Verdict score(BlindQuestion q, BusinessCase.Reply reply, List<List<Object>> gold) {
        if (!reply.answered()) {
            return q.clarifiable() ? Verdict.CORRECT : Verdict.REFUSED;
        }
        if (q.sql().isEmpty()) {
            return Verdict.WRONG;
        }
        boolean same =
                switch (q.rule()) {
                    case ROWS -> rows(gold, reply.rows());
                    case FIRST ->
                            !gold.isEmpty()
                                    && !reply.rows().isEmpty()
                                    && contains(gold.getFirst(), values(reply.rows().getFirst()));
                    case NAMES -> names(gold, reply.rows());
                    case DETAIL ->
                            reply.payload().get("query") instanceof SemanticQuery query
                                    && query.detailRows()
                                    && ((Number) gold.getFirst().getFirst()).longValue()
                                            == reply.rows().size();
                };
        return same ? Verdict.CORRECT : Verdict.WRONG;
    }

    private static boolean rows(List<List<Object>> gold, List<Map<String, Object>> actual) {
        boolean empty =
                gold.isEmpty()
                        || gold.size() == 1 && gold.getFirst().stream().allMatch(BlindScorer::zero);
        if (empty && (actual.isEmpty() || actual.size() == 1 && zeroes(actual.getFirst()))) {
            return true;
        }
        if (gold.size() != actual.size()) {
            return false;
        }
        List<List<Object>> left =
                new ArrayList<>(actual.stream().map(BlindScorer::values).toList());
        for (List<Object> row : gold) {
            int match = -1;
            for (int i = 0; i < left.size() && match < 0; i++) {
                if (contains(row, left.get(i))) {
                    match = i;
                }
            }
            if (match < 0) {
                return false;
            }
            left.remove(match);
        }
        return true;
    }

    /** 名称类问题只核对选出了哪些分组，附带的数值列不参与比较。 */
    private static boolean names(List<List<Object>> gold, List<Map<String, Object>> actual) {
        Set<String> expected = new HashSet<>();
        gold.forEach(row -> expected.add(String.valueOf(row.getFirst())));
        if (actual.isEmpty()) {
            return expected.isEmpty();
        }
        if (actual.size() != expected.size()) {
            return false;
        }
        for (String column : actual.getFirst().keySet()) {
            Set<String> found = new HashSet<>();
            actual.forEach(row -> found.add(String.valueOf(row.get(column))));
            if (found.equals(expected)) {
                return true;
            }
        }
        return false;
    }

    /** 每个标准值都要对应一个不同的结果列。答案可以多带环比、合计等列。 */
    private static boolean contains(List<Object> gold, List<Object> actual) {
        List<Object> left = new ArrayList<>(actual);
        for (Object value : gold) {
            int match = -1;
            for (int i = 0; i < left.size() && match < 0; i++) {
                if (same(value, left.get(i))) {
                    match = i;
                }
            }
            if (match < 0) {
                return false;
            }
            left.remove(match);
        }
        return true;
    }

    private static List<Object> values(Map<String, Object> row) {
        return new ArrayList<>(row.values());
    }

    private static boolean zeroes(Map<String, Object> row) {
        return row.values().stream().allMatch(BlindScorer::zero);
    }

    private static boolean zero(Object v) {
        return v == null || v instanceof Number n && n.doubleValue() == 0;
    }

    private static boolean same(Object gold, Object actual) {
        if (gold == null || actual == null) {
            return zero(gold) && zero(actual);
        }
        if (gold instanceof Number g) {
            if (actual instanceof Number a) {
                double x = g.doubleValue();
                double y = a.doubleValue();
                return Math.abs(x - y) <= Math.max(1e-4, Math.abs(x) * 1e-4);
            }
            LocalDate day = date(actual);
            return day != null ? day.getMonthValue() == g.intValue() : decimal(actual, g);
        }
        if (gold instanceof Date || gold instanceof LocalDate) {
            return String.valueOf(gold).equals(String.valueOf(date(actual)));
        }
        return gold.toString().equals(actual.toString());
    }

    private static boolean decimal(Object actual, Number gold) {
        try {
            return new BigDecimal(actual.toString()).doubleValue() == gold.doubleValue();
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static LocalDate date(Object v) {
        String s = v.toString();
        if (s.matches("\\d{4}-\\d{2}")) {
            s += "-01";
        }
        return s.matches("\\d{4}-\\d{2}-\\d{2}.*") ? LocalDate.parse(s.substring(0, 10)) : null;
    }
}
