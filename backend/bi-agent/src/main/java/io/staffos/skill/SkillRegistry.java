package io.staffos.skill;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * The skill library. Loads {@code skills/<tier>/<name>/SKILL.md} from the classpath and checks that
 * the library is consistent: unique names, tier matches the folder, every tool exists, plan steps
 * reference earlier steps only and form no cycle.
 */
public final class SkillRegistry {
    private final Map<String, Skill> skills;

    public SkillRegistry(Collection<Skill> skills, ToolRegistry tools) {
        Map<String, Skill> byName = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        for (Skill s : skills) {
            if (byName.put(s.name(), s) != null) {
                problems.add(s.name() + ": duplicate skill name");
            }
            problems.addAll(check(s, tools));
        }
        if (!problems.isEmpty()) {
            throw new BiException(
                    ErrorCode.INVALID_QUERY,
                    "Skill library is inconsistent",
                    Map.of("problems", problems));
        }
        this.skills = io.staffos.common.Copies.map(byName);
    }

    /** Loads every SKILL.md under {@code classpath*:skills/}. */
    public static List<Skill> loadClasspath() {
        SkillLoader loader = new SkillLoader();
        List<Skill> out = new ArrayList<>();
        try {
            Resource[] found =
                    new PathMatchingResourcePatternResolver()
                            .getResources("classpath*:skills/**/SKILL.md");
            for (Resource r : found) {
                String path = r.getURL().toString();
                Skill s = loader.parse(r.getContentAsString(StandardCharsets.UTF_8), path);
                String tierFolder =
                        "/skills/"
                                + s.tier().name().toLowerCase(Locale.ROOT)
                                + "/"
                                + s.name()
                                + "/";
                if (!path.contains(tierFolder)) {
                    throw new BiException(
                            ErrorCode.INVALID_QUERY,
                            "Skill " + s.name() + " must live under " + tierFolder);
                }
                out.add(s);
            }
        } catch (IOException e) {
            throw new BiException(ErrorCode.INTERNAL, "Cannot read skills", e);
        }
        return out;
    }

    private static List<String> check(Skill s, ToolRegistry tools) {
        List<String> problems = new ArrayList<>();
        for (String t : s.tools()) {
            if (tools.tool(t).isEmpty()) {
                problems.add(s.name() + ": unknown tool " + t);
            }
        }
        Set<String> seen = new HashSet<>();
        for (PlanStep step : s.plan()) {
            if (!s.tools().contains(step.tool())) {
                problems.add(
                        s.name()
                                + "/"
                                + step.id()
                                + ": tool "
                                + step.tool()
                                + " is not declared in tools");
            }
            for (String dep : step.dependsOn()) {
                if (!seen.contains(dep)) {
                    problems.add(
                            s.name()
                                    + "/"
                                    + step.id()
                                    + ": depends on "
                                    + dep
                                    + " which is not an earlier step");
                }
            }
            if (step.forEach() != null && !s.variables().containsKey(step.forEach())) {
                problems.add(
                        s.name()
                                + "/"
                                + step.id()
                                + ": forEach variable "
                                + step.forEach()
                                + " is not declared");
            }
            if (!seen.add(step.id())) {
                problems.add(s.name() + "/" + step.id() + ": duplicate step id");
            }
        }
        return problems;
    }

    public Optional<Skill> skill(String name) {
        return Optional.ofNullable(skills.get(name));
    }

    public Collection<Skill> skills() {
        return skills.values();
    }

    /** Scenario skills whose triggers occur in the text, best (longest trigger) first. */
    public List<Skill> match(String text, SkillTier tier) {
        String t = text.toLowerCase(Locale.ROOT);
        List<Map.Entry<Skill, Integer>> hits = new ArrayList<>();
        for (Skill s : skills.values()) {
            if (s.tier() != tier) {
                continue;
            }
            int best = 0;
            for (String trigger : s.triggers()) {
                if (t.contains(trigger.toLowerCase(Locale.ROOT))) {
                    best = Math.max(best, trigger.length());
                }
            }
            if (best > 0) {
                hits.add(Map.entry(s, best));
            }
        }
        hits.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        return hits.stream().map(Map.Entry::getKey).toList();
    }
}
