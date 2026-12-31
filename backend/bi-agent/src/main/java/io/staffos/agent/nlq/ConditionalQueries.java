package io.staffos.agent.nlq;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 已发布单源口径的组合条件问数。先读完整要求，再根据授权验证成员；不执行最终查询。 */
public final class ConditionalQueries {
    private static final Vocabulary TERMS = Vocabulary.of("conditions");
    private static final Vocabulary QUERY = Vocabulary.of("query");
    private static final Vocabulary TIME = Vocabulary.of("time");
    private static final Pattern MEMBERS =
            pattern(
                    TERMS.words("route.marker"),
                    Vocabulary.boundary(TERMS.rxGroup("clause")),
                    TERMS.words("filter.exclude"));
    private static final Pattern MULTIPLE =
            pattern(TERMS.words("join.and"), TERMS.words("join.or"), "、");
    private static final Pattern LIST =
            pattern(
                    TERMS.words("member.in") + " *\\(",
                    TERMS.words("route.collection"),
                    TERMS.rx("member.is") + "[^,]{1,30}、",
                    "、[^,]{1,20},");
    private static final Pattern NAMED =
            pattern(
                    "%s.{1,32}, *%s"
                            .formatted(
                                    QUERY.rx("predicate.positive"), TERMS.words("filter.exclude")));
    private static final Pattern TEMPORAL = pattern(Vocabulary.boundary(TIME.rxGroup("grain")));
    private static final Pattern FORBIDDEN =
            pattern(QUERY.words("stop"), TERMS.words("ask.deny"), "[@#;{}]|--|/\\*");

    // 既有比较、排名和简单条件保留原有解析路径。
    private static final Pattern EXISTING =
            pattern(
                    TERMS.words("guard.existing"),
                    TIME.words("comparison.start"),
                    Vocabulary.boundary(TIME.rxGroup("compare")));
    private static final Pattern SORTED =
            pattern(
                    TERMS.words("guard.sorted"),
                    "%s%s?(?:[0-9]|%s){1,3}%s"
                            .formatted(
                                    TERMS.rx("guard.rank"),
                                    TERMS.rx("link.of"),
                                    TERMS.rx("number.digit"),
                                    TERMS.rx("number.entity")));
    private static final Pattern EXPLICIT_ROWS =
            pattern(TERMS.words("scope.row"), Vocabulary.boundary(TERMS.rxGroup("clause")));

    private ConditionalQueries() {}

    private static Pattern pattern(String... forms) {
        return Pattern.compile(
                String.join("|", forms), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static boolean existing(String input) {
        return EXISTING.matcher(input).find()
                || SORTED.matcher(input).find() && !EXPLICIT_ROWS.matcher(input).find();
    }

    /** 独立的时间粒度、单独排除或比较沿用现有路径。明确数值门槛不可因新解析失败而丢失。 */
    public static boolean required(String text) {
        if (text.length() > 2000) {
            return false;
        }
        var input = NormalizedText.of(text).text();
        return !existing(input) && ConditionalLimits.ORDERED.matcher(input).find();
    }

    /** 其他解析给出的查询是否保留了原句里的每一个数值门槛。 */
    public static boolean keepsLimits(String text, ParseOutcome.Understood answer) {
        if (text.length() > 2000) {
            return false;
        }
        var limits = ConditionalLimits.ORDERED.matcher(NormalizedText.of(text).text());
        var frame = answer.frame();
        long asked = limits.results().count();
        return asked > 0 && asked == frame.thresholds().size() + frame.extra().rows().size();
    }

    public static boolean route(String text) {
        if (text.length() > 2000) {
            return false;
        }
        var input = NormalizedText.of(text).text();
        if (existing(input)) {
            return false;
        }
        if (ConditionalLimits.ORDERED.matcher(input).find()
                || LIST.matcher(input).find()
                || NAMED.matcher(input).find()) {
            return true;
        }
        var members = MEMBERS.matcher(input);
        return members.find()
                && (members.find()
                        || MULTIPLE.matcher(input).find()
                        || TEMPORAL.matcher(input).find());
    }

    public static @Nullable ParseOutcome parse(
            String text,
            SemanticModel limited,
            Scope scope,
            Turn turn,
            QueryService queries,
            MultilingualQueries.Mode mode) {
        if (mode == MultilingualQueries.Mode.OFF || turn.choice() != null || !route(text)) {
            return null;
        }
        String original =
                NormalizedText.of(text).text().strip().replaceFirst("[?.!。]$", "").strip();
        if (original.length() > 240 || FORBIDDEN.matcher(original).find()) {
            return clarify(text, "无法确认取数范围和条件，未执行查询。");
        }
        try {
            var catalog = new LanguageCatalog(limited.forTenant(scope.tenant()), scope, true);
            var input = LanguageInput.read(text);
            var window = period(input.text(), queries, catalog);
            if (window == null || window.range() == null || window.comparison() != null) {
                return clarify(text, "请提供明确的单一时间范围，组合条件暂不同时更改对照期。");
            }
            var parts = ConditionalText.split(window.remaining());
            var output = ConditionalText.output(parts, catalog);
            if (output == null) {
                return clarify(text, "请指出唯一的统计指标，并把筛选条件与输出指标分开说明。");
            }
            var answer =
                    bind(
                            parts,
                            output,
                            window,
                            catalog,
                            queries,
                            mode == MultilingualQueries.Mode.ACTIVE,
                            input);
            if (answer != null) {
                return answer;
            }
        } catch (BiException | IllegalArgumentException invalid) {
            return clarify(text, "无法按当前授权和发布口径核实所有条件，请重新确认数据范围。");
        }
        return clarify(text, "请分别说明每条记录的筛选、汇总后的门槛和分组，核对字段单位、成员和排除范围。");
    }

    private static ParseOutcome.Clarify clarify(String text, String reason) {
        return new ParseOutcome.Clarify(reason, "revise", text, List.of());
    }

    private static @Nullable LanguageWindow period(
            String original, QueryService queries, LanguageCatalog catalog) {
        var day = Day.plain(queries.today());
        var window = LanguageWindow.read(original, day.date(), catalog);
        if (window == null || window.range() != null) {
            return window;
        }
        var dates = CalendarPhrases.find(window.remaining(), day);
        if (dates.size() != 1) {
            return null;
        }
        var when = dates.getFirst();
        var span = when.dates();
        if (span == null) {
            return null;
        }
        String body =
                window.remaining().substring(0, when.at())
                        + " "
                        + window.remaining().substring(when.at() + when.text().length());
        return new LanguageWindow(body, span.range(), window.comparison(), window.grain());
    }

    private static ParseOutcome.@Nullable Understood bind(
            List<ConditionalText.Part> parts,
            ConditionalText.Output output,
            LanguageWindow window,
            LanguageCatalog catalog,
            QueryService queries,
            boolean active,
            LanguageInput input) {
        var members = new ConditionalMembers(output.source(), catalog);
        var numbers = new ConditionalLimits(catalog, output);
        for (var part : parts) {
            if (part == output.part()) {
                continue;
            }
            if (ConditionalLimits.numeric(part.text())) {
                if (!numbers.add(part)) {
                    return null;
                }
            } else if (!members.add(part)) {
                return null;
            }
        }
        var request = output.request();
        if (!numbers.totals().isEmpty() && request.groups().isEmpty() && window.grain() == null
                || request.rank() != null && request.groups().isEmpty()
                || request.groups().stream().distinct().count() != request.groups().size()) {
            return null;
        }
        if (!members.verify(queries, active, input)) {
            return null;
        }
        var rank = request.rank();
        var range = java.util.Objects.requireNonNull(window.range());
        var frame =
                new QuestionFrame(
                        List.of(output.metric()),
                        request.groups(),
                        members.included(),
                        members.excluded(),
                        numbers.totals(),
                        Dates.of(range),
                        range.relative(),
                        range.n(),
                        window.grain(),
                        null,
                        null,
                        rank == null || rank.count() == 0 ? null : rank.count(),
                        rank != null && rank.ascending(),
                        null,
                        List.of(),
                        Extra.NONE.withRows(numbers.rows()));
        if (rank != null && rank.count() == 0) {
            frame = frame.sortedByValue(rank.ascending());
        }
        return checked(frame, rank, catalog, queries, active);
    }

    /** 检查有损重放、隐式排序变动及冲突。影子试验只对照结构，不发起编译或数据访问。 */
    private static ParseOutcome.@Nullable Understood checked(
            QuestionFrame frame,
            LanguageRequest.@Nullable Rank rank,
            LanguageCatalog catalog,
            QueryService queries,
            boolean active) {
        var q = frame.toQuery();
        var replay = QuestionFrame.fromMap(frame.toMap());
        if (replay == null
                || !q.equals(replay.toQuery())
                || FilterConflict.impossible(q.filters())
                || rank != null
                        && (q.orderBy().size() != 1
                                || q.orderBy().getFirst().desc() == rank.ascending())) {
            return null;
        }
        if (active) {
            queries.compile(q, catalog.model(), catalog.scope());
        }
        return new ParseOutcome.Understood(
                q,
                frame.withUnderstood(FrameText.understood(frame, catalog.model())),
                "conditional",
                null,
                "组合条件");
    }
}
