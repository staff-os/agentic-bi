package io.staffos.modeling;

import io.staffos.datasource.JoinCheck;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.Enums.JoinType;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Turns join checks into issues, and suggests questions to try after publishing. */
final class PublishChecks {
    /** Below this share of matched base rows a join gets a warning. */
    static final double LOW_MATCH = 0.95;

    private static final int MAX_SUGGESTED_QUESTIONS = 4;

    private PublishChecks() {}

    static void joinIssues(JoinSpec j, JoinCheck c, List<Issue> issues) {
        String target = "join:" + j.alias();
        if (j.evidence() != null) {
            String risk = RelationFinder.quality(c);
            if (risk != null) {
                issues.add(
                        Issue.error(target, "自动关联未通过复核：" + (c.error() == null ? risk : c.error())));
            }
            return;
        }
        if (!c.completed()) {
            issues.add(Issue.warning(target, "关联检查没有完成（" + c.error() + "），请确认关联键正确后再发布"));
            return;
        }
        if (!c.lookupUnique()) {
            issues.add(
                    Issue.error(
                            target,
                            j.table()
                                    + " 的关联键不唯一（例如 "
                                    + String.join("、", c.duplicates())
                                    + " 出现多次）。关联后主表的行会重复，指标会被放大。请换用唯一键，或先在数仓里去重"));
        }
        if (c.matchRate() < LOW_MATCH) {
            String pct = String.format(Locale.ROOT, "%.1f%%", c.matchRate() * 100);
            issues.add(
                    Issue.warning(
                            target,
                            "匹配率 "
                                    + pct
                                    + "："
                                    + (j.type() == JoinType.INNER
                                            ? "内关联会丢掉找不到维表行的主表行，指标会偏小；建议改用左关联"
                                            : "找不到维表行的主表行，维度值为空")));
        }
    }

    /** Example questions in the forms the question parser understands. */
    static List<String> questions(DatasetSpec draft) {
        List<String> out = new ArrayList<>();
        Optional<FieldSpec> dim =
                draft.fields().stream()
                        .filter(f ->
                                !f.hidden()
                                        && f.role() == SemanticType.DIMENSION
                                        && f.dimension() != null)
                        .findFirst();
        for (MetricSpec m : draft.metrics()) {
            if (out.size() >= MAX_SUGGESTED_QUESTIONS) {
                break;
            }
            if (dim.isPresent()) {
                String dimName = dim.get().name();
                if (dim.get().dimension() != null) {
                    dimName =
                            draft.dimension(dim.get().dimension())
                                    .map(DimensionSpec::name)
                                    .orElse(dimName);
                }
                out.add("近7天各" + dimName + "的" + m.name());
            }
            out.add("上周" + m.name());
        }
        return out.stream().limit(MAX_SUGGESTED_QUESTIONS).toList();
    }
}
