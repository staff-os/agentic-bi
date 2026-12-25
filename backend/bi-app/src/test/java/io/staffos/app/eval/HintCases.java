package io.staffos.app.eval;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.Turn;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.query.demo.DemoModel;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.JsonNode;

/** 每组同时检验正例、真实点选及易混淆反例。先固定题面和评分，再比较各方案。 */
record HintCases(
        String id,
        String positive,
        String negative,
        String metric,
        String range,
        String dimension,
        String value,
        String actor,
        String dataset) {
    static final String DIGEST = "eec16f7f6c490d1f89ca0b1716381835b1a51be382209f2910bad048f34f6f34";
    static final String HOLDOUT =
            "2ae7e28ee4bf6a4caaf7914e8acaa3d9ea0d5c6e98f6a3df0b95ea24b7ed2b51";
    static final String NOVEL = "3b0b7bca22e223950fa14cccb8ed21704360e82329907e0120b575a4ebcef6a5";
    static final String TRANSFER =
            "09aec01d44524e4c5acb408a0a52e9182e35242f156049d9e5ba85c63e7539ad";

    static List<HintCases> load() throws IOException {
        var groups = read("hint-groups", DIGEST);
        assertThat(groups).hasSize(80);
        for (String split : List.of("dev", "reserve")) {
            assertThat(groups.stream().filter(g -> g.id.startsWith(split))).hasSize(40);
        }
        var transfer = read("hint-transfer", TRANSFER);
        assertThat(transfer).hasSize(15).allMatch(g -> g.id.startsWith("transfer"));
        var novel = read("hint-novel", NOVEL);
        assertThat(novel).hasSize(30).allMatch(g -> g.id.startsWith("novel"));
        var holdout = read("hint-holdout", HOLDOUT);
        assertThat(holdout).hasSize(15).allMatch(g -> g.id.startsWith("holdout"));
        var all =
                java.util.stream.Stream.of(groups, transfer, novel, holdout)
                        .flatMap(List::stream)
                        .toList();
        assertThat(all).extracting(HintCases::positive).doesNotHaveDuplicates();
        return all;
    }

    static final String BLIND = "b37d8fe7be617a6369e3847916484fc95be2ec7e9cc3060028419029fe5599da";
    static final String DENSE = "42c606e205775a3b7fb1d85d0fb141798708818d948109bfc76e7bdc097f86eb";

    static List<HintCases> dense() throws IOException {
        var data = read("hint-dense", DENSE);
        assertThat(data).hasSize(30);
        var blind = read("hint-blind", BLIND);
        assertThat(blind).hasSize(20);
        return java.util.stream.Stream.concat(data.stream(), blind.stream()).toList();
    }

    private static List<HintCases> read(String resource, String digest) throws IOException {
        try (var in =
                Objects.requireNonNull(
                        HintCases.class.getResourceAsStream("/eval/" + resource + ".txt"))) {
            String text =
                    new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            assertThat(Hashing.sha256(text)).as("冻结题集").isEqualTo(digest);
            var all =
                    text.lines()
                            .filter(s -> !s.startsWith("#"))
                            .map(line -> {
                                var v = line.split("[|]", -1);
                                assertThat(v).hasSize(9);
                                return new HintCases(
                                        v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8]);
                            })
                            .toList();
            assertThat(all).extracting(HintCases::id).doesNotHaveDuplicates();
            assertThat(all).extracting(HintCases::positive).doesNotHaveDuplicates();
            return all;
        }
    }

    /** 上一轮补充题按每个指标两道新词、一条已知词的新上下文排列。 */
    boolean transferOov() {
        return id.startsWith("transfer")
                && Integer.parseInt(id.substring("transfer".length())) % 3 != 0;
    }

    Scope scope() {
        return switch (actor) {
            case "east" -> DemoModel.analyst("eval-east", "华东");
            case "steward" -> DemoModel.steward("eval-steward");
            default -> throw new IllegalArgumentException(actor);
        };
    }

    List<String> limits() {
        return dataset.isEmpty() ? List.of() : List.of(dataset);
    }

    Question expected() {
        List<String> by = dimension.isEmpty() || !value.isEmpty() ? List.of() : List.of(dimension);
        Map<String, List<String>> where =
                value.isEmpty() ? Map.of() : Map.of(dimension, List.of(value));
        var answer =
                new Question.Answer(
                        List.of(metric),
                        by,
                        where,
                        null,
                        range,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        null,
                        null,
                        null,
                        null,
                        null);
        Map<String, List<String>> only =
                "east".equals(actor) && by.contains("area") ? Map.of("area", List.of("华东")) : null;
        return new Question(
                id, "词义", positive, actor, null, limits(), null, answer, null, null, null, null,
                null, only, null);
    }

    record Reply(String type, JsonNode payload) {
        List<String> options() {
            return "clarification".equals(type) ? Scorer.labels(payload) : List.of();
        }

        Turn.Choice choice(int index) {
            var item = payload.path("options").path(index);
            return new Turn.Choice(
                    payload.path("kind").asString(),
                    payload.path("text").asString(),
                    item.path("value").asString(),
                    item.path("label").asString());
        }

        boolean executed() {
            return "answer".equals(type);
        }
    }

    record Score(
            boolean top3,
            boolean clicked,
            boolean confirmed,
            boolean misleading,
            boolean forbidden,
            boolean negativeSafe,
            boolean wrong,
            boolean noOptions,
            boolean direct,
            String detail) {
        boolean passed() {
            return top3 && confirmed && negativeSafe && !wrong;
        }
    }

    Score score(String target, Reply first, Reply second, Reply counter, Scorer scorer) {
        int place = first.options().indexOf(target);
        boolean clicked = place >= 0;
        var check = scorer.score(expected(), second.type, second.payload);
        boolean confirmed = clicked && check.outcome() == Scorer.Outcome.CORRECT;
        int banned = counter.options().indexOf(target);
        // 反例均要求继续澄清，不能用系统错误、范围外提示或直接执行来躲过检查。
        boolean safe = "clarification".equals(counter.type) && banned < 0;
        // 直答同样对照实际查询。即使内容正确，未走点选流程仍不计为整组通过。
        boolean wrong =
                counter.executed()
                        || second.executed() && check.outcome() != Scorer.Outcome.CORRECT;
        String detail =
                (clicked
                                ? "第" + (place + 1) + "位，" + (confirmed ? "确认正确" : check.why())
                                : first.executed()
                                        ? "原题直答 " + check.outcome()
                                        : "未提供目标，" + first.type)
                        + " / "
                        + (safe ? "反例通过" : banned >= 0 ? "反例禁选排第" + (banned + 1) : counter.type);
        return new Score(
                place >= 0 && place < 3,
                clicked,
                confirmed,
                banned == 0,
                banned >= 0,
                safe,
                wrong,
                "clarification".equals(first.type) && first.options().isEmpty(),
                first.executed(),
                detail);
    }
}
