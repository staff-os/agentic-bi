package io.staffos.agent;

import io.staffos.agent.nlq.SpokenField;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.FilterNode;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Enums;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 对原字段判空条件做受控修改，不能把“有填”解释成“非零”。 */
record PresenceEdit(String action, String field, String state, @Nullable String prior) {
    private static final Vocabulary LEXICON = Vocabulary.of("edit");

    private static final String MISSING = LEXICON.alternatives("presence.empty");
    private static final String PRESENT = LEXICON.alternatives("presence.filled");
    private static final String STATES = "(?:" + MISSING + "|" + PRESENT + ")";
    private static final Pattern SELECT =
            Pattern.compile(
                    LEXICON.expand("^({{presence.replace}})(.{0,36}?)(")
                            + STATES
                            + "|为零|不为零)(?:的)?(?:记录|部分|条件|筛选|数据)?$");
    private static final Pattern REMOVE =
            Pattern.compile("^(?:去掉|删除|取消|移除|清除)(.{0,36}?)(" + STATES + ")的?(?:条件|限制|筛选|要求)$");
    private static final Pattern FLIP =
            Pattern.compile(
                    "^(?:把|将)?(.{0,36}?)("
                            + STATES
                            + ")的?(?:记录|条件|限制|筛选)?(?:改成|换成|换为|改为)("
                            + STATES
                            + ")的?(?:记录|部分)?$");

    static @Nullable PresenceEdit parse(String word) {
        var flip = FLIP.matcher(word);
        if (flip.matches()) {
            return new PresenceEdit("换成", flip.group(1), flip.group(3), flip.group(2));
        }
        var remove = REMOVE.matcher(word);
        if (remove.matches()) {
            return new PresenceEdit("取消", remove.group(1), remove.group(2), null);
        }
        var selected = SELECT.matcher(word);
        return selected.matches()
                ? new PresenceEdit(selected.group(1), selected.group(2), selected.group(3), null)
                : null;
    }

    boolean apply(
            Dataset ds,
            SemanticModel model,
            Scope scope,
            List<FilterNode> clauses,
            Set<String> touched) {
        String key = null;
        if (!field.isBlank()) {
            var allowed =
                    model.metrics().stream()
                            .filter(m ->
                                    model.datasetsOf(m.key()).equals(List.of(ds.key()))
                                            && SemanticSearch.queryable(model, m, scope))
                            .toList();
            var bound = SpokenField.resolve(field, "", ds, model, scope, allowed);
            if (bound == null || bound.field().sensitivity() != 0) {
                return false;
            }
            key = bound.field().key();
        }
        return modify(ds, scope, clauses, touched, key);
    }

    private boolean modify(
            Dataset ds,
            Scope scope,
            List<FilterNode> clauses,
            Set<String> touched,
            @Nullable String key) {
        var matches =
                clauses.stream()
                        .flatMap(c -> c.leaves().stream())
                        .filter(f -> key != null ? key.equals(f.field()) : "is_null".equals(f.op()))
                        .toList();
        if (matches.isEmpty()) {
            if (key == null
                    || prior != null
                    || action.equals("取消")
                    || !touched.add("field:" + key)) {
                return false;
            }
            clauses.add(
                    switch (state) {
                        case "为零" -> FilterNode.leaf(key, "eq", 0);
                        case "不为零" -> FilterNode.leaf(key, "ne", 0);
                        default -> FilterNode.leaf(key, "is_null", state.matches(MISSING));
                    });
            return true;
        }
        if (matches.size() != 1
                || state.endsWith("零")
                || action.equals("新增条件")
                || action.equals("再限定")) {
            return false;
        }
        return replace(ds, scope, clauses, touched, matches.getFirst());
    }

    private boolean replace(
            Dataset ds,
            Scope scope,
            List<FilterNode> clauses,
            Set<String> touched,
            FilterNode old) {
        if (!"is_null".equals(old.op())
                || !(old.value() instanceof Boolean missing)
                || prior != null && prior.matches(MISSING) != missing
                || !clauses.contains(old)) {
            return false;
        }
        var field = ds.field(old.field()).orElse(null);
        if (field == null
                || field.sensitivity() > scope.clearance()
                || field.semanticType() != Enums.SemanticType.MEASURE
                || field.calculated()
                || !touched.add("field:" + old.field())) {
            return false;
        }
        boolean requested = state.matches(MISSING);
        if (action.equals("取消")) {
            return requested == missing && clauses.remove(old);
        }
        if (!field().isEmpty() && !action.matches(LEXICON.alternatives("presence.change"))) {
            return false;
        }
        clauses.set(clauses.indexOf(old), FilterNode.leaf(old.field(), "is_null", requested));
        return true;
    }
}
