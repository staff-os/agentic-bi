package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** 单表识别的结果怎样接着问。写成问数帧后必须能还原出同样的条件，还原不了的不保留，下一轮请用户把问题说完整。 */
public final class TableFollowUp {
    private TableFollowUp() {}

    /** 可以接着问的问数帧；条件不能完整保留时返回 null。 */
    public static @Nullable QuestionFrame of(
            ParseOutcome.Understood u, SemanticModel model, Scope scope) {
        QuestionFrame said = u.frame();
        if (same(u.query(), said.toQuery())) {
            return said;
        }
        QuestionFrame rebuilt = rebuilt(u.query(), said.understood(), model, scope);
        return rebuilt != null && same(u.query(), rebuilt.toQuery()) ? rebuilt : null;
    }

    private static @Nullable QuestionFrame rebuilt(
            SemanticQuery q, List<String> notes, SemanticModel model, Scope scope) {
        String metric = q.metrics().getFirst().metric();
        List<String> uses = model.datasetsOf(metric);
        Dataset ds = uses.size() == 1 ? model.dataset(uses.getFirst()).orElse(null) : null;
        FilterNode where = q.filters();
        if (ds == null || q.detailRows() && !timed(ds)) {
            return null;
        }
        RecordTable table =
                RecordTable.of(model, scope).stream()
                        .filter(t -> t.dataset().key().equals(ds.key()))
                        .findFirst()
                        .orElse(null);
        Map<String, List<String>> filters = new LinkedHashMap<>();
        List<Extra.RowLimit> rows = new ArrayList<>();
        for (FilterNode leaf : where == null ? List.<FilterNode>of() : where.leaves()) {
            String field = String.valueOf(leaf.field());
            String op = String.valueOf(leaf.op());
            if (leaf.value() instanceof BigDecimal number) {
                rows.add(limit(field, op, number, ds, table));
            } else if ("eq".equals(op)) {
                filters.put(field, List.of(String.valueOf(leaf.value())));
            } else if ("in".equals(op) && leaf.value() instanceof List<?> values) {
                filters.put(field, values.stream().map(String::valueOf).toList());
            } else {
                return null;
            }
        }
        List<String> dims = q.dimensions().stream().map(DimensionRef::dimension).toList();
        Extra extra = Extra.NONE.withRows(rows);
        if (q.detailRows()) {
            extra = extra.withDetail(new Extra.Detail(dims, metric));
        }
        return new QuestionFrame(
                q.metrics().stream().map(MetricRef::metric).toList(),
                q.detailRows() ? List.of() : dims,
                filters,
                Map.of(),
                List.of(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                notes,
                extra);
    }

    private static boolean timed(Dataset ds) {
        return ds.fields().stream().anyMatch(f -> f.semanticType() == SemanticType.TIME);
    }

    private static Extra.RowLimit limit(
            String field, String op, BigDecimal value, Dataset ds, @Nullable RecordTable table) {
        String noun = "记录";
        if (table != null) {
            noun = table.nouns().getFirst();
            for (RecordTable.Measure m : table.measures()) {
                if (m.field().equals(field)) {
                    return new Extra.RowLimit(
                            field, m.names().getFirst(), noun, op, value, m.unit());
                }
            }
        }
        String name = ds.field(field).map(f -> f.description().split("[：:]", 2)[0]).orElse(field);
        return new Extra.RowLimit(field, name, noun, op, value, "");
    }

    /** 指标、筛选和是否逐条列出都相同，且都没有说时间。逐条列出时多带几列不影响取到哪些记录。 */
    static boolean same(SemanticQuery a, SemanticQuery b) {
        return a.metrics().equals(b.metrics())
                && a.detailRows() == b.detailRows()
                && (a.detailRows() || a.dimensions().equals(b.dimensions()))
                && range(a) == null
                && range(b) == null
                && conditions(a.filters()).equals(conditions(b.filters()));
    }

    private static TimeSpec.@Nullable TimeRange range(SemanticQuery q) {
        TimeSpec time = q.time();
        return time == null ? null : time.range();
    }

    private static List<String> conditions(@Nullable FilterNode node) {
        List<String> out = new ArrayList<>();
        if (node == null) {
            return out;
        }
        for (FilterNode leaf : node.leaves()) {
            out.add(leaf.field() + " " + leaf.op() + " " + plain(leaf.value()));
        }
        out.sort(null);
        if (node.or() != null) {
            out.add("or");
        }
        return out;
    }

    private static String plain(@Nullable Object value) {
        return value instanceof Number n
                ? new BigDecimal(n.toString()).stripTrailingZeros().toPlainString()
                : String.valueOf(value);
    }
}
