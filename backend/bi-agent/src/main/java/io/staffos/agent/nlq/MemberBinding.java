package io.staffos.agent.nlq;

import io.staffos.query.protocol.FilterNode;
import io.staffos.semantic.model.Dimension;
import java.util.LinkedHashSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** 成员可带所属列的标签或状态动作。整词和去掉标签的候选必须在授权值域中一起消歧。 */
record MemberBinding(CatalogRequest request) {
    @Nullable FilterNode find(String text, boolean negative) {
        var source = request.source();
        if (source.dimensions().size() > 8 || text.isBlank()) {
            return null;
        }
        FilterNode hit = null;
        for (var d : source.dimensions()) {
            var variants = new LinkedHashSet<String>();
            variants.add(text);
            addLabels(variants, text, d);
            var values = variants.stream().map(d::normalize).distinct().toList();
            var found =
                    source.queries()
                            .values(d.key(), source.ds(), source.model(), source.scope(), values);
            if (found.isEmpty() || !found.get().complete()) {
                return null;
            }
            for (var value : found.get().values()) {
                if (!values.contains(value) || hit != null) {
                    return null;
                }
                hit = FilterNode.leaf(d.key(), negative ? "ne" : "eq", value);
            }
        }
        return hit;
    }

    private void addLabels(Set<String> variants, String text, Dimension d) {
        var label = d.name();
        if (label.length() >= 2 && text.endsWith(label) && text.length() > label.length()) {
            variants.add(text.substring(0, text.length() - label.length()));
        }
        var root = label.replaceFirst("(?:状态|结果|进度|名称|类别)$", "");
        if (root.length() >= 2
                && !root.equals(label)
                && text.endsWith(root)
                && text.length() >= root.length() + 2) {
            variants.add(text.substring(0, text.length() - root.length()));
        }
        if (label.length() > 2 && text.length() >= 4) {
            var suffix = label.substring(label.length() - 2);
            if (suffix.matches(".[站所点处组区库厂室场台线店部级类村市镇县省号]")
                    && text.endsWith(suffix)
                    && request.source().dimensions().stream()
                                    .filter(other -> other.name().endsWith(suffix))
                                    .count()
                            == 1) {
                variants.add(text.substring(0, text.length() - 2));
            }
        }
    }

    /** 先核对查询的记录粒度，再识别记录的限定词，不能把任意名词当成该表的记录。 */
    @Nullable FilterNode records(String text) {
        var src = request.source();
        var count = src.count();
        if (count == null
                || !new SpokenRowLimits(src.ds(), src.scope(), src.model(), src.metrics())
                        .recordKey(count)) {
            return null;
        }
        String noun = count.name().replaceFirst("(?:数量|数)$", "");
        if (noun.length() < 2 || !text.endsWith("的" + noun) || text.length() <= noun.length() + 1) {
            return null;
        }
        String member = text.substring(0, text.length() - noun.length() - 1);
        return find(member, false);
    }
}
