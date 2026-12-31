package io.staffos.app.intelligence;

import static io.staffos.app.intelligence.OntologyPaths.invalid;

import io.staffos.app.intelligence.BusinessExplorer.Browse;
import io.staffos.app.intelligence.BusinessExplorer.PathCard;
import io.staffos.app.intelligence.BusinessQuery.Measure;
import io.staffos.app.intelligence.BusinessQuery.Selection;
import io.staffos.common.BiException;
import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.TimeSpec.TimeRange;
import io.staffos.query.time.ResolvedTime.Period;
import io.staffos.query.time.Today;
import io.staffos.semantic.model.OntologyAsset.Ref;
import io.staffos.semantic.model.SemanticModel;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/** 只读已授权对象目录。所有非语法片段都要绑定，不从拟生成的查询补写原文。 */
final class ObjectQuestion {
    private final List<Word> words = new ArrayList<>();
    private final List<Measure> measures = new ArrayList<>();
    private final Browse catalog;
    private final Today clock;
    private @Nullable String dimension;
    private @Nullable String mode;
    private @Nullable String observed;
    private @Nullable String grain;
    private String text;
    private @Nullable Ref target;
    private @Nullable String sourceName;
    private final Set<String> possibleGroups = new LinkedHashSet<>();
    private final Set<Measure> possibleMeasures = new LinkedHashSet<>();

    private record Word(
            String label, @Nullable Measure measure, @Nullable String group, @Nullable Ref target) {
        Word(String label, @Nullable Measure measure, @Nullable String group) {
            this(label, measure, group, null);
        }
    }

    /** 本轮按原文读取的条件。仅当缺项可显式补齐时保留草稿。 */
    record Reading(
            List<Measure> measures,
            List<String> groups,
            @Nullable String grain,
            @Nullable String calculation,
            @Nullable String mode,
            @Nullable String observed,
            @Nullable Period interval,
            @Nullable Ref target) {}

    private ObjectQuestion(String raw, Browse catalog, Today clock) {
        this.clock = clock;
        this.catalog = catalog;
        if (raw.chars().anyMatch(Character::isISOControl)) {
            throw unclear();
        }
        text = calendar(raw);
    }

    ObjectQuestion(String raw, Browse catalog, SemanticModel model, Today clock) {
        this(raw, catalog, clock);
        Set<String> dimensions = new LinkedHashSet<>();
        for (var card : catalog.objects()) {
            for (var m : card.metrics()) {
                var metric = model.metric(m.key()).orElseThrow(OntologyPaths::hidden);
                var names =
                        Stream.concat(
                                Stream.of(m.name(), m.key(), m.key().replace('_', ' ')),
                                metric.synonyms().stream());
                var ref = new Measure(card.ref(), m.key());
                names.map(ObjectQuestion::normalize)
                        .filter(s -> !s.isBlank())
                        .distinct()
                        .forEach(s -> {
                            words.add(new Word(s, ref, null));
                            for (String token : ObjectGrammar.possessives()) {
                                words.add(new Word(normalize(card.label()) + token + s, ref, null));
                            }
                            words.add(new Word(normalize(card.key()) + "." + s, ref, null));
                        });
            }
            card.groups().forEach(g -> dimensions.add(g.key()));
        }
        catalog.paths().forEach(p -> p.groups().forEach(g -> dimensions.add(g.key())));
        for (var key : dimensions) {
            var d = model.dimension(key).orElseThrow(OntologyPaths::hidden);
            Stream.concat(Stream.of(d.name(), key, key.replace('_', ' ')), d.synonyms().stream())
                    .map(ObjectQuestion::normalize)
                    .filter(s -> !s.isBlank())
                    .distinct()
                    .forEach(s -> words.add(new Word(s, null, key)));
        }
        words.sort(Comparator.comparingInt((Word w) -> w.label().length()).reversed());
    }

    static String calendar(String raw) {
        return ObjectGrammar.CALENDAR
                .matcher(normalize(raw).replaceFirst("[?。]$", ""))
                .replaceAll(m ->
                        LocalDate.of(
                                        Integer.parseInt(m.group(1)),
                                        Integer.parseInt(m.group(2)),
                                        Integer.parseInt(m.group(3)))
                                .toString());
    }

    private static String normalize(String s) {
        return Vocabulary.normalize(s);
    }

    static Selection interpret(
            String session,
            String text,
            List<String> datasets,
            Browse catalog,
            SemanticModel model,
            Today clock) {
        try {
            return new ObjectQuestion(text, catalog, model, clock).bind(session, datasets);
        } catch (DateTimeException invalidDate) {
            throw invalid("TIME_ROLE_REQUIRED", "日期无效，请核对起止日期和观察时点");
        }
    }

    private Selection bind(String session, List<String> datasets) {
        var reading = read(false);
        var interval = java.util.Objects.requireNonNull(reading.interval());
        return new Selection(
                session,
                datasets,
                measures,
                dimension,
                null,
                null,
                null,
                observed,
                interval.start(),
                interval.end(),
                paths(),
                reading.calculation(),
                grain);
    }

    Reading read(boolean conversation) {
        TimeRange window = range();
        if (conversation) {
            qualifiedAssignment();
        }
        if (mode == null) {
            attribution();
        }
        if (window == null) {
            window = period();
        }
        if (window == null && !conversation) {
            throw invalid("TIME_ROLE_REQUIRED", "请明确本次统计时间，例如上月或一个完整起止区间");
        }
        var interval = window == null ? null : clock.period(window);
        var unit = ObjectGrammar.GRAIN.matcher(text);
        if (unit.find()) {
            grain = ObjectGrammar.grain(unit.group());
            text = unit.replaceFirst(" ");
        }
        if (conversation) {
            addTargetNames();
        }
        var structure = readWords(conversation);
        String calc = ObjectGrammar.operation(structure, mode != null);
        if (conversation && measures.size() != 1) {
            throw unclear();
        }
        if (sourceName != null) {
            possibleMeasures.removeIf(m ->
                    catalog.objects().stream()
                            .noneMatch(card ->
                                    card.ref().equals(m.asset())
                                            && names(card, m.metric()).contains(sourceName)));
        }
        return new Reading(
                List.copyOf(possibleMeasures),
                List.copyOf(possibleGroups),
                grain,
                calc,
                mode,
                observed,
                interval,
                target);
    }

    private @Nullable TimeRange range() {
        var explicit = ObjectGrammar.RANGE.matcher(text);
        if (!explicit.find()) {
            return null;
        }
        var range =
                TimeRange.absolute(
                        LocalDate.parse(explicit.group(1)), LocalDate.parse(explicit.group(2)));
        text = explicit.replaceFirst(" ");
        return range;
    }

    static @Nullable Period supplement(String input, Today clock) {
        var question = new ObjectQuestion(input, new Browse(List.of(), List.of()), clock);
        var range = question.range();
        if (range == null) {
            range = question.period();
        }
        return range != null && question.text.isBlank() ? clock.period(range) : null;
    }

    /** 来源或目标限定词必须命中同一条已发布关系，不能把任意业务名当成语气词。 */
    private void addTargetNames() {
        var additions = new ArrayList<Word>();
        for (var card : catalog.objects()) {
            var name = normalize(card.label());
            if (name.isEmpty() || !text.contains(name)) {
                continue;
            }
            for (var word : words) {
                if (word.group() == null || !text.contains(word.label())) {
                    continue;
                }
                for (String role : ObjectGrammar.roles()) {
                    String qualified = name + role + word.label();
                    if (text.contains(qualified)) {
                        additions.add(new Word(qualified, null, word.group(), card.ref()));
                    }
                }
            }
        }
        if (!additions.isEmpty()) {
            words.addAll(additions);
            words.sort(Comparator.comparingInt((Word w) -> w.label().length()).reversed());
        }
    }

    private void qualifiedAssignment() {
        var current = ObjectGrammar.CURRENT.matcher(text);
        var specified = ObjectGrammar.SPECIFIED.matcher(text);
        if (current.find()) {
            mode = "AS_OF";
            observed = clock.today().toString();
            text = current.replaceFirst(" ");
            return;
        }
        if (specified.find()) {
            mode = "AS_OF";
            text = specified.replaceFirst(" ");
            return;
        }
        if (!ObjectGrammar.EVENT.matcher(text).find()
                && !ObjectGrammar.DAY_CUE.matcher(text).find()) {
            return;
        }
        var names =
                catalog.objects().stream()
                        .flatMap(card -> names(card, null).stream())
                        .filter(text::contains)
                        .distinct()
                        .sorted(Comparator.comparingInt(String::length).reversed())
                        .toList();
        for (String name : names) {
            var event = ObjectGrammar.sourceEvent(name).matcher(text);
            if (event.find()) {
                sourceName = name;
                mode = "AT_EVENT";
                text = event.replaceFirst(" ");
                return;
            }
        }
        var sameDay = ObjectGrammar.SAME_DAY.matcher(text);
        if (sameDay.find()) {
            mode = "AT_EVENT";
            text = sameDay.replaceFirst(" ");
        }
    }

    static List<String> names(BusinessExplorer.ObjectCard card, @Nullable String key) {
        return Stream.concat(
                        Stream.of(card.label()),
                        card.metrics().stream()
                                .filter(t -> key == null || key.equals(t.key()))
                                .map(BusinessExplorer.Term::name)
                                .flatMap(name ->
                                        Stream.of(
                                                name,
                                                ObjectGrammar.LABEL_END
                                                        .matcher(name)
                                                        .replaceFirst(""))))
                .map(ObjectQuestion::normalize)
                .filter(n -> !n.isBlank())
                .distinct()
                .toList();
    }

    boolean mentionsPair() {
        var assets = new LinkedHashSet<Ref>();
        var groups = new LinkedHashSet<String>();
        for (var word : words) {
            if (occurs(word.label())) {
                var measure = word.measure();
                var group = word.group();
                if (measure != null) {
                    assets.add(measure.asset());
                } else if (group != null) {
                    groups.add(group);
                }
            }
        }
        return catalog.paths().stream()
                .filter(path -> "AT_EVENT".equals(path.mode()) || "AS_OF".equals(path.mode()))
                .anyMatch(path ->
                        assets.contains(path.source())
                                && path.groups().stream().anyMatch(g -> groups.contains(g.key())));
    }

    private boolean occurs(String label) {
        for (int i = text.indexOf(label); i >= 0; i = text.indexOf(label, i + 1)) {
            if (!Vocabulary.inside(text, i) && !Vocabulary.inside(text, i + label.length())) {
                return true;
            }
        }
        return false;
    }

    private void attribution() {
        var at = ObjectGrammar.OBSERVED.matcher(text);
        if (at.find()) {
            observed = at.group(1).replace(' ', 'T').replace('t', 'T');
            mode = "AS_OF";
            text = at.replaceFirst(" ");
        }
        var event = ObjectGrammar.EVENT.matcher(text);
        if (event.find()) {
            if (mode != null) {
                throw unclear();
            }
            mode = "AT_EVENT";
            text = event.replaceFirst(" ");
        }
    }

    private @Nullable TimeRange period() {
        var day = ObjectGrammar.SINGLE.matcher(text);
        if (day.find()) {
            var date = LocalDate.parse(day.group());
            text = day.replaceFirst(" ");
            return TimeRange.absolute(date, date);
        }
        var period = ObjectGrammar.RELATIVE.matcher(text);
        if (!period.find()) {
            return null;
        }
        String key = ObjectGrammar.period(period.group());
        text = period.replaceFirst(" ");
        if (key.equals("day_minus_two") || key.equals("day_minus_three")) {
            var date = clock.today().minusDays(key.equals("day_minus_two") ? 2 : 3);
            return TimeRange.absolute(date, date);
        }
        return TimeRange.relative(key, null);
    }

    private String readWords(boolean conversation) {
        var shape = new StringBuilder();
        for (int i = 0; i < text.length(); ) {
            Word best = null;
            for (Word w : words) {
                if (best != null && w.label().length() < best.label().length()) {
                    break;
                }
                int end = i + w.label().length();
                if (!text.startsWith(w.label(), i)
                        || Vocabulary.inside(text, i)
                        || Vocabulary.inside(text, end)) {
                    continue;
                }
                if (best != null && !compatible(best, w, conversation)) {
                    throw unclear();
                }
                if (w.measure() != null) {
                    possibleMeasures.add(w.measure());
                }
                if (w.group() != null) {
                    possibleGroups.add(w.group());
                }
                best = w;
            }
            if (best == null) {
                shape.append(text.charAt(i++));
                continue;
            }
            i += best.label().length();
            if (best.measure() != null) {
                measures.add(best.measure());
                shape.append(ObjectGrammar.METRIC);
            } else {
                if (dimension != null) {
                    throw unclear();
                }
                dimension = best.group();
                target = best.target();
                shape.append(ObjectGrammar.GROUP);
            }
        }
        if (measures.isEmpty() || measures.size() > 5) {
            throw unclear();
        }
        return shape.toString();
    }

    /** 弹窗保持严格唯一。对话只允许相同位置、同一语义角色的候选进入澄清。 */
    private static boolean compatible(Word a, Word b, boolean conversation) {
        return a.equals(b)
                || (conversation
                        && (a.measure() == null) == (b.measure() == null)
                        && java.util.Objects.equals(a.target(), b.target()));
    }

    private List<Ref> paths() {
        if (dimension == null) {
            if (mode != null) {
                throw unclear();
            }
            return List.of();
        }
        var sources = measures.stream().map(Measure::asset).distinct().toList();
        var result = new ArrayList<Ref>();
        for (var source : sources) {
            var direct =
                    catalog.objects().stream()
                            .filter(o -> o.ref().equals(source))
                            .anyMatch(o ->
                                    o.groups().stream().anyMatch(g -> g.key().equals(dimension)));
            var options =
                    catalog.paths().stream()
                            .filter(p -> p.source().equals(source))
                            .filter(p ->
                                    p.groups().stream().anyMatch(g -> g.key().equals(dimension)))
                            .toList();
            if (mode == null && direct && options.isEmpty()) {
                continue;
            }
            if (mode == null) {
                throw invalid("TIME_ROLE_REQUIRED", "请明确使用发生时归属还是指定观察日，也可手动选择路径");
            }
            var matches =
                    options.stream().filter(p -> p.mode().equals(mode)).map(PathCard::ref).toList();
            if (matches.size() != 1) {
                throw unclear();
            }
            result.add(matches.getFirst());
        }
        return List.copyOf(result);
    }

    static BiException unclear() {
        return invalid("AMBIGUOUS_OBJECT", "无法唯一核对对象、指标、条件和时间归属，请按目录手动选择");
    }
}
