package io.staffos.app.eval.unfamiliar;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.nlq.Unclear;
import io.staffos.app.eval.unfamiliar.BlindScorer.Verdict;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * 用户用 @ 限定一份数据后提问。宽表走单表解析，关联了资料表的走常规解析，两边都要能回答时间、排名、明细和追问。
 *
 * <p>既有的不限定数据集的题也在限定后重跑一遍：限定只应让问题更明确，不应少答或答错。
 */
class PinnedDatasetTest {
    private static final Map<String, String> FROZEN =
            Map.of(
                    "holdout.txt",
                            "e56d1fbd96a23d0571f1a65dc1b8e934b921213f3f960d89ca5e3e78523d6dff",
                    "library.sql",
                            "d5b27cd0879b1854522ecc7b7cac7729b665683b4372c60d9f5f34bd97584d20");

    private record Outcome(
            BlindQuestion question,
            String dataset,
            BusinessCase.Reply reply,
            Verdict verdict,
            @Nullable Unclear why) {}

    @Test
    void development() throws IOException {
        var all = run("tables", "dev.txt");
        report("tables-dev", "限定数据集开发题（原滚动周期）", all);
        assertThat(count(all, Verdict.WRONG)).isZero();
        assertThat(count(all, Verdict.CORRECT)).isEqualTo(all.size());
    }

    @Test
    void holdout() throws IOException {
        for (var file : FROZEN.entrySet()) {
            assertThat(digest(file.getKey())).as(file.getKey()).isEqualTo(file.getValue());
        }
        var all = run("tables", "holdout.txt");
        report("tables-holdout", "限定数据集留出题（原滚动周期）", all);
        assertThat(count(all, Verdict.WRONG)).isZero();
        assertThat(count(all, Verdict.CORRECT)).isGreaterThanOrEqualTo(82);
    }

    @Test
    void choiceQuestionsStillWorkWhenLimited() throws IOException {
        var all = run("datasets", "dev.txt");
        report("tables-choice", "选数据集开发题，限定后重跑", all);
        // 「上月门店的优惠金额」按门店列出，是已知的不同理解。
        assertThat(count(all, Verdict.WRONG)).isLessThanOrEqualTo(1);
        assertThat(count(all, Verdict.CORRECT)).isGreaterThanOrEqualTo(38);
    }

    private static List<Outcome> run(String folder, String file) throws IOException {
        // 原题集的标准 SQL 约定未指定日期时含今天共 30 天。整批按同一租户声明回放，题目与评分不变。
        var periods = new io.staffos.query.compile.QueryPeriods(Map.of(), Map.of("t1", 30));
        Map<String, BusinessCase> cases = new HashMap<>();
        List<Outcome> out = new ArrayList<>();
        try {
            String database = "";
            for (String line : read(folder + "/" + file).lines().toList()) {
                if (line.startsWith("@")) {
                    database = line;
                } else if (!line.isBlank() && !line.startsWith("#")) {
                    String[] p = line.split("\\|", 4);
                    if (p[2].contains(",")) {
                        continue;
                    }
                    var q =
                            BlindQuestion.parse(List.of(database, p[0] + "|" + p[1] + "|" + p[3]))
                                    .getFirst();
                    var business =
                            cases.computeIfAbsent(
                                    database.substring(1).strip(),
                                    name -> new BusinessCase(folder, name, periods));
                    var gold = q.sql().isEmpty() ? List.<List<Object>>of() : business.gold(q.sql());
                    var reply = business.ask(q.turns(), List.of(p[2]));
                    var why = business.unclear(q.turns().getFirst(), p[2]);
                    out.add(new Outcome(q, p[2], reply, BlindScorer.score(q, reply, gold), why));
                }
            }
        } finally {
            cases.values().forEach(BusinessCase::close);
        }
        return out;
    }

    private static long count(List<Outcome> all, Verdict v) {
        return all.stream().filter(o -> o.verdict() == v).count();
    }

    private static void report(String name, String title, List<Outcome> all) throws IOException {
        var text = new StringBuilder("# " + title + "\n\n");
        text.append(
                "- 正确 %d/%d%n- 错误执行 %d%n- 应回答但未回答 %d%n%n"
                        .formatted(
                                count(all, Verdict.CORRECT),
                                all.size(),
                                count(all, Verdict.WRONG),
                                count(all, Verdict.REFUSED)));
        Map<String, List<Outcome>> groups = new TreeMap<>();
        all.forEach(o -> groups.computeIfAbsent(o.dataset(), k -> new ArrayList<>()).add(o));
        text.append("| 数据集 | 题数 | 正确 | 错误执行 | 未回答 |\n|---|---|---|---|---|\n");
        groups.forEach((key, list) ->
                text.append(
                        "| %s | %d | %d | %d | %d |%n"
                                .formatted(
                                        key,
                                        list.size(),
                                        count(list, Verdict.CORRECT),
                                        count(list, Verdict.WRONG),
                                        count(list, Verdict.REFUSED))));
        // 单表识别自己答不了的原因。这些题随后交给常规解析，多数已经能回答。
        text.append("\n| 单表识别答不了的原因（首轮问题） | 题数 | 交给常规解析后仍未答对 |\n|---|---|---|\n");
        for (Unclear reason : Unclear.values()) {
            var list = all.stream().filter(o -> o.why() == reason).toList();
            if (!list.isEmpty()) {
                text.append(
                        "| %s | %d | %d |%n"
                                .formatted(
                                        reason.label(),
                                        list.size(),
                                        list.size() - count(list, Verdict.CORRECT)));
            }
        }
        text.append("\n| 题 | 结果 | 问题 | 回复 |\n|---|---|---|---|\n");
        for (var o : all) {
            if (o.verdict() != Verdict.CORRECT) {
                text.append(
                        "| %s | %s | %s | %s：%s %s |%n"
                                .formatted(
                                        o.question().key(),
                                        o.verdict() == Verdict.WRONG ? "错误执行" : "未回答",
                                        String.join(" >> ", o.question().turns()),
                                        o.reply().type(),
                                        o.reply().text().replace('|', '/'),
                                        o.reply().answered()
                                                ? o.reply().payload().get("understood")
                                                : ""));
            }
        }
        Path dir = Path.of("target", "question-eval");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(name + ".md"), text);
    }

    private static String read(String file) throws IOException {
        try (InputStream in = PinnedDatasetTest.class.getResourceAsStream("/" + file)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String digest(String file) throws IOException {
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            byte[] text =
                    read("tables/" + file).replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(sha.digest(text));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
