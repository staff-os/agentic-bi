package io.staffos.app.eval;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 图谱辅助问数的固定题集。除首轮候选外，还逐个点选，核对选项是否真能查出结果。 */
record GraphCases(
        String id,
        String actor,
        String dataset,
        String question,
        List<String> want,
        List<String> never,
        String says) {
    private static final String DIGEST =
            "63f3b3f3360abd2410caceeeaaf17bee46c91585ae24fb64b9c1b28c79a25d9b";

    static List<GraphCases> load() throws IOException {
        try (var in =
                Objects.requireNonNull(
                        GraphCases.class.getResourceAsStream("/eval/graph-questions.txt"))) {
            String text =
                    new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            assertThat(Hashing.sha256(text)).as("冻结题集").isEqualTo(DIGEST);
            return text.lines()
                    .filter(s -> !s.startsWith("#"))
                    .map(line -> {
                        var v = line.split("[|]", -1);
                        assertThat(v).hasSize(7);
                        return new GraphCases(
                                v[0], v[1], v[2], v[3], names(v[4]), names(v[5]), v[6]);
                    })
                    .toList();
        }
    }

    private static List<String> names(String text) {
        return text.isEmpty() ? List.of() : List.of(text.split(","));
    }

    Scope scope() {
        return switch (actor) {
            case "steward" -> DemoModel.steward("eval-steward");
            case "east" -> DemoModel.analyst("eval-east", "华东");
            case "guest" -> DemoModel.guest("eval-guest");
            default -> throw new IllegalArgumentException(actor);
        };
    }

    List<String> limits() {
        return dataset.isEmpty() ? List.of() : List.of(dataset);
    }

    /** 没有指标能满足全部条件的题，点选后应继续说明，不计入可查比例。 */
    boolean answerable() {
        return !id.startsWith("none") && !want.contains("-");
    }

    /**
     * @param type 首轮回复
     * @param options 首轮选项
     * @param shown 首轮文字和选项
     * @param answered 点选后得到结果的选项数
     */
    record Score(GraphCases q, String type, List<String> options, String shown, int answered) {
        boolean hit() {
            return q.want.contains("-")
                    || q.want.contains("*") && !options.isEmpty()
                    || options.stream().limit(3).anyMatch(q.want::contains);
        }

        boolean unusable() {
            return options.stream().anyMatch(q.never::contains);
        }

        boolean passed() {
            return "clarification".equals(type) && hit() && !unusable() && shown.contains(q.says);
        }
    }

    static void write(Map<String, List<Score>> variants, Map<String, Long> cost)
            throws IOException {
        var out = new StringBuilder("# 图谱辅助问数对照\n\n");
        out.append(
                "| 方案 | 通过 | 前三命中 | 出现不能用的选项 | 点选后能查出结果 | 建议耗时 P95 微秒 |\n"
                        + "|---|---|---|---|---|---|\n");
        variants.forEach((name, rows) -> {
            var usable = rows.stream().filter(r -> r.q.answerable()).toList();
            out.append(
                    "| %s | %d/%d | %d | %d | %d/%d | %d |%n"
                            .formatted(
                                    name,
                                    rows.stream().filter(Score::passed).count(),
                                    rows.size(),
                                    rows.stream().filter(Score::hit).count(),
                                    rows.stream().filter(Score::unusable).count(),
                                    usable.stream().mapToInt(Score::answered).sum(),
                                    usable.stream().mapToInt(r -> r.options().size()).sum(),
                                    cost.get(name)));
        });
        variants.forEach((name, rows) -> {
            out.append("\n## 未通过：").append(name).append("\n\n");
            rows.stream()
                    .filter(r -> !r.passed())
                    .forEach(r ->
                            out.append(
                                    "- `%s` %s：%s %s%n"
                                            .formatted(
                                                    r.q.id,
                                                    r.q.question,
                                                    r.type,
                                                    r.shown.replace("\n", " "))));
        });
        Path dir = Files.createDirectories(Path.of("target", "question-eval"));
        Files.writeString(dir.resolve("graph.md"), out.toString().replace("\r\n", "\n"));
    }
}
