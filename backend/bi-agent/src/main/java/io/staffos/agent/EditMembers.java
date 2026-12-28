package io.staffos.agent;

import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.FilterNode;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** 对当前编辑副本中的成员集合操作，禁止拆散受保护的或条件。 */
record EditMembers(
        Dataset ds,
        SemanticModel model,
        QueryService queries,
        Scope scope,
        List<FilterNode> clauses,
        Set<String> touched) {
    private boolean visible(Dimension d) {
        return SemanticSearch.visible(model, d.domain(), scope)
                && ds.fieldForDimension(d.key())
                        .filter(f -> f.sensitivity() <= scope.clearance())
                        .isPresent();
    }

    @Nullable Dimension dimension(String name) {
        var dims =
                model.dimensions().stream()
                        .filter(d -> d.name().equals(name) || d.synonyms().contains(name))
                        .filter(this::visible)
                        .toList();
        if (dims.isEmpty() && name.length() >= 2) {
            dims =
                    model.dimensions().stream()
                            .filter(d -> d.name().endsWith(name) || d.name().equals(name + "名称"))
                            .filter(this::visible)
                            .toList();
        }
        return dims.size() == 1 ? dims.getFirst() : null;
    }

    /** 删除或替换操作只能作用在唯一的顶层条件，不能拆开原先的或条件。 */
    boolean touch(String key) {
        var existing =
                clauses.stream()
                        .filter(c -> c.leaves().stream().anyMatch(f -> key.equals(f.field())))
                        .toList();
        return touched.add("dim:" + key)
                && (existing.isEmpty()
                        || existing.size() == 1
                                && existing.getFirst().isLeaf()
                                && Set.of("eq", "in", "ne", "not_in")
                                        .contains(existing.getFirst().op()));
    }

    @Nullable Dimension resolve(@Nullable String label, List<String> values) {
        var named = label == null ? null : dimension(label);
        if (label != null && named == null) {
            return null;
        }
        var options =
                named == null
                        ? model.dimensions().stream().filter(this::visible).toList()
                        : List.of(named);
        if (options.size() > 12) {
            return null;
        }
        Dimension found = null;
        for (var d : options) {
            var canonical = values.stream().map(d::normalize).toList();
            var wanted =
                    java.util.stream.Stream.concat(values.stream(), canonical.stream())
                            .distinct()
                            .toList();
            var choices = queries.values(d.key(), ds, model, scope, wanted);
            if (choices.isEmpty() || !choices.get().complete()) {
                return null;
            }
            if (values.stream()
                    .anyMatch(
                            v -> !v.equals(d.normalize(v)) && choices.get().values().contains(v))) {
                return null;
            }
            if (choices.get().values().containsAll(canonical)) {
                if (found != null) {
                    return null;
                }
                found = d;
            }
        }
        return found;
    }

    /** 替换一项时原集合的其他成员保持不变，原成员或目标成员有歧义时不修改。 */
    boolean replaceOne(String previous, String next) {
        var dimension = resolve(null, List.of(previous, next));
        if (dimension == null || !touch(dimension.key())) {
            return false;
        }
        var source =
                clauses.stream()
                        .filter(c -> dimension.key().equals(c.field()))
                        .findFirst()
                        .orElse(null);
        if (source == null || !Set.of("eq", "in").contains(source.op())) {
            return false;
        }
        var prior =
                new ArrayList<>(
                        source.value() instanceof List<?> list
                                ? list.stream().map(Object::toString).toList()
                                : List.of(String.valueOf(source.value())));
        var old = dimension.normalize(previous);
        var value = dimension.normalize(next);
        if (!prior.contains(old) || prior.contains(value)) {
            return false;
        }
        prior.set(prior.indexOf(old), value);
        clauses.remove(source);
        return append(dimension.key(), prior, false);
    }

    /** 状态的动作必须来自同一维度的名称。完整值与短值各自核验，存在竞争解释时不能截短。 */
    private @Nullable String stateValue(@Nullable String label, String term) {
        var options =
                label == null
                        ? model.dimensions().stream().filter(this::visible).toList()
                        : java.util.stream.Stream.ofNullable(dimension(label)).toList();
        if (options.isEmpty() || options.size() > 12) {
            return null;
        }
        String chosen = null;
        for (var d : options) {
            String stem = d.name().replaceFirst("(?:状态|结果|进度)$", "");
            if (stem.length() < 2
                    || d.name().equals(stem)
                    || !term.endsWith(stem)
                    || term.length() < stem.length() + 2) {
                continue;
            }
            var part = term.substring(0, term.length() - stem.length());
            if (resolve(d.name(), List.of(part)) == null) {
                continue;
            }
            if (chosen != null || !exactAbsent(options, term)) {
                return null;
            }
            chosen = part;
        }
        return chosen == null ? term : chosen;
    }

    private boolean exactAbsent(List<Dimension> options, String term) {
        for (var d : options) {
            var found =
                    queries.values(
                            d.key(),
                            ds,
                            model,
                            scope,
                            java.util.stream.Stream.of(term, d.normalize(term))
                                    .distinct()
                                    .toList());
            if (found.isEmpty() || !found.get().complete() || !found.get().values().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    boolean filter(String action, @Nullable String label, String term) {
        var actual = stateValue(label, term);
        if (actual == null) {
            return false;
        }
        return select(action, label, actual);
    }

    private boolean select(String action, @Nullable String label, String term) {
        var values = List.of(term.split("或者|或|、|和|与|以及|及", -1));
        if (values.size() > 10
                || values.stream().anyMatch(String::isBlank)
                || values.stream().distinct().count() != values.size()) {
            return false;
        }
        var d = resolve(label, values);
        if (d == null) {
            return false;
        }
        if (touched.contains("dim:" + d.key())) {
            // 用户再次明确剩余集合时只允许核对相等，不能以第二句覆盖冲突的第一句。
            return Set.of("只看", "只保留").contains(action)
                    && clauses.stream()
                            .anyMatch(c ->
                                    d.key().equals(c.field())
                                            && ("eq".equals(c.op())
                                                            && values.equals(List.of(c.value()))
                                                    || "in".equals(c.op())
                                                            && values.equals(c.value())));
        }
        if (!touch(d.key())) {
            return false;
        }
        String key = d.key();
        var old = clauses.stream().filter(c -> key.equals(c.field())).findFirst().orElse(null);
        boolean exclude = Set.of("排除", "去掉", "不含").contains(action);
        List<String> next = values.stream().map(d::normalize).distinct().toList();
        if (next.size() != values.size()) {
            return false;
        }
        if (old != null) {
            String requested = label != null && Set.of("限定", "筛选").contains(action) ? "替换" : action;
            return update(old, requested, next, exclude);
        } else if (action.equals("替换")) {
            return false;
        }
        return append(key, next, exclude);
    }

    private boolean update(FilterNode old, String action, List<String> values, boolean exclude) {
        boolean negative = "ne".equals(old.op()) || "not_in".equals(old.op());
        var prior =
                old.value() instanceof List<?> vs
                        ? vs.stream().map(Object::toString).toList()
                        : List.of(String.valueOf(old.value()));
        var next = new ArrayList<>(values);
        if (exclude && !negative) {
            if (!prior.containsAll(values)) {
                return false;
            }
            next = new ArrayList<>(prior);
            next.removeAll(values);
            exclude = false;
        } else if (exclude || action.startsWith("再加")) {
            if (!exclude && negative) {
                return false;
            }
            next = new ArrayList<>(prior);
            for (String value : values) {
                if (!next.contains(value)) {
                    next.add(value);
                }
            }
        } else if (action.equals("只保留") && (negative || !prior.containsAll(values))) {
            return false;
        } else if (!Set.of("替换", "只看", "只保留", "改为", "改成").contains(action)) {
            return false;
        }
        clauses.remove(old);
        return append(old.field(), next, exclude);
    }

    private boolean append(String key, List<String> next, boolean exclude) {
        if (next.isEmpty()) {
            return false;
        }
        clauses.add(
                next.size() == 1
                        ? FilterNode.leaf(key, exclude ? "ne" : "eq", next.getFirst())
                        : FilterNode.leaf(key, exclude ? "not_in" : "in", List.copyOf(next)));
        return true;
    }
}
