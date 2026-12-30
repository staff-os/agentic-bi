package io.staffos.app.intelligence;

import io.staffos.app.intelligence.BusinessExplorer.Browse;
import io.staffos.app.intelligence.BusinessExplorer.PathCard;
import io.staffos.app.intelligence.BusinessQuery.Measure;
import io.staffos.app.intelligence.BusinessQuery.Selection;
import io.staffos.app.intelligence.ObjectQuestion.Reading;
import io.staffos.common.BiException;
import io.staffos.language.Vocabulary;
import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.query.time.Today;
import io.staffos.semantic.model.SemanticModel;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 对象问数只读取当前授权目录。完整绑定之前不申请票据，不能从未解释的条件退回普通取数。 */
final class BusinessRouting {
    private BusinessRouting() {}

    record Option(String id, String label) {}

    record Result(
            String prompt,
            List<Option> options,
            @Nullable Selection selection,
            @Nullable String precision,
            @Nullable Draft draft) {

        Result select(String id) {
            if (draft == null) {
                throw ObjectQuestion.unclear();
            }
            for (int i = 0; i < options.size(); i++) {
                if (options.get(i).id().equals(id)) {
                    return draft.choose(List.of(draft.choices().get(i)), draft.observed());
                }
            }
            throw ObjectQuestion.unclear();
        }

        Result asOf(String value) {
            if (draft == null || !("DATE".equals(precision) || "TIMESTAMP".equals(precision))) {
                throw ObjectQuestion.unclear();
            }
            return draft.choose(draft.choices(), value);
        }

        @Nullable Result reply(String text) {
            if (draft == null || text.isBlank()) {
                return null;
            }
            try {
                var input = ObjectQuestion.calendar(text);
                if ("PERIOD".equals(precision)) {
                    var interval = ObjectQuestion.supplement(input, draft.clock());
                    if (interval != null) {
                        return draft.withInterval(interval);
                    }
                } else {
                    var result = draft.respond(input);
                    if (result != null) {
                        return result;
                    }
                }
                return historical(text) && !ObjectGrammar.RELATIVE.matcher(input).find()
                        ? unsupported()
                        : null;
            } catch (DateTimeException | BiException invalid) {
                return stop("无法核对补充条件，请重新说明统计时间和归属方式。");
            }
        }
    }

    private record Choice(
            String mode,
            String label,
            @Nullable PathCard path,
            Measure measure,
            String group,
            List<String> names) {}

    private record Draft(
            String session,
            List<String> datasets,
            Reading reading,
            Today clock,
            List<Choice> choices,
            @Nullable Period interval,
            @Nullable String observed) {
        Result withInterval(Period period) {
            return new Draft(session, datasets, reading, clock, choices, period, observed)
                    .resolve(reading.mode() != null);
        }

        Result choose(List<Choice> selected, @Nullable String observation) {
            return new Draft(session, datasets, reading, clock, selected, interval, observation)
                    .resolve(true);
        }

        Result resolve(boolean explicit) {
            if (choices.isEmpty()) {
                return stop("当前可用范围内无法核对所需的归属关系，请检查数据范围或联系管理员。");
            }
            if (interval == null) {
                return new Result("请补充统计时间，例如上月或完整起止日期。", List.of(), null, "PERIOD", this);
            }
            if (interval.start().isAfter(interval.end())
                    || interval.start().plusYears(10).isBefore(interval.end())) {
                return stop("请提供起止顺序正确且不超过十年的统计范围。");
            }
            if (!explicit || choices.size() > 1) {
                var options = new ArrayList<Option>();
                for (Choice choice : choices) {
                    options.add(new Option("o" + (options.size() + 1), choice.label()));
                }
                if (choices.stream().map(Choice::label).distinct().count() != choices.size()) {
                    return stop("有多条名称相同的归属关系，请在高级查询中核对。");
                }
                return new Result(
                        "不同的归属方式可能改变统计结果，请选择本次统计口径。", List.copyOf(options), null, null, this);
            }
            var chosen = choices.getFirst();
            var path = chosen.path();
            if ("AS_OF".equals(chosen.mode()) && path != null) {
                boolean timestamp = "TIMESTAMP".equals(path.precision());
                if (observed == null) {
                    return new Result(
                            timestamp ? "请指定归属观察时点，包含日期和时间。" : "请指定归属观察日期。统计范围保持不变。",
                            List.of(),
                            null,
                            timestamp ? "TIMESTAMP" : "DATE",
                            this);
                }
                if (!validDate(observed, timestamp)) {
                    return stop("观察时间无效或精度与已发布的归属关系不一致，请重新核对。");
                }
            }
            var selection =
                    new Selection(
                            session,
                            datasets,
                            List.of(chosen.measure()),
                            chosen.group(),
                            null,
                            null,
                            null,
                            observed,
                            interval.start(),
                            interval.end(),
                            path == null ? List.of() : List.of(path.ref()),
                            reading.calculation(),
                            reading.grain());
            return new Result("", List.of(), selection, null, null);
        }

        private @Nullable Result respond(String input) {
            for (var choice : choices) {
                if (Vocabulary.normalize(choice.label()).equals(input)) {
                    return choose(List.of(choice), observed);
                }
            }
            String command = ObjectGrammar.ANSWER_END.matcher(input).replaceFirst("").strip();
            if (ObjectGrammar.EVENT.matcher(command).matches()
                    || ObjectGrammar.SAME_DAY.matcher(command).matches()) {
                return byMode("AT_EVENT", null);
            }
            var qualified =
                    choices.stream()
                            .filter(c -> "AT_EVENT".equals(c.mode()))
                            .filter(c ->
                                    c.names().stream()
                                            .anyMatch(n ->
                                                    ObjectGrammar.sourceEvent(n)
                                                            .matcher(command)
                                                            .matches()))
                            .toList();
            if (!qualified.isEmpty()) {
                return choose(qualified, null);
            }
            if (ObjectGrammar.DIRECT_ANSWER.matcher(command).matches()) {
                return byMode("DIRECT", null);
            }
            if (ObjectGrammar.SPECIFIED.matcher(command).matches()) {
                return byMode("AS_OF", null);
            }
            if (ObjectGrammar.CURRENT.matcher(command).matches()
                    || Vocabulary.of("time").is("period.today", command)) {
                return byMode("AS_OF", clock.today().toString());
            }
            var at = ObjectGrammar.OBSERVED.matcher(command);
            if (at.matches() || ObjectGrammar.DATE_ANSWER.matcher(command).matches()) {
                String date = at.matches() ? at.group(1) : command;
                return byMode("AS_OF", date.replace(' ', 'T').replace('t', 'T'));
            }
            return null;
        }

        private Result byMode(String mode, @Nullable String observation) {
            var matching = choices.stream().filter(c -> mode.equals(c.mode())).toList();
            return choose(matching, observation);
        }
    }

    private static boolean validDate(String input, boolean timestamp) {
        if (!ObjectGrammar.DATE_ANSWER.matcher(Vocabulary.normalize(input)).matches()) {
            return false;
        }
        try {
            if (timestamp) {
                LocalDateTime.parse(input);
            } else {
                LocalDate.parse(input);
            }
            return true;
        } catch (DateTimeException invalid) {
            return false;
        }
    }

    private static Result unsupported() {
        return stop("无法完整核对指标、归属和全部条件，请补全问题或使用高级查询。");
    }

    private static Result stop(String prompt) {
        return new Result(prompt, List.of(), null, null, null);
    }

    /** 文字确认只能重显条件，取数必须点击当前卡片。 */
    static boolean acknowledgement(String text) {
        return Vocabulary.of("objects")
                .is("answer.accept", Vocabulary.normalize(text).replaceFirst("[。.!！]$", ""));
    }

    static boolean historical(String text) {
        String raw;
        try {
            raw = ObjectQuestion.calendar(text);
        } catch (DateTimeException invalid) {
            raw = Vocabulary.normalize(text);
        }
        String remaining = ObjectGrammar.RANGE.matcher(raw).replaceFirst(" ");
        return ObjectGrammar.EVENT.matcher(remaining).find()
                || ObjectGrammar.SPECIFIED.matcher(remaining).find()
                || ObjectGrammar.HISTORY_CUE.matcher(remaining).find()
                || ObjectGrammar.CURRENT.matcher(remaining).find()
                || ObjectGrammar.OBSERVED.matcher(remaining).find()
                || ObjectGrammar.SAME_DAY.matcher(remaining).find()
                || ObjectGrammar.QUALIFIED_DAY.matcher(remaining).find();
    }

    static @Nullable Result probe(
            String session,
            String text,
            List<String> datasets,
            Browse catalog,
            SemanticModel model,
            Today clock) {
        boolean required = historical(text);
        if (!required && catalog.paths().stream().noneMatch(BusinessRouting::temporal)) {
            return null;
        }
        try {
            var question = new ObjectQuestion(text, catalog, model, clock);
            if (!required && !question.mentionsPair()) {
                return null;
            }
            required = true;
            if (text.length() > 320) {
                return stop("对象问题请控制在 320 个字符以内，不能截断查询条件。");
            }
            var reading = question.read(true);
            if (reading.measures().isEmpty() || reading.groups().isEmpty()) {
                return unsupported();
            }
            var choices = choices(catalog, reading);
            if (reading.mode() == null
                    && reading.target() == null
                    && !historical(text)
                    && choices.stream().noneMatch(c -> c.path() != null)) {
                return null;
            }
            if (choices.size() > 12) {
                return stop("有多种可见的来源和归属路径，请限定数据范围或明确业务对象。");
            }
            return new Draft(
                            session,
                            List.copyOf(datasets),
                            reading,
                            clock,
                            List.copyOf(choices),
                            reading.interval(),
                            reading.observed())
                    .resolve(reading.mode() != null);
        } catch (BiException | DateTimeException invalid) {
            return required ? unsupported() : null;
        }
    }

    /** 同名直接维度与历史维度可能有不同的键，选择时同时绑定指标来源、分组键和路径。 */
    private static List<Choice> choices(Browse catalog, Reading reading) {
        var choices = new ArrayList<Choice>();
        for (var measure : reading.measures()) {
            var source =
                    catalog.objects().stream()
                            .filter(o -> o.ref().equals(measure.asset()))
                            .findFirst()
                            .orElseThrow(OntologyPaths::hidden);
            var names = ObjectQuestion.names(source, measure.metric());
            String suffix =
                    reading.measures().size() > 1
                            ? " · " + source.label() + " · " + source.key()
                            : "";
            if (reading.mode() == null && reading.target() == null) {
                source.groups().stream()
                        .filter(g -> reading.groups().contains(g.key()))
                        .forEach(g ->
                                choices.add(
                                        new Choice(
                                                "DIRECT",
                                                "按记录中的" + g.name() + suffix,
                                                null,
                                                measure,
                                                g.key(),
                                                names)));
            }
            for (var path : catalog.paths()) {
                if (matches(reading, measure, path)) {
                    String label =
                            "AT_EVENT".equals(path.mode())
                                    ? "按发生时归属"
                                    : "TIMESTAMP".equals(path.precision()) ? "按指定时点归属" : "按指定日期归属";
                    path.groups().stream()
                            .filter(g -> reading.groups().contains(g.key()))
                            .forEach(g ->
                                    choices.add(
                                            new Choice(
                                                    path.mode(),
                                                    label + " · " + path.label() + suffix,
                                                    path,
                                                    measure,
                                                    g.key(),
                                                    names)));
                }
            }
        }
        return choices;
    }

    private static boolean matches(Reading reading, Measure measure, PathCard path) {
        return temporal(path)
                && path.source().equals(measure.asset())
                && (reading.mode() == null || path.mode().equals(reading.mode()))
                && (reading.target() == null || path.target().equals(reading.target()));
    }

    private static boolean temporal(PathCard path) {
        return "AT_EVENT".equals(path.mode()) || "AS_OF".equals(path.mode());
    }
}
