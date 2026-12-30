package io.staffos.app.eval.unfamiliar;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.agent.DatasetChoices;
import io.staffos.agent.DatasetPicker;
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
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** 不指定数据集时选得对不对。几份数据里有意使用相同的字段名，选错数据集并给出数字计为错误执行。 */
class DatasetChoiceTest {
    private static final Map<String, String> FROZEN =
            Map.of(
                    "holdout.txt",
                            "0c1635dd41f695bd1583ae4fc3249df69a2bcf1cfabdb842ca65343053566c30",
                    "school.sql",
                            "dc5beab954bb403a25c25bb1d715eb9c0ebe404626dfa349c551d3cd3fb73a90");

    /**
     * @param datasets 应使用的数据集；多于一个时应当反问，并列出这几个
     */
    private record Labelled(BlindQuestion question, List<String> datasets) {
        boolean ask() {
            return datasets.size() > 1;
        }
    }

    /**
     * @param decision 自动选数据集的判断；原解析已经能回答、没有介入时为空
     */
    private record Outcome(
            Labelled labelled,
            BusinessCase.Reply reply,
            Verdict verdict,
            DatasetPicker.@Nullable Decision decision) {
        boolean picked() {
            return decision != null && decision.status() == DatasetPicker.Status.PICKED;
        }

        /** 应使用的数据集都在候选里，应当反问时要求列全。 */
        boolean recalled() {
            return decision != null
                    && decision.candidates().stream()
                            .limit(Math.max(3, labelled.datasets().size()))
                            .map(DatasetPicker.Candidate::key)
                            .toList()
                            .containsAll(labelled.datasets());
        }

        boolean right() {
            return !labelled.ask()
                    && picked()
                    && decision.able().getFirst().key().equals(labelled.datasets().getFirst());
        }
    }

    @Test
    void development() throws IOException {
        List<Outcome> all = run("dev.txt");
        report("datasets-dev", "选数据集开发题", all);
        assertThat(count(all, Verdict.CORRECT)).isGreaterThanOrEqualTo(46);
        guard(all);
    }

    @Test
    void holdout() throws IOException {
        for (var file : FROZEN.entrySet()) {
            assertThat(digest(file.getKey())).as(file.getKey()).isEqualTo(file.getValue());
        }
        List<Outcome> all = run("holdout.txt");
        report("datasets-holdout", "选数据集留出题", all);
        assertThat(count(all, Verdict.WRONG)).isZero();
        assertThat(count(all, Verdict.CORRECT)).isGreaterThanOrEqualTo(106);
        guard(all);
    }

    /** 前三名召回率不低于 90%，自动选用的准确率不低于 98%。 */
    private static void guard(List<Outcome> all) {
        List<Outcome> considered = all.stream().filter(o -> o.decision() != null).toList();
        long picked = considered.stream().filter(Outcome::picked).count();
        assertThat(considered.stream().filter(Outcome::recalled).count() * 100)
                .isGreaterThanOrEqualTo(considered.size() * 90L);
        assertThat(considered.stream().filter(Outcome::right).count() * 100)
                .isGreaterThanOrEqualTo(picked * 98);
    }

    private static List<Outcome> run(String file) throws IOException {
        Map<String, BusinessCase> cases = new HashMap<>();
        List<Outcome> out = new ArrayList<>();
        List<DatasetPicker.Decision> seen = new ArrayList<>();
        try {
            for (Labelled l : parse(read(file).lines().toList())) {
                var q = l.question();
                var business =
                        cases.computeIfAbsent(
                                q.key().substring(0, q.key().indexOf('/')), n -> open(n, seen));
                seen.clear();
                var reply = business.ask(q.turns());
                out.add(
                        new Outcome(
                                l,
                                reply,
                                score(l, reply, business),
                                seen.isEmpty() ? null : seen.getLast()));
            }
        } finally {
            cases.values().forEach(BusinessCase::close);
        }
        return out;
    }

    private static BusinessCase open(String name, List<DatasetPicker.Decision> seen) {
        var business = new BusinessCase("datasets", name);
        business.choosing(DatasetChoices.Mode.ACTIVE, seen);
        return business;
    }

    private static Verdict score(Labelled l, BusinessCase.Reply reply, BusinessCase business) {
        if (!l.ask()) {
            String sql = l.question().sql();
            return BlindScorer.score(
                    l.question(), reply, sql.isEmpty() ? List.of() : business.gold(sql));
        }
        if (reply.answered()) {
            return Verdict.WRONG;
        }
        String options = String.valueOf(reply.payload().get("options"));
        return l.datasets().stream().allMatch(options::contains)
                ? Verdict.CORRECT
                : Verdict.REFUSED;
    }

    private static List<Labelled> parse(List<String> lines) {
        List<Labelled> out = new ArrayList<>();
        String database = "";
        for (String line : lines) {
            if (line.startsWith("@")) {
                database = line;
            } else if (!line.isBlank() && !line.startsWith("#")) {
                String[] p = line.split("\\|", 4);
                out.add(
                        new Labelled(
                                BlindQuestion.parse(
                                                List.of(database, p[0] + "|" + p[1] + "|" + p[3]))
                                        .getFirst(),
                                List.of(p[2].split(","))));
            }
        }
        return out;
    }

    private static long count(List<Outcome> all, Verdict v) {
        return all.stream().filter(o -> o.verdict() == v).count();
    }

    private static void report(String name, String title, List<Outcome> all) throws IOException {
        var text = new StringBuilder("# " + title + "\n\n");
        text.append(
                "- 正确 %d/%d%n- 错误执行 %d%n- 未回答，或反问时没有列全数据集 %d%n%n"
                        .formatted(
                                count(all, Verdict.CORRECT),
                                all.size(),
                                count(all, Verdict.WRONG),
                                count(all, Verdict.REFUSED)));
        List<Outcome> considered = all.stream().filter(o -> o.decision() != null).toList();
        long picked = considered.stream().filter(Outcome::picked).count();
        text.append(
                "- 介入 %d 题，前三名包含应选数据集 %d%n- 自动选用 %d 次，选对 %d%n%n"
                        .formatted(
                                considered.size(),
                                considered.stream().filter(Outcome::recalled).count(),
                                picked,
                                considered.stream().filter(Outcome::right).count()));
        long incomplete =
                considered.stream()
                        .filter(o -> o.decision().status() == DatasetPicker.Status.INCOMPLETE)
                        .count();
        long mismatches =
                all.stream()
                        .filter(o -> o.reply().answered() && !o.labelled().ask())
                        .filter(o ->
                                !BindingAudit.sameSources(
                                        o.labelled().datasets(),
                                        o.reply().result().lineage().datasets()))
                        .count();
        text.append(
                "- 未介入 %d，候选未核完 %d，实际血缘与预期来源不符 %d\n\n"
                        .formatted(all.size() - considered.size(), incomplete, mismatches));
        text.append("| 题 | 结果 | 问题 | 应选 | 回复 |\n|---|---|---|---|---|\n");
        for (var o : all) {
            if (o.verdict() != Verdict.CORRECT) {
                text.append(
                        "| %s | %s | %s | %s | %s：%s %s |%n"
                                .formatted(
                                        o.labelled().question().key(),
                                        o.verdict() == Verdict.WRONG ? "错误执行" : "未回答",
                                        o.labelled().question().turns().getFirst(),
                                        String.join("、", o.labelled().datasets()),
                                        o.reply().type(),
                                        o.reply().text().replace('|', '/'),
                                        o.reply().answered()
                                                ? o.reply().payload().get("understood")
                                                : o.reply().payload().get("options")));
            }
        }
        Path dir = Path.of("target", "question-eval");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(name + ".md"), text);
    }

    private static String read(String file) throws IOException {
        try (InputStream in = DatasetChoiceTest.class.getResourceAsStream("/datasets/" + file)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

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
