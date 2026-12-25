package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** 取数前对照原话检查尚未绑定的证据。规则和模型的单表候选均须检查。 */
public final class TableExecutionCheck {
    private TableExecutionCheck() {}

    private static final Pattern NUMBER = Pattern.compile("[0-9]");
    private static final Pattern WHEN = Pattern.compile("什么时候|哪天|哪一年|何时|哪年|哪月|几月|日期|批号|出厂时间|生产时间");
    private static final Pattern UNIT =
            Pattern.compile("每(盒|瓶|个|包|件|本|张|公斤|斤|日)|一(盒|瓶|包|天|斤)|规格|每平方|产自|原产|进口|著作|作者|品牌为|产地");
    private static final Pattern EXPLICIT =
            Pattern.compile("最短|最长|最远|最近距离|多快|最贵|最便宜|差值|之差|相差|差多少|各占|总共有几种|不重复");
    private static final Pattern COUNTING =
            Pattern.compile("(多少|几)(个|家|只|种|条|部|款|座|张|台|套|把|件|辆|名|位|所|本)");
    private static final Pattern QUANTITY = Pattern.compile("数量|件数|库存量|人数|套数|台数|家数|个数|人次|总数");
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
                && (rest.matches(".*(求和|加起来|一共|总共|合计|之和|均值|最小值|最大值).*")
                        || target.name().matches(".*(日期|时间|批号|编码|代码|编号).*"))) {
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
        if (text.matches(".*(几|多少)个?频道.*") && !target.name().matches(".*(频道|台).*")) {
            return true;
        }
        if (text.matches(".*(几|多少)家公司.*")
                && !target.name().matches(".*(企业|公司|单位|证券|股票|商户|名称|简称).*")) {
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
        int expected =
                filters == null
                        ? 0
                        : (int)
                                filters.leaves().stream()
                                        .filter(f ->
                                                vocabulary.columns().stream()
                                                        .anyMatch(c ->
                                                                c.measure()
                                                                        && c.field()
                                                                                .equals(f.field())))
                                        .count();
        if (expected != thresholds.size()) {
            throw new IllegalArgumentException("阈值未完整对应");
        }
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
}
