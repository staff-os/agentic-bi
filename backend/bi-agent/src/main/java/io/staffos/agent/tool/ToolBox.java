package io.staffos.agent.tool;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.skill.ToolDefinition;
import io.staffos.skill.ToolRegistry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Tool implementations by name; every defined tool must have one. */
public final class ToolBox {
    private final Map<String, AnalysisTool> tools = new LinkedHashMap<>();

    public ToolBox(ToolRegistry definitions, List<AnalysisTool> implementations) {
        implementations.forEach(t -> tools.put(t.name(), t));
        List<String> missing = new ArrayList<>();
        for (ToolDefinition d : definitions.tools()) {
            if (!tools.containsKey(d.name())) {
                missing.add(d.name());
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Tools without implementation: " + missing);
        }
    }

    public AnalysisTool tool(String name) {
        AnalysisTool t = tools.get(name);
        if (t == null) {
            throw new BiException(ErrorCode.NOT_FOUND, "No tool " + name);
        }
        return t;
    }
}
