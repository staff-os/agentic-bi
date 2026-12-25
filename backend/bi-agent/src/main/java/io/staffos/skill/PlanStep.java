package io.staffos.skill;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One step of a skill's plan template.
 *
 * @param id step id, unique in the skill
 * @param title what the step does, shown to the user
 * @param tool tool to call
 * @param dependsOn ids of steps that must finish first
 * @param forEach expands the step once per value of a plan variable (e.g. {@code dimensions})
 * @param params tool arguments; {@code ${var}} placeholders are filled from plan variables
 */
public record PlanStep(
        String id,
        String title,
        String tool,
        List<String> dependsOn,
        @Nullable String forEach,
        Map<String, Object> params) {
    public PlanStep {
        dependsOn = io.staffos.common.Copies.list(dependsOn);
        params = io.staffos.common.Copies.map(params);
    }
}
