package io.staffos.dashboard;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** 看板引用的指标、口径或维度失效时，用中文说明是哪一个，而不是转述编译器的英文提示。 */
final class DashboardReferences {
    private DashboardReferences() {}

    /** 引用失效造成的编译错误换成中文说明，错误码和详情不变。其他错误原样返回。 */
    static BiException explain(BiException e, SemanticQuery q, SemanticModel model) {
        String message =
                switch (e.code()) {
                    case UNKNOWN_FIELD, CALIBER_CONFLICT, INCOMPATIBLE_GRAIN ->
                            describe(e, q, model);
                    default -> null;
                };
        return message == null ? e : new BiException(e.code(), message, e.details());
    }

    private static @Nullable String describe(BiException e, SemanticQuery q, SemanticModel model) {
        List<String> gone = gone(q, model);
        if (!gone.isEmpty()) {
            return String.join("，", gone);
        }
        if (e.code() == ErrorCode.UNKNOWN_FIELD
                && e.details().get("field") instanceof String field) {
            return "条件中的「" + field + "」已不存在";
        }
        if (e.code() == ErrorCode.INCOMPATIBLE_GRAIN
                && e.details().get("dimension") instanceof String key) {
            return "指标所在的数据集没有「" + model.dimension(key).map(d -> d.name()).orElse(key) + "」维度";
        }
        return null;
    }

    private static List<String> gone(SemanticQuery q, SemanticModel model) {
        List<String> out = new ArrayList<>();
        for (SemanticQuery.MetricRef ref : q.metrics()) {
            Optional<Metric> metric = metric(model, ref.metric());
            String caliber = ref.caliber();
            if (metric.isEmpty()) {
                out.add("指标「" + ref.metric() + "」已不存在");
            } else if (Boolean.TRUE.equals(metric.get().offline())) {
                out.add("指标「" + metric.get().name() + "」已下线");
            } else if (caliber != null
                    && model.caliber(caliber)
                            .filter(c -> c.status() == CaliberStatus.ACTIVE)
                            .isEmpty()) {
                out.add("指标「" + metric.get().name() + "」的口径「" + caliber + "」已停用");
            }
        }
        for (SemanticQuery.DimensionRef ref : q.dimensions()) {
            if (WidgetQueries.dimensionKey(model, ref.dimension()).isEmpty()) {
                out.add("维度「" + ref.dimension() + "」已不存在");
            }
        }
        return out.stream().distinct().toList();
    }

    private static Optional<Metric> metric(SemanticModel model, String ref) {
        Optional<Metric> byKey = model.metric(ref);
        return byKey.isPresent()
                ? byKey
                : model.metrics().stream()
                        .filter(m ->
                                m.name().equalsIgnoreCase(ref)
                                        || m.synonyms().stream()
                                                .anyMatch(s -> s.equalsIgnoreCase(ref)))
                        .findFirst();
    }
}
