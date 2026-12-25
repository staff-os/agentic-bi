package io.staffos.skill;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** Parses SKILL.md documents: {@code ---} YAML front matter {@code ---} then Markdown. */
public final class SkillLoader {
    private static final Pattern FRONT_MATTER =
            Pattern.compile("\\A---\\R(.*?)\\R---\\R?(.*)\\z", Pattern.DOTALL);
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{1,63}");
    private static final Pattern VERSION = Pattern.compile("\\d+\\.\\d+\\.\\d+");

    private final YAMLMapper yaml =
            YAMLMapper.builder()
                    .enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
                    .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .build();

    /** Front matter fields. */
    record FrontMatter(
            String name,
            SkillTier tier,
            String version,
            String description,
            List<String> triggers,
            List<String> tools,
            Map<String, Object> variables,
            List<PlanStep> plan,
            Boolean requiresConfirmation) {}

    /** Parses one document; {@code source} names it in errors. */
    public Skill parse(String text, String source) {
        Matcher m = FRONT_MATTER.matcher(text.replace("\r\n", "\n"));
        if (!m.matches()) {
            throw invalid(source, "missing YAML front matter between --- lines");
        }
        FrontMatter fm;
        try {
            fm = yaml.readValue(m.group(1), FrontMatter.class);
        } catch (JacksonException e) {
            throw invalid(source, e.getOriginalMessage());
        }
        if (fm.name() == null || !NAME.matcher(fm.name()).matches()) {
            throw invalid(source, "name must be lowercase words joined by '-'");
        }
        if (fm.tier() == null) {
            throw invalid(source, "tier is required");
        }
        if (fm.version() == null || !VERSION.matcher(fm.version()).matches()) {
            throw invalid(source, "version must be MAJOR.MINOR.PATCH");
        }
        if (fm.description() == null || fm.description().isBlank()) {
            throw invalid(source, "description is required");
        }
        Skill skill =
                new Skill(
                        fm.name(),
                        fm.tier(),
                        fm.version(),
                        fm.description().strip(),
                        fm.triggers(),
                        fm.tools(),
                        fm.variables(),
                        fm.plan(),
                        Boolean.TRUE.equals(fm.requiresConfirmation()),
                        m.group(2).strip());
        if (skill.tier() == SkillTier.SCENARIO && skill.plan().isEmpty()) {
            throw invalid(source, "scenario skills need a plan template");
        }
        return skill;
    }

    private static BiException invalid(String source, String why) {
        return new BiException(
                ErrorCode.INVALID_QUERY,
                "Skill " + source + ": " + why,
                Map.of("source", source.toLowerCase(Locale.ROOT)));
    }
}
