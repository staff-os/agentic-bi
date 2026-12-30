package io.staffos.agent.nlq;

import io.staffos.agent.nlq.TableVocabulary.Column;
import io.staffos.language.Vocabulary;
import java.util.List;
import java.util.regex.Pattern;

/** 独立核对模型选列。缺失的限定词、错误的期间和低置信度匹配均不得直接取数。 */
final class TableEvidence {
    private static final Vocabulary LEXICON = Vocabulary.of("table");

    private TableEvidence() {}

    private static final Pattern YEAR =
            Pattern.compile("(?<!\\d)((?:19|20)?\\d\\d)(?:年|[ae]|q[1-4])");
    private static final Pattern NUMERIC =
            Pattern.compile("\\d+(?:\\.\\d+)?(?:万亿|亿|万)?(?:元|%|股|块|人次|平方米)");
    private static final Pattern BOUNDARY =
            Pattern.compile(LEXICON.alternatives("evidence.compare"));
    private static final Pattern LIST = Pattern.compile("和|与|以及|还有|、");

    static boolean confirmBoundary(String q) {
        return BOUNDARY.matcher(q).find() && !q.matches(".*(包括边界|含本数|含等号|大于等于|小于等于).*");
    }

    static boolean missing(TableReasoner.Context ctx) {
        var stripped = new StringBuilder(ctx.text());
        for (var condition : ctx.conditions()) {
            stripped.replace(
                    condition.start(),
                    condition.end(),
                    " ".repeat(condition.end() - condition.start()));
        }
        for (var entity : ctx.entities()) {
            stripped.replace(
                    entity.start(), entity.end(), " ".repeat(entity.end() - entity.start()));
        }
        // 日期是过滤条件还是列标题，需要有可定位的列证据。
        var years = Pattern.compile("(?<![0-9])((?:19|20)[0-9]{2})年").matcher(stripped);
        while (years.find()) {
            String year = years.group(1);
            if (ctx.table().columns().stream()
                    .noneMatch(c ->
                            c.name().contains(year)
                                    || c.name().contains(year.substring(2) + "E"))) {
                return true;
            }
        }
        if (TableIntent.explicitDay(stripped.toString())
                || stripped.toString().matches(".*(上个月|过去|近[一二三四五六七八九十0-9]|本季度|去年|今年).*")) {
            return true;
        }
        if (NUMERIC.matcher(stripped).find()
                || stripped.toString().matches(LEXICON.expand(".*({{evidence.negative}}).*"))) {
            return true;
        }
        if (LIST.matcher(stripped).find()
                && ctx.entities().size() < 2
                && ctx.conditions().size() < 2) {
            return true;
        }
        return ctx.entities().isEmpty() && ctx.conditions().isEmpty();
    }

    static boolean supportsTarget(
            TableReasoner.Context ctx,
            Column target,
            char code,
            List<TableIntent.Condition> filters) {
        if (code == 'C') {
            if (target.measure() || target.name().matches(".*(编码|代码|编号).*")) {
                return false;
            }
            return TableTarget.confirmedCount(ctx.text(), target, ctx.table(), ctx.entities());
        }
        if (!target.measure() || filters.stream().anyMatch(c -> c.hit().column().equals(target))) {
            return false;
        }
        if (code == 'D'
                && ctx.text()
                        .replace(clean(target.name()), "")
                        .matches(LEXICON.expand(".*({{evidence.aggregate}}).*"))) {
            return false;
        }
        return supported(ctx, target, ctx.text());
    }

    static boolean supportsConstraint(
            TableReasoner.Context ctx, Column col, TableReasoner.Constraint threshold) {
        int start = 0;
        for (var previous : ctx.conditions()) {
            if (previous.start() >= threshold.start()) {
                break;
            }
            start = previous.end();
        }
        String clause = ctx.text().substring(start, threshold.start());
        return supported(ctx, col, clause);
    }

    private static String clean(String label) {
        var name = TableVocabulary.normalize(label);
        int start = name.lastIndexOf('(');
        if (start > 0
                && name.endsWith(")")
                && MetricQuantity.parse(name.substring(start + 1, name.length() - 1)) != null) {
            return name.substring(0, start);
        }
        return name.replaceAll("%$", "");
    }

    private static boolean supported(TableReasoner.Context ctx, Column selected, String text) {
        String name = clean(selected.name());
        if (name.isEmpty() || text.isBlank()) {
            return false;
        }
        var year = YEAR.matcher(name);
        if (year.find() && !text.contains(year.group(1).substring(year.group(1).length() - 2))) {
            return false;
        }
        // 问句必须完整指向所选列或它的授权别名。应用与首问相同的最长命中规则，排除重名。
        var hits = ctx.table().hits(text);
        if (hits.stream().noneMatch(h -> !h.entity() && h.column().equals(selected))) {
            return paraphrase(ctx, selected, text);
        }
        return hits.stream()
                .filter(h -> !h.entity() && h.column().equals(selected))
                .anyMatch(h ->
                        hits.stream()
                                .noneMatch(other ->
                                        other.overlaps(h) && !other.column().equals(selected)));
    }

    /** 弱同义词只复核模型提出的列，不能生成候选、替换原词，或覆盖已有绑定。 */
    private static boolean paraphrase(TableReasoner.Context ctx, Column target, String clause) {
        var unit = MetricQuantity.published(target);
        if (unit == null || !MetricQuantity.money(unit)) {
            return false;
        }
        var terms = Vocabulary.of("paraphrase");
        String key = terms.meaning("money", clean(target.name()));
        if (key.isEmpty()) {
            return false;
        }
        var variants = terms.terms("money." + key);
        var remaining = new StringBuilder(clause);
        for (var entity : ctx.entities()) {
            var part = ctx.text().substring(entity.start(), entity.end());
            int found = remaining.indexOf(part);
            if (found >= 0) {
                remaining.replace(found, found + part.length(), " ");
            }
        }
        var mentioned = variants.stream().filter(s -> remaining.indexOf(s) >= 0).toList();
        if (mentioned.size() != 1) {
            return false;
        }
        String alias = mentioned.getFirst();
        var others = ctx.table().columns().stream().filter(c -> !c.equals(target));
        return others.noneMatch(c ->
                c.labels().stream()
                        .anyMatch(
                                label -> label.contains(alias) || variants.contains(clean(label))));
    }
}
