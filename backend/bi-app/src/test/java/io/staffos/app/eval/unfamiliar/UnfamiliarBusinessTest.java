package io.staffos.app.eval.unfamiliar;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.app.eval.unfamiliar.BlindScorer.Verdict;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 陌生业务评测。平台只连接数据库并采用自动建模建议，用户不限定数据集，标准答案由原始表直接算出。
 *
 * <p>开发题可以反复调试；盲测题在功能实现之前写定，摘要不得改动。
 */
class UnfamiliarBusinessTest {
    private static final Map<String, String> FROZEN =
            Map.of(
                    "holdout.txt",
                            "0d4839717d7c1fd4b0a89940e5bf5f3d18cb1c9af98bdc01d523850f73d9cef9",
                    "logistics.sql",
                            "af9b1d36b3957292e36e26c0f6b964a0570e70f3caa785b859990cea1210c03e",
                    "hospital.sql",
                            "e7faf3199548f5c1dd867381122052924b73c6b5d3cb551692c8e26237213dca",
                    "factory.sql",
                            "50e004d6da10d8d7a09ab1e69140c27f27f1bf2161f458610df8db5e4c6fdbf1",
                    "contracts.sql",
                            "07c3b8bef612811b53578266672fb0d2f913f60aa3100f21015fc8f509dbd046");

    /** 首轮盲测的问题修正之后新写的复测题，业务库也是新的。 */
    private static final Map<String, String> RETEST =
            Map.of(
                    "retest.txt",
                            "6e08957fac7ba7fbf9fb5984a236261516d9ad0f7c2e88344f8b485dc9354117",
                    "hotel.sql", "5b2e109ac3077315649b95fedaabf6ff96723d82312a9de13bade76e30dd7ceb",
                    "property.sql",
                            "9461b8b364872ff105e0b6c899269a9679da4d7d42edb6ba63027e1ef4b732fd");

    private record Outcome(
            BlindQuestion question,
            BusinessCase.Reply reply,
            Verdict verdict,
            List<BindingAudit> audit) {}

    @Test
    void development() throws IOException {
        var outcomes = run("dev.txt");
        report("unfamiliar-dev", "陌生业务开发题", outcomes, true);
        guard(outcomes, 60, 0);
    }

    @Test
    void holdout() throws IOException {
        frozen(FROZEN);
        var outcomes = run("holdout.txt");
        assertThat(outcomes).hasSizeGreaterThanOrEqualTo(300);
        // 默认只写汇总，避免开发时照着盲测题调整实现。
        report(
                "unfamiliar-holdout",
                "陌生业务盲测题",
                outcomes,
                Boolean.parseBoolean(System.getenv("BI_UNFAMILIAR_DETAILS")));
        // hospital/g06 第 2 至第 5 名并列，标准答案不唯一，保留为错误。
        guard(outcomes, 285, 1);
    }

    @Test
    void retest() throws IOException {
        frozen(RETEST);
        var outcomes = run("retest.txt");
        report(
                "unfamiliar-retest",
                "陌生业务复测题",
                outcomes,
                Boolean.parseBoolean(System.getenv("BI_UNFAMILIAR_DETAILS")));
        guard(outcomes, 112, 0);
    }

    /** 防止后续改动增加错误数字，或明显减少能回答的问题。 */
    private static void guard(List<Outcome> outcomes, int correct, int wrong) {
        assertThat(count(outcomes, Verdict.WRONG)).as("错误执行").isLessThanOrEqualTo(wrong);
        assertThat(count(outcomes, Verdict.CORRECT)).as("正确").isGreaterThanOrEqualTo(correct);
    }

    private static void frozen(Map<String, String> files) throws IOException {
        for (var file : files.entrySet()) {
            assertThat(digest(file.getKey())).as(file.getKey()).isEqualTo(file.getValue());
        }
    }

    private static List<Outcome> run(String file) throws IOException {
        var questions = BlindQuestion.parse(read(file).lines().toList());
        Map<String, BusinessCase> cases = new LinkedHashMap<>();
        List<Outcome> out = new ArrayList<>();
        try {
            for (var q : questions) {
                var business =
                        cases.computeIfAbsent(
                                q.key().substring(0, q.key().indexOf('/')),
                                name -> new BusinessCase(name));
                var gold = q.sql().isEmpty() ? List.<List<Object>>of() : business.gold(q.sql());
                var turns = business.conversation(q.turns(), List.of());
                var reply = turns.getLast();
                var audit = new ArrayList<BindingAudit>();
                for (int i = 0; i < turns.size(); i++) {
                    audit.add(
                            BindingAudit.check(
                                    turns.get(i), i == turns.size() - 1 ? q : null, gold));
                }
                out.add(new Outcome(q, reply, BlindScorer.score(q, reply, gold), audit));
            }
        } finally {
            cases.values().forEach(BusinessCase::close);
        }
        return out;
    }

    private static long count(List<Outcome> list, Verdict v) {
        return list.stream().filter(o -> o.verdict() == v).count();
    }

    private static void report(String name, String title, List<Outcome> all, boolean details)
            throws IOException {
        var text = new StringBuilder("# " + title + "\n\n");
        long wrong = count(all, Verdict.WRONG);
        text.append(
                "- 正确率 %.1f%%（%d/%d）%n- 错误执行率 %.1f%%（%d/%d）%n- 应回答但未回答 %d%n%n"
                        .formatted(
                                100.0 * count(all, Verdict.CORRECT) / all.size(),
                                count(all, Verdict.CORRECT),
                                all.size(),
                                100.0 * wrong / all.size(),
                                wrong,
                                all.size(),
                                count(all, Verdict.REFUSED)));
        Map<String, List<Outcome>> groups = new LinkedHashMap<>();
        BlindQuestion.categories().forEach(c -> groups.put(c, new ArrayList<>()));
        Map<String, List<Outcome>> databases = new LinkedHashMap<>();
        for (var o : all) {
            groups.get(o.question().category()).add(o);
            databases
                    .computeIfAbsent(
                            o.question().key().replaceFirst("/.*", ""),
                            ignored -> new ArrayList<>())
                    .add(o);
        }
        table(text, "分类", groups);
        table(text, "业务库", databases);
        if (details) {
            text.append("| 题 | 结果 | 问题 | 回复 |\n|---|---|---|---|\n");
            for (var o : all) {
                if (o.verdict() != Verdict.CORRECT) {
                    text.append("| ")
                            .append(o.question().key())
                            .append(" | ")
                            .append(o.verdict() == Verdict.WRONG ? "错误执行" : "未回答")
                            .append(" | ")
                            .append(String.join(" → ", o.question().turns()))
                            .append(" | ")
                            .append(o.reply().type())
                            .append("：")
                            .append(o.reply().text().replace('|', '/'))
                            .append(
                                    o.reply().answered()
                                            ? " " + o.reply().payload().get("understood")
                                            : "")
                            .append(" |\n");
                }
            }
        }
        Path dir = Path.of("target", "question-eval");
        Files.createDirectories(dir);
        var audit = new StringBuilder("id\tturn\tevent\tdatasets\tcalibers\tcheck\n");
        for (var o : all) {
            int turn = 0;
            for (var a : o.audit()) {
                audit.append(o.question().key())
                        .append('\t')
                        .append(++turn)
                        .append('\t')
                        .append(a.summary())
                        .append('\n');
            }
        }
        Files.writeString(dir.resolve(name + "-bindings.tsv"), audit);
        Files.writeString(dir.resolve(name + ".md"), text);
    }

    private static void table(StringBuilder text, String head, Map<String, List<Outcome>> groups) {
        text.append("| ").append(head).append(" | 题数 | 正确 | 错误执行 | 未回答 |\n|---|---|---|---|---|\n");
        groups.forEach((name, list) -> {
            if (!list.isEmpty()) {
                text.append(
                        "| %s | %d | %d | %d | %d |%n"
                                .formatted(
                                        name,
                                        list.size(),
                                        count(list, Verdict.CORRECT),
                                        count(list, Verdict.WRONG),
                                        count(list, Verdict.REFUSED)));
            }
        });
        text.append('\n');
    }

    private static byte[] bytes(String file) throws IOException {
        try (InputStream in =
                UnfamiliarBusinessTest.class.getResourceAsStream("/unfamiliar/" + file)) {
            return in.readAllBytes();
        }
    }

    private static String read(String file) throws IOException {
        return new String(bytes(file), StandardCharsets.UTF_8);
    }

    /** 与检出时的换行符无关。 */
    private static String digest(String file) throws IOException {
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            return HexFormat.of()
                    .formatHex(
                            sha.digest(
                                    read(file)
                                            .replace("\r\n", "\n")
                                            .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
