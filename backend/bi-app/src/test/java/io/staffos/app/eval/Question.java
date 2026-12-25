package io.staffos.app.eval;

import java.io.InputStream;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** One labelled question of {@code eval/questions.yaml}; the file explains each field. */
record Question(
        String id,
        String group,
        String q,
        @Nullable String as,
        @Nullable List<String> after,
        @Nullable List<String> limit,
        @Nullable String model,
        @Nullable Answer answer,
        @Nullable Ask ask,
        @Nullable Ask refuse,
        @Nullable String route,
        @Nullable Window window,
        @Nullable List<String> hidden,
        @Nullable Map<String, List<String>> only,
        @Nullable String known) {

    /** The query expected behind an answer; conditions left out must not be there. */
    record Answer(
            List<String> m,
            @Nullable List<String> by,
            @Nullable Map<String, List<String>> where,
            @Nullable Map<String, List<String>> not,
            @Nullable String range,
            @Nullable Integer n,
            @Nullable LocalDate start,
            @Nullable LocalDate end,
            @Nullable String grain,
            @Nullable String compare,
            @Nullable String top,
            boolean asc,
            boolean having,
            @Nullable String calc,
            @Nullable List<String> limits,
            @Nullable String rank,
            @Nullable String days,
            @Nullable String base) {}

    /** What a clarification or refusal has to offer and say. */
    record Ask(@Nullable String first, @Nullable String says) {}

    /** The period and comparison of an attribution plan, written like in {@link Answer}. */
    record Window(
            @Nullable String range,
            @Nullable Integer n,
            @Nullable LocalDate start,
            @Nullable LocalDate end,
            @Nullable String compare) {}

    private record File(List<Question> questions) {}

    /** Every question; a misspelled field fails the load. */
    static List<Question> load() throws java.io.IOException {
        var yaml =
                YAMLMapper.builder()
                        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                        .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
                        .build();
        try (InputStream in =
                Objects.requireNonNull(
                        Question.class.getResourceAsStream("/eval/questions.yaml"))) {
            return yaml.readValue(in, new TypeReference<File>() {}).questions();
        }
    }

    static <T> List<T> orEmpty(@Nullable List<T> list) {
        return list == null ? List.of() : list;
    }
}
