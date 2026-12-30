package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** 取数前对照原话检查尚未绑定的证据。规则和模型的单表候选均须检查。 */
public final class TableExecutionCheck {
    private static final Vocabulary LEXICON = Vocabulary.of("table");

    private TableExecutionCheck() {}

    private static final Pattern NUMBER = Pattern.compile("[0-9]");
    private static final Pattern WHEN = Pattern.compile(LEXICON.alternatives("execution.time"));
    private static final Pattern UNIT =
            Pattern.compile(
                    LEXICON.expand("每({{execution.unit}})|一(盒|瓶|包|天|斤)|{{execution.context}}"));
    private static final Pattern EXPLICIT =
            Pattern.compile(LEXICON.alternatives("execution.extreme"));
    private static final Pattern COUNTING =
            Pattern.compile(LEXICON.expand("(多少|几)({{execution.counter}})"));
    private static final Pattern QUANTITY =
            Pattern.compile(LEXICON.alternatives("execution.measure"));
    private static final String DETAIL = "还有日期、规格或实体条件未落实到查询中，请明确这些条件对应的列。";
    private static final String COUNT = "请确认要统计符合条件的记录条数，还是读取表里已有的数量、人数或库存指标。";

    public static Optional<String> issue(
            String question,
            SemanticModel model,
            Scope scope,
            String dataset,
            SemanticQuery query) {
        try {
            return inspect(question, model, scope, dataset, query);
        } catch (IllegalArgumentException e) {
            return Optional.of(DETAIL);
        }
    }

    private static Optional<String> inspect(
            String question,
            SemanticModel model,
            Scope scope,
            String dataset,
            SemanticQuery query) {
        var ds = model.dataset(dataset).orElseThrow();
        var vocab = TableVocabulary.build(model, ds, scope, true);
        if (vocab == null || query.metrics().size() != 1) {
            return Optional.of(DETAIL);
        }
        String q = TableVocabulary.normalize(question);
        var metric = model.metric(query.metrics().getFirst().metric()).orElseThrow();
        String id = metric.defaultCaliber();
        if (id == null) {
            return Optional.of(DETAIL);
        }
        var agg = model.caliber(id).orElseThrow().aggregation();
        if (agg == null) {
            return Optional.of(DETAIL);
        }
        var target =
                vocab.columns().stream()
                        .filter(c -> c.field().equals(agg.field()))
                        .findFirst()
                        .orElseThrow();
        var entities = EntityCandidates.find(q, vocab);
        var rest = unbound(q, entities, vocab, query);
        if (NUMBER.matcher(rest).find()
                || WHEN.matcher(rest).find()
                || UNIT.matcher(rest).find()
                || EXPLICIT.matcher(rest).find()
                || !accounted(entities, query)) {
            return Optional.of(DETAIL);
        }
        if (agg.fn() == AggFunction.COUNT && uncertainCount(q, target, vocab, entities)) {
            return Optional.of(COUNT);
        }
        if (query.detailRows()
                && (rest.matches(LEXICON.expand(".*({{execution.aggregate}}).*"))
                        || target.name()
                                .matches(LEXICON.expand(".*({{execution.reference}}).*")))) {
            return Optional.of("请确认要逐条查看的字段及格式，或说明是否需要汇总。");
        }
        return Optional.empty();
    }

    private static boolean uncertainCount(
            String text,
            TableVocabulary.Column target,
            TableVocabulary dict,
            List<EntityCandidates.Match> entities) {
        if (target.measure() || entities.stream().anyMatch(e -> e.column().equals(target))) {
            return true;
        }
        if (!COUNTING.matcher(text).find()) {
            return false;
        }
        if (!TableTarget.confirmedCount(text, target, dict, entities)) {
            return true;
        }
        return !entities.isEmpty()
                && dict.columns().stream()
                        .anyMatch(c -> c.measure() && QUANTITY.matcher(c.name()).find());
    }

    private static boolean accounted(List<EntityCandidates.Match> entities, SemanticQuery q) {
        var filters = q.filters();
        if (filters == null) {
            return entities.isEmpty();
        }
        for (var entity : entities) {
            boolean included =
                    filters.leaves().stream()
                            .anyMatch(f ->
                                    entity.column().dimension().equals(f.field())
                                            && (entity.value().equals(f.value())
                                                    || f.value() instanceof List<?> values
                                                            && values.contains(entity.value())));
            if (!included) {
                return false;
            }
        }
        return true;
    }

    private static String unbound(
            String text,
            List<EntityCandidates.Match> entities,
            TableVocabulary vocabulary,
            SemanticQuery query) {
        StringBuilder rest = new StringBuilder(text);
        for (var entity : entities) {
            erase(rest, entity.start(), entity.end());
        }
        var filters = query.filters();
        var thresholds = TableReasoner.constraints(text, entities);
        var context = new TableReasoner.Context(text, text, vocabulary, entities, thresholds);
        verifyThresholds(context, query);
        for (var condition : thresholds) {
            erase(rest, condition.start(), condition.end());
        }
        for (var hit : vocabulary.hits(text)) {
            if (hit.entity()) {
                continue;
            }
            boolean selected =
                    hit.column().metrics().values().stream()
                            .anyMatch(m -> m.key().equals(query.metrics().getFirst().metric()));
            if (selected
                    || filters != null
                            && filters.leaves().stream()
                                    .anyMatch(f -> hit.column().field().equals(f.field()))) {
                erase(rest, hit.start(), hit.end());
            }
        }
        return rest.toString();
    }

    private static void erase(StringBuilder text, int start, int end) {
        text.replace(start, end, " ".repeat(end - start));
    }

    /** 与原句的每个数值条件一对一核对，不能以条件数量相等代替字段、比较方向和数值相等。 */
    static void verifyThresholds(TableReasoner.Context context, SemanticQuery query) {
        var filters = query.filters();
        var fields =
                context.table().columns().stream()
                        .filter(TableVocabulary.Column::measure)
                        .collect(
                                java.util.stream.Collectors.toMap(
                                        TableVocabulary.Column::field, c -> c));
        var remaining = new java.util.ArrayList<io.staffos.query.protocol.FilterNode>();
        if (filters != null) {
            filters.leaves().stream()
                    .filter(f -> fields.containsKey(f.field()))
                    .forEach(remaining::add);
        }
        if (filters != null
                && remaining.size() > 1
                && remaining.size() == filters.leaves().size()) {
            boolean either = TableReasoner.alternative(context.text());
            var conjunction = filters.and();
            if (either != (filters.or() != null)
                    || (either && remaining.size() != 2)
                    || conjunction != null && conjunction.size() != remaining.size()) {
                throw new IllegalArgumentException("数值条件的连接关系未核实");
            }
        }
        for (var threshold : context.conditions()) {
            var matched =
                    remaining.stream()
                            .filter(f -> threshold.op().equals(f.op()))
                            .filter(f ->
                                    matches(context, fields.get(f.field()), threshold, f.value()))
                            .findFirst()
                            .orElseThrow(() -> new IllegalArgumentException("阈值对应的字段、方向或单位未核实"));
            remaining.remove(matched);
        }
        if (!remaining.isEmpty()) {
            throw new IllegalArgumentException("存在未声明的数值条件");
        }
    }

    private static boolean matches(
            TableReasoner.Context context,
            TableVocabulary.Column field,
            TableReasoner.Constraint threshold,
            Object value) {
        if (!(value instanceof Number number)
                || !TableEvidence.supportsConstraint(context, field, threshold)) {
            return false;
        }
        var wanted =
                MetricQuantity.threshold(
                        threshold.number(), threshold.scale(), threshold.unit(), field);
        return wanted != null && wanted.compareTo(new java.math.BigDecimal(number.toString())) == 0;
    }
}
