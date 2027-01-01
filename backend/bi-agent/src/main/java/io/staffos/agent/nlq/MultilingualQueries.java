package io.staffos.agent.nlq;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.query.QueryService;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.semantic.model.SemanticModel;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 按用户可见的本地术语解释多语言句式。仅返回候选，执行及历史复核仍在问数入口。 */
public final class MultilingualQueries {
    public enum Mode {
        OFF,
        SHADOW,
        ACTIVE
    }

    private static final Vocabulary QUERY = Vocabulary.of("query");
    private static final Vocabulary FOREIGN = QUERY.except("zh", "und");
    private static final Pattern SIGNAL =
            LanguageWindow.words(
                    String.join(
                            "|",
                            FOREIGN.rxGroup("request"),
                            FOREIGN.rx("group.by"),
                            FOREIGN.rx("group.edit"),
                            FOREIGN.rx("group.postfix"),
                            FOREIGN.rx("filter.exclude"),
                            FOREIGN.rx("binary.divide"),
                            FOREIGN.rx("sort.ascending"),
                            FOREIGN.rx("sort.descending"),
                            FOREIGN.rx("clear.rank"),
                            FOREIGN.rx("clear.top"),
                            FOREIGN.rx("route.extra"),
                            "(?:%s|%s) *[0-9]+"
                                    .formatted(FOREIGN.rx("rank.top"), FOREIGN.rx("rank.bottom"))));
    private static final Pattern STOP = QUERY.pattern("stop");
    private static final Pattern EDIT =
            LanguageWindow.words(
                    String.join(
                            "|",
                            QUERY.rx("request.edit"),
                            QUERY.rx("request.switch"),
                            QUERY.rx("retain.group"),
                            QUERY.rx("group.edit")));
    private static final Pattern PRIOR_LIMIT =
            LanguageWindow.words(QUERY.rx("clear.top") + " +([0-9]{1,9})");
    private static final Pattern MIXED_GROUP =
            Pattern.compile(
                    "(?iu)%s *[\\p{IsLatin}][\\p{IsLatin}\\p{M}\\p{N}_ ]{1,40}(?:%s|%s)"
                            .formatted(
                                    QUERY.words("group.by"),
                                    QUERY.rx("group.suffix"),
                                    QUERY.rx("filler")));
    private static final Pattern RESERVED = Pattern.compile("[@#;；{}]|--|/\\*|\\*/");

    private MultilingualQueries() {}

    /** 句式命中不证明能查询，不允许拿分类结果授予取数权限。 */
    public static boolean route(String text) {
        if (text.length() > 2000) {
            return false;
        }
        String input = NormalizedText.of(text).text();
        return SIGNAL.matcher(input).find()
                || LanguageWindow.signal(input)
                || MIXED_GROUP.matcher(input).find();
    }

    public static List<String> recall(String text, SemanticModel limited, Scope scope) {
        if (text.isBlank() || text.length() > 512) {
            return List.of();
        }
        return new LanguageCatalog(limited.forTenant(scope.tenant()), scope, false)
                .measures(NormalizedText.of(text).text()).stream()
                        .map(LanguageCatalog.Mention::key)
                        .distinct()
                        .toList();
    }

    public static @Nullable ParseOutcome parse(
            String text,
            SemanticModel limited,
            Scope scope,
            Turn turn,
            QueryService queries,
            Mode mode) {
        if (mode == Mode.OFF || turn.choice() != null || !route(text)) {
            return null;
        }
        String source = NormalizedText.of(text).text().strip().replaceFirst("[?.!。]$", "").strip();
        if (STOP.matcher(source).find()) {
            return clarify(text, "仅解释或明确要求不查询，未执行取数。");
        }
        if (source.length() > 240 || RESERVED.matcher(source).find()) {
            return clarify(text, "请简化问题并明确指标、时间及筛选条件。");
        }
        try {
            var day = Day.plain(queries.today());
            var catalog = new LanguageCatalog(limited.forTenant(scope.tenant()), scope, true);
            var input = LanguageInput.read(text);
            var window = LanguageWindow.read(input.text(), day.date(), catalog);
            if (window == null) {
                return clarify(text, "请提供唯一有效的时间段与对比周期。");
            }
            var labels = metrics(catalog, window.remaining());
            if (!labels.equals(metrics(catalog, input.text()))) {
                return clarify(text, "时间短语和指标名称有重叠，请换用完整的指标名。");
            }
            return bind(text, input, turn, queries, mode, day, window, catalog, labels);
        } catch (BiException | IllegalArgumentException invalid) {
            // 编译或权限变更后不回传底层对象名、取值、SQL 和参数。
            return clarify(text, "无法按当前权限和口径核实这项查询，请重新确认数据范围。");
        }
    }

    private static ParseOutcome bind(
            String text,
            LanguageInput input,
            Turn turn,
            QueryService queries,
            Mode mode,
            Day day,
            LanguageWindow window,
            LanguageCatalog catalog,
            List<String> labels) {
        String source = input.text();
        boolean editing = EDIT.matcher(source).find();
        if (editing && turn.lost()) {
            return clarify(text, "没有可继续使用的查询，请重新说明完整条件。");
        }
        var previous = !turn.lost() && (labels.isEmpty() || editing) ? turn.previous() : null;
        if (previous != null && !labels.isEmpty() && !previous.metrics().equals(labels)) {
            return clarify(text, "请明确是替换上一个指标还是独立提问。");
        }
        var clear = PRIOR_LIMIT.matcher(source);
        if (clear.find()
                && (previous == null
                        || !Objects.equals(previous.top(), Integer.parseInt(clear.group(1))))) {
            return clarify(text, "要取消的名次与上次结果不符，请确认原排名。");
        }
        var wanted = previous == null ? labels : previous.metrics();
        var dataset = catalog.common(wanted);
        if (dataset == null) {
            if (previous == null && labels.size() == 2 && window.range() != null) {
                var aligned = LanguageFacts.read(catalog, window, labels);
                if (aligned != null) {
                    return checked(aligned, null, catalog, queries, mode);
                }
            }
            return clarify(text, "请限定一份有权使用的数据，确认每个指标的名称和来源。");
        }
        var request =
                LanguageRequest.read(
                        window.remaining(), catalog, labels, catalog.dimensions(dataset));
        if (request != null) {
            var resolver =
                    new LanguageMembers(catalog, dataset, queries, mode == Mode.ACTIVE, input);
            var frame = plan(request, window, previous, catalog, day, resolver);
            if (frame != null) {
                return checked(frame, previous, catalog, queries, mode);
            }
        }
        return clarify(text, "请确认指标、日期、分组、筛选值和排列方式，所有条件均需能在同一范围内解释。");
    }

    private static List<String> metrics(LanguageCatalog catalog, String text) {
        return catalog.measures(text).stream().map(LanguageCatalog.Mention::key).toList();
    }

    private static ParseOutcome.Clarify clarify(String original, String reason) {
        return new ParseOutcome.Clarify(reason, "revise", original, List.of());
    }

    private static ParseOutcome.Understood checked(
            QuestionFrame frame,
            @Nullable QuestionFrame previous,
            LanguageCatalog catalog,
            QueryService queries,
            Mode mode) {
        var query = frame.toQuery();
        // 明细条件带有原字段的名称和单位，须用带元数据的会话协议完整回放。
        var restored =
                frame.extra().rows().isEmpty()
                        ? QuestionFrame.fromQuery(query, List.of())
                        : QuestionFrame.fromMap(frame.toMap());
        if (restored == null
                || !restored.toQuery().equals(query)
                || FilterConflict.impossible(query.filters())) {
            throw new IllegalArgumentException("无法完整回放语义查询");
        }
        if (mode == Mode.ACTIVE) {
            var compiled = queries.compile(query, catalog.model(), catalog.scope());
            if (catalog.common(frame.metrics()) == null && !compiled.masks().isEmpty()) {
                throw new IllegalArgumentException("不能按脱敏编码对齐");
            }
        }
        var description = FrameText.understood(frame, catalog.model());
        var edit = previous == null ? null : diff(previous, description, catalog.model());
        return new ParseOutcome.Understood(
                query, frame.withUnderstood(description), "multilingual", edit, "多语言目录规则");
    }

    private static ParseOutcome.FollowUp diff(
            QuestionFrame previous, List<String> next, SemanticModel model) {
        var before = FrameText.understood(previous, model);
        return new ParseOutcome.FollowUp(
                next.stream().filter(before::contains).toList(),
                next.stream().filter(t -> !before.contains(t)).toList(),
                before.stream().filter(t -> !next.contains(t)).toList());
    }

    private static @Nullable QuestionFrame plan(
            LanguageRequest request,
            LanguageWindow window,
            @Nullable QuestionFrame previous,
            LanguageCatalog catalog,
            Day day,
            LanguageMembers members) {
        if (previous != null
                && (!editable(previous, request, window)
                        || !request.metrics().isEmpty()
                                && (!Objects.equals(
                                        previous.calc(),
                                        request.ratio() ? QuestionFrame.RATIO : null)))) {
            return null;
        }
        var range = window.range() == null && previous != null ? previous.asked() : window.range();
        if (range == null) {
            return null;
        }
        var frame = build(request, window, previous, catalog, range, day);
        if (frame == null) {
            return null;
        }
        if (request.predicates().isEmpty()) {
            return frame;
        }
        var filters = new LinkedHashMap<>(frame.filters());
        var excluded = new LinkedHashMap<>(frame.excluded());
        for (var predicate : request.predicates()) {
            var bound = members.resolve(predicate.key(), List.of(predicate.value()));
            if (bound == null
                    || filters.containsKey(bound.key())
                    || excluded.containsKey(bound.key())) {
                return null;
            }
            (predicate.negative() ? excluded : filters).put(bound.key(), bound.values());
        }
        return frame.with(frame.metrics(), frame.dimensions(), filters, excluded);
    }

    private static boolean editable(
            QuestionFrame frame, LanguageRequest request, LanguageWindow window) {
        var extra = frame.extra();
        if (!extra.equals(Extra.NONE.withSorted(extra.sorted()).withRows(extra.rows()))
                || frame.metrics().size() > 2
                || frame.calc() != null && !QuestionFrame.RATIO.equals(frame.calc())
                || frame.by() != null) {
            return false;
        }
        if (!frame.thresholds().isEmpty() || !extra.rows().isEmpty()) {
            return onlyChangesTime(frame, request, window);
        }
        return window.range() != null
                || window.comparison() != null
                || window.grain() != null
                || !request.groups().isEmpty()
                || request.clearRank()
                || request.rank() != null
                || !request.predicates().isEmpty();
    }

    private static boolean onlyChangesTime(
            QuestionFrame frame, LanguageRequest request, LanguageWindow window) {
        // 仅平移完整条件的时间范围。换粒度或重排会改变门槛的计算含义。
        return frame.metrics().size() == 1
                && frame.calc() == null
                && frame.compare() == null
                && frame.thresholds().stream()
                        .allMatch(t -> t.kind() == null && t.on(frame.metrics()))
                && window.range() != null
                && window.comparison() == null
                && window.grain() == null
                && request.metrics().isEmpty()
                && request.predicates().isEmpty()
                && request.groups().isEmpty()
                && request.rank() == null
                && !request.clearRank();
    }

    private static @Nullable QuestionFrame build(
            LanguageRequest request,
            LanguageWindow window,
            @Nullable QuestionFrame previous,
            LanguageCatalog catalog,
            TimeRange range,
            Day day) {
        // 跨日后，上轮已执行区间会固定成绝对日期，不能再从日期形状反推比较口径。
        String compare = previous == null ? null : previous.compare();
        List<String> metrics = previous == null ? request.metrics() : previous.metrics();
        String calc = previous == null ? null : previous.calc();
        if (window.comparison() != null) {
            compare = window.comparisonFor(range, day);
            if (compare == null) {
                return null;
            }
        } else if (window.range() != null && compare != null) {
            var retained = EditPeriod.comparisons(range, List.of(compare), day);
            if (retained == null) {
                return null;
            }
            compare = retained.getFirst();
        }
        if (request.ratio()) {
            String left = metrics.getFirst();
            String right = metrics.getLast();
            var equivalent = Ratio.equivalent(left, right, catalog.model(), catalog.scope());
            if (equivalent.isPresent()) {
                metrics = List.of(equivalent.get().key());
            } else if (Ratio.sameUnit(metrics, catalog.model())) {
                calc = QuestionFrame.RATIO;
            } else {
                return null;
            }
        }
        return assemble(request, window, previous, range, metrics, compare, calc);
    }

    static @Nullable QuestionFrame assemble(
            LanguageRequest request,
            LanguageWindow window,
            @Nullable QuestionFrame previous,
            TimeRange range,
            List<String> metrics,
            @Nullable String compare,
            @Nullable String calc) {
        var groups =
                request.groups().isEmpty() && previous != null
                        ? previous.dimensions()
                        : request.groups();
        String grain =
                window.grain() == null && previous != null ? previous.grain() : window.grain();
        var rank = order(request, previous);
        if (!validOrder(request, previous, rank, groups, grain, metrics, calc)) {
            return null;
        }
        Integer top = rank == null || rank.count() == 0 ? null : rank.count();
        boolean ascending = rank != null && rank.ascending();
        var frame =
                previous == null
                        ? new QuestionFrame(
                                metrics,
                                groups,
                                Map.of(),
                                Map.of(),
                                List.of(),
                                Dates.of(range),
                                range.relative(),
                                range.n(),
                                grain,
                                compare,
                                calc,
                                top,
                                ascending,
                                null,
                                List.of(),
                                Extra.NONE)
                        : previous.edit()
                                .metrics(metrics)
                                .dimensions(groups)
                                .period(Dates.of(range), range.relative(), range.n())
                                .grain(grain)
                                .compare(compare)
                                .calc(calc)
                                .rank(top, ascending, null)
                                .understood(List.of())
                                .extra(previous.extra().withSorted(null))
                                .build();
        return rank != null && rank.count() == 0 ? frame.sortedByValue(rank.ascending()) : frame;
    }

    private static boolean validOrder(
            LanguageRequest request,
            @Nullable QuestionFrame previous,
            LanguageRequest.@Nullable Rank rank,
            List<String> groups,
            @Nullable String grain,
            List<String> metrics,
            @Nullable String calc) {
        return !(request.clearRank() && (previous == null || previous.top() == null))
                && (rank == null
                        || !groups.isEmpty()
                                && grain == null
                                && metrics.size() == 1
                                && calc == null);
    }

    private static LanguageRequest.@Nullable Rank order(
            LanguageRequest request, @Nullable QuestionFrame previous) {
        if (request.rank() != null || previous == null) {
            return request.rank();
        }
        var limit = previous.top();
        if (limit != null) {
            return new LanguageRequest.Rank(request.clearRank() ? 0 : limit, previous.ascending());
        }
        var sorted = previous.extra().sorted();
        return sorted == null
                ? null
                : new LanguageRequest.Rank(0, Objects.equals(sorted, Extra.LOWEST));
    }
}
