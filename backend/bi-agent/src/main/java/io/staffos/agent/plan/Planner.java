package io.staffos.agent.plan;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Ids;
import io.staffos.common.OperationContext;
import io.staffos.common.OperationContext.Stage;
import io.staffos.skill.PlanStep;
import io.staffos.skill.Skill;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Expands a skill's plan template into a task graph. {@code ${var}} is filled from plan variables
 * (the skill's defaults overridden by the question); a parameter that is exactly one placeholder
 * keeps the variable's type, and is left out when the variable is null. {@code forEach} creates one
 * node per value, with ids {@code step:value}; a dependency on a step means all of its nodes.
 */
public final class Planner {
    /** 可以为空的列表变量，为空时不生成对应步骤。 */
    private static final Set<String> OPTIONAL = Set.of("dimensions", "composed", "layered");

    private static final Pattern VAR = Pattern.compile("\\$\\{([a-z_]+)}");

    public TaskGraph plan(Skill skill, Map<String, Object> variables) {
        return OperationContext.measure(Stage.PLAN, () -> build(skill, variables));
    }

    private TaskGraph build(Skill skill, Map<String, Object> variables) {
        Map<String, Object> vars = new LinkedHashMap<>(skill.variables());
        vars.putAll(variables);
        Map<String, List<String>> nodesOfStep = new LinkedHashMap<>();
        List<TaskNode> nodes = new ArrayList<>();
        for (PlanStep step : skill.plan()) {
            List<String> deps = new ArrayList<>();
            for (String d : step.dependsOn()) {
                deps.addAll(nodesOfStep.getOrDefault(d, List.of()));
            }
            // 摘要模板只比较指标，报告节点直接依赖指标节点。
            if ("summary".equals(vars.get("template")) && step.id().equals("events")) {
                nodesOfStep.put(step.id(), deps);
                continue;
            }
            List<String> ids = new ArrayList<>();
            if (step.forEach() == null) {
                ids.add(step.id());
                nodes.add(node(step, step.id(), deps, vars));
            } else {
                Object items = vars.get(step.forEach());
                if (!(items instanceof List<?> list)
                        || (list.isEmpty() && !OPTIONAL.contains(step.forEach()))) {
                    throw new BiException(
                            ErrorCode.INVALID_QUERY,
                            "Plan variable " + step.forEach() + " must be a non-empty list");
                }
                for (Object item : list) {
                    Map<String, Object> local = new LinkedHashMap<>(vars);
                    local.put("item", item);
                    String id = step.id() + ":" + item;
                    ids.add(id);
                    nodes.add(node(step, id, deps, local));
                }
            }
            nodesOfStep.put(step.id(), ids);
        }
        return new TaskGraph(Ids.newId("plan"), skill.name(), nodes);
    }

    private static TaskNode node(
            PlanStep step, String id, List<String> deps, Map<String, Object> vars) {
        Map<String, Object> params = new LinkedHashMap<>();
        step.params()
                .forEach((k, v) -> {
                    Object value = fill(v, vars);
                    if (value != null) {
                        params.put(k, value);
                    }
                });
        Map<String, Object> titleVars = vars;
        if ("dimensions".equals(step.forEach())
                && vars.get("dimension_names") instanceof Map<?, ?> names
                && names.get(vars.get("item")) instanceof String label) {
            titleVars = new LinkedHashMap<>(vars);
            titleVars.put("item", label);
        }
        String title = String.valueOf(fill(step.title(), titleVars));
        if ("dimensions".equals(step.forEach())
                && vars.get("dimension_notes") instanceof Map<?, ?> notes
                && notes.get(vars.get("item")) instanceof String note) {
            title += note;
        }
        return new TaskNode(
                id, step.id(), title, step.tool(), params, deps, NodeStatus.TODO, null, null);
    }

    static @Nullable Object fill(Object value, Map<String, Object> vars) {
        if (!(value instanceof String s)) {
            return value;
        }
        Matcher whole = VAR.matcher(s);
        if (whole.matches()) {
            return vars.containsKey(whole.group(1)) ? vars.get(whole.group(1)) : s;
        }
        Matcher m = VAR.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            Object v = vars.get(m.group(1));
            m.appendReplacement(
                    sb, Matcher.quoteReplacement(v == null ? m.group() : String.valueOf(v)));
        }
        m.appendTail(sb);
        return sb.toString();
    }
}
