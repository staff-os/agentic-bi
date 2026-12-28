package io.staffos.agent;

import io.staffos.agent.AgentService.Ask;
import io.staffos.agent.event.EventType;
import io.staffos.agent.event.SessionEventStore;
import io.staffos.agent.nlq.ParseOutcome;
import io.staffos.agent.nlq.RuleBasedQuestionParser;
import io.staffos.agent.nlq.Turn;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** What a question limited to chosen datasets may use, and what it asks for beyond them. */
final class DatasetLimits {
    private DatasetLimits() {}

    /** The model with only the metrics computed on the given datasets (all when none are given). */
    static SemanticModel limitTo(SemanticModel model, List<String> datasets) {
        if (datasets.isEmpty()) {
            return model;
        }
        SemanticModel.Builder b = model.toBuilder();
        for (var m : model.metrics()) {
            if (!datasets.containsAll(model.datasetsOf(m.key()))) {
                b.removeMetric(m.key());
            }
        }
        // 限定数据的维度目录也只包含这些数据集实际绑定的字段，避免模型看到其他文件的同名列。
        var allowed = new java.util.HashSet<String>();
        for (String key : datasets) {
            model.dataset(key)
                    .ifPresent(ds ->
                            ds.fields()
                                    .forEach(f -> {
                                        if (f.dimension() != null) {
                                            allowed.add(f.dimension());
                                        }
                                    }));
        }
        for (var dim : model.dimensions()) {
            if (!allowed.contains(dim.key())) {
                b.removeDimension(dim.key());
            }
        }
        return b.build();
    }

    // 全目录仅用于本地范围检查，避免把限定外的元数据发送给模型。
    static ParseOutcome.@Nullable Understood locally(
            RuleBasedQuestionParser rules,
            String message,
            SemanticModel model,
            Scope scope,
            Turn turn) {
        return rules.parse(message, model, scope, turn) instanceof ParseOutcome.Understood u
                ? u
                : null;
    }

    static List<String> outsideMetrics(
            ParseOutcome.Understood u, SemanticModel model, List<String> datasets) {
        return u.query().metrics().stream()
                .map(m -> m.metric())
                .filter(k -> !datasets.containsAll(model.datasetsOf(k)))
                .map(k -> model.metric(k).map(x -> x.name()).orElse(k))
                .toList();
    }

    /** A split or filter none of the chosen datasets has. */
    static @Nullable String unboundDimension(
            ParseOutcome.Understood u, SemanticModel model, List<String> datasets) {
        var dimensions = new java.util.LinkedHashSet<>(u.frame().dimensions());
        dimensions.addAll(u.frame().filtered());
        return dimensions.stream()
                .filter(dim ->
                        datasets.stream()
                                .noneMatch(k ->
                                        model.dataset(k)
                                                .flatMap(ds -> ds.fieldForDimension(dim))
                                                .isPresent()))
                .findFirst()
                .orElse(null);
    }

    /** 用户限定的数据集，拒绝不存在、无权访问或没有可用指标的。 */
    static List<Map<String, String>> named(List<String> keys, SemanticModel model, Scope scope) {
        if (keys.size() > Ask.MAX_DATASETS) {
            throw new BiException(ErrorCode.INVALID_QUERY, "最多限定 " + Ask.MAX_DATASETS + " 个数据集");
        }
        if (keys.isEmpty()) {
            return List.of();
        }
        // 与分析字段面板一致，只计算当前身份可见且存在默认口径的指标。
        var available = new java.util.HashSet<String>();
        for (var metric : model.metrics()) {
            String caliber = metric.defaultCaliber();
            if (caliber != null
                    && model.caliber(caliber).isPresent()
                    && SemanticSearch.queryable(model, metric, scope)) {
                List<String> dependencies = model.datasetsOf(metric.key());
                if (keys.containsAll(dependencies)) {
                    available.addAll(dependencies);
                }
            }
        }
        List<Map<String, String>> out = new ArrayList<>();
        for (String key : keys) {
            var ds = model.dataset(key).orElse(null);
            if (ds == null || !SemanticSearch.visible(model, ds.domain(), scope)) {
                throw new BiException(ErrorCode.INVALID_QUERY, "数据集 " + key + " 不存在或你无权访问");
            }
            if (!available.contains(key)) {
                throw new BiException(
                        ErrorCode.INVALID_QUERY,
                        "「" + ds.name() + "」在当前范围内暂无可用指标，请切换数据集，或联系数据管理员检查指标配置和权限");
            }
            out.add(Map.of("key", ds.key(), "name", ds.name()));
        }
        return out;
    }

    /** 问到了限定数据以外的指标时的说明。 */
    static Map<String, Object> refusal(String message, List<String> outside) {
        Map<String, Object> p = new java.util.LinkedHashMap<>();
        p.put("text", "所选数据里没有「" + String.join("、", outside) + "」，可以取消限定后重问，或换一份数据。");
        p.put("question", message);
        p.put("metrics", outside);
        return p;
    }

    /** 一个词对应几个字段时，请用户选择。 */
    static ParseOutcome.Clarify ambiguous(BiException e) {
        String field = String.valueOf(e.details().get("field"));
        List<ParseOutcome.Clarify.Option> options = new ArrayList<>();
        Object candidates = e.details().get("candidates");
        if (candidates instanceof List<?> list) {
            for (Object c : list) {
                if (c instanceof Map<?, ?> m) {
                    String name = String.valueOf(m.get("name"));
                    options.add(new ParseOutcome.Clarify.Option(name, name));
                }
            }
        }
        return new ParseOutcome.Clarify("「" + field + "」有多种含义，你指的是哪一个？", "replace", field, options);
    }

    /** 提出分析计划前，同样核对限定来源之外的指标与无法绑定的维度。 */
    static @Nullable SemanticModel forPlan(
            String sessionId,
            String message,
            Scope scope,
            List<String> datasets,
            SemanticModel full,
            RuleBasedQuestionParser rules,
            SessionEventStore events) {
        ParseOutcome.Understood local =
                datasets.isEmpty()
                        ? null
                        : DatasetLimits.locally(rules, message, full, scope, Turn.NEW);
        if (local != null) {
            var outside = DatasetLimits.outsideMetrics(local, full, datasets);
            if (!outside.isEmpty()) {
                events.append(
                        sessionId,
                        EventType.OUT_OF_SCOPE,
                        Map.of(
                                "text",
                                "所选数据里没有「" + String.join("、", outside) + "」，可以取消限定后重问，或换一份数据。",
                                "question",
                                message,
                                "metrics",
                                outside));
                events.append(sessionId, EventType.TURN_DONE, Map.of());
                return null;
            }
            String unbound = DatasetLimits.unboundDimension(local, full, datasets);
            if (unbound != null) {
                throw new BiException(
                        ErrorCode.INVALID_QUERY,
                        "所选数据集没有「"
                                + full.dimension(unbound).map(Dimension::name).orElse("请求的分组")
                                + "」维度，请切换数据集或调整条件");
            }
        }
        return limitTo(full, datasets);
    }
}
