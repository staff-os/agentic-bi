package io.staffos.skill;

import java.util.List;
import java.util.Map;

/**
 * A skill loaded from a SKILL.md file: YAML front matter plus a Markdown body with the method.
 *
 * @param name unique name, e.g. {@code anomaly-attribution}
 * @param tier skill tier
 * @param version semantic version
 * @param description one line, used for routing and retrieval
 * @param triggers phrases that suggest the skill
 * @param tools tools the skill may call
 * @param variables plan variables with defaults (e.g. dimensions to explore)
 * @param plan plan template; empty for atomic and meta skills
 * @param requiresConfirmation whether the plan is shown to the user before it runs
 * @param body Markdown method description, given to the planner model
 */
public record Skill(
        String name,
        SkillTier tier,
        String version,
        String description,
        List<String> triggers,
        List<String> tools,
        Map<String, Object> variables,
        List<PlanStep> plan,
        boolean requiresConfirmation,
        String body) {
    public Skill {
        triggers = io.staffos.common.Copies.list(triggers);
        tools = io.staffos.common.Copies.list(tools);
        variables = io.staffos.common.Copies.map(variables);
        plan = io.staffos.common.Copies.list(plan);
    }
}
