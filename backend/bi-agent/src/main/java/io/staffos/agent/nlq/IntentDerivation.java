package io.staffos.agent.nlq;

import io.staffos.agent.nlq.IntentBindings.VerificationException;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 从原文独立提取计算要求。指标名和引号内的值不能授权新增公式或过滤条件。 */
record IntentDerivation(
        String text,
        String plain,
        List<Hit> hits,
        @Nullable QuestionFrame previous,
        Extra.@Nullable Streak streak) {
    private static final Vocabulary QUERY = Vocabulary.of("query");

    static IntentDerivation read(
            String question, SemanticModel model, Scope scope, @Nullable QuestionFrame previous) {
        String text = LanguageInput.read(question).text();
        var hits = new SemanticSearch().mentions(model, text, scope);
        String plain = text;
        for (var hit : hits) {
            if (hit.kind() == Kind.METRIC) {
                plain =
                        plain.replaceAll(
                                "(?iu)" + Pattern.quote(hit.matchedText()),
                                " ".repeat(hit.matchedText().length()));
            }
        }
        var compound = Compound.read(plain);
        var expected = compound.streak();
        if (expected != null && Compound.read(compound.rest()).streak() != null) {
            throw new VerificationException("请只指定一种连续变化条件");
        }
        if (IntentFilterBinder.hasDerivedDropCue(plain) && plain.contains("连续")) {
            expected = null;
        } else if (expected == null && previous != null) {
            expected = previous.extra().streak();
        }
        return new IntentDerivation(text, compound.rest(), hits, previous, expected);
    }

    Extra.Streak requireStreak(String expr, List<String> metrics, List<String> groups) {
        if (streak == null
                || metrics.size() != 1
                || groups.isEmpty()
                || !streak.expr(metrics.getFirst()).replace(" ", "").equals(expr)) {
            throw new VerificationException("连续变化的指标、期数或方向不符合原问");
        }
        return streak;
    }

    QuestionFrame check(QuestionFrame frame, SemanticModel model, Scope scope, Day day) {
        if ((frame.calc() != null || streak != null)
                && hits.stream()
                        .anyMatch(h ->
                                h.kind() == Kind.METRIC && !frame.metrics().contains(h.key()))) {
            throw new VerificationException("派生计算的指标与原问不一致");
        }
        checkFormula(frame, model, day);
        if (QuestionFrame.AMOUNT.equals(frame.by())
                && !(previous != null
                        && previous.metrics().equals(frame.metrics())
                        && QuestionFrame.AMOUNT.equals(previous.by()))) {
            var conditions =
                    Conditions.read(
                            text,
                            TimePhrases.without(plain, day),
                            hits,
                            frame.metrics(),
                            frame.calc(),
                            null,
                            model,
                            scope);
            if (!QuestionFrame.AMOUNT.equals(conditions.rankedBy())) {
                throw new VerificationException("原问未指定按变化量排名");
            }
        }
        return checkStreak(frame, day);
    }

    private QuestionFrame checkStreak(QuestionFrame frame, Day day) {
        if (!Objects.equals(streak, frame.extra().streak())) {
            throw new VerificationException("不能省略或修改连续变化条件");
        }
        if (streak == null) {
            return frame;
        }
        if (frame.grain() != null && !streak.grain().equals(frame.grain())
                || frame.calc() != null
                || frame.compare() != null
                || frame.top() != null
                || frame.extra().days() != null
                || !frame.thresholds().isEmpty()
                || previous != null
                        && previous.extra().streak() != null
                        && !previous.metrics().equals(frame.metrics())) {
            throw new VerificationException("连续变化的指标或统计周期不一致");
        }
        var editor = frame.edit().grain(streak.grain());
        if (frame.dates() == null && frame.range() == null) {
            editor.period(Compound.periods(streak, day.date()), null, null);
        }
        return editor.build();
    }

    private void checkFormula(QuestionFrame frame, SemanticModel model, Day day) {
        if (IntentFilterBinder.hasDerivedDropCue(plain)) {
            if (frame.calc() != null) {
                throw new VerificationException("不能恢复已取消的计算");
            }
            return;
        }
        var ratio = Ratio.find(text, plain, hits, previous, day);
        var said = Calculations.read(plain, TimePhrases.without(plain, day));
        String requested = said.calc();
        if (ratio != null) {
            if (!ratio.metrics().equals(frame.metrics())
                    || ratio.apart() != null
                    || ratio.part() && !Ratio.sameUnit(frame.metrics(), model)) {
                throw new VerificationException("分子分母或计算范围与原问不一致");
            }
            requested = QuestionFrame.RATIO;
        } else if (pair(frame.metrics())) {
            requested = QuestionFrame.RATIO;
        } else if (requested == null && !said.none() && previous != null) {
            requested = previous.calc();
            if (requested != null && !previous.metrics().equals(frame.metrics())) {
                throw new VerificationException("不能将上一轮计算直接套用到其他指标");
            }
        }
        if (!Objects.equals(requested, frame.calc())) {
            throw new VerificationException("派生计算与原问或上一轮确认的公式不一致");
        }
    }

    private boolean pair(List<String> metrics) {
        var names = hits.stream().filter(h -> h.kind() == Kind.METRIC).toList();
        if (metrics.size() != 2
                || names.size() != 2
                || !names.stream().map(Hit::key).toList().containsAll(metrics)) {
            return false;
        }
        int left = names.getFirst().key().equals(metrics.getFirst()) ? 0 : 1;
        String a = Pattern.quote(names.get(left).matchedText());
        String b = Pattern.quote(names.get(1 - left).matchedText());
        String pair = "(?iu)%s\\s*%s\\s*%s";
        return Pattern.compile(pair.formatted(a, QUERY.rx("binary.pair"), b) + "的?比率")
                        .matcher(text)
                        .find()
                || Pattern.compile(pair.formatted(a, QUERY.rx("binary.divide"), b))
                        .matcher(text)
                        .find();
    }
}
