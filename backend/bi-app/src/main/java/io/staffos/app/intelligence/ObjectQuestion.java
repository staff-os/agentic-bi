package io.staffos.app.intelligence;

import static io.staffos.app.intelligence.OntologyPaths.invalid;

import io.staffos.app.intelligence.BusinessExplorer.Browse;
import io.staffos.app.intelligence.BusinessExplorer.PathCard;
import io.staffos.app.intelligence.BusinessQuery.Measure;
import io.staffos.app.intelligence.BusinessQuery.Selection;
import io.staffos.common.BiException;
import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.TimeSpec.TimeRange;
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

    private record Word(String label, @Nullable Measure measure, @Nullable String group) {}

    private ObjectQuestion(String raw, Browse catalog, SemanticModel model, Today clock) {
        this.clock = clock;
        this.catalog = catalog;
        if (raw.chars().anyMatch(Character::isISOControl)) {
            throw unclear();
        }
        text =
                ObjectGrammar.CALENDAR
                        .matcher(normalize(raw).replaceFirst("[?。]$", ""))
                        .replaceAll(m ->
                                LocalDate.of(
                                                Integer.parseInt(m.group(1)),
                                                Integer.parseInt(m.group(2)),
                                                Integer.parseInt(m.group(3)))
                                        .toString());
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
        var explicit = ObjectGrammar.RANGE.matcher(text);
        TimeRange window = null;
        if (explicit.find()) {
            window =
                    TimeRange.absolute(
                            LocalDate.parse(explicit.group(1)), LocalDate.parse(explicit.group(2)));
            text = explicit.replaceFirst(" ");
        }
        attribution();
        if (window == null) {
            window = period();
        }
        var interval = clock.period(window);
        var unit = ObjectGrammar.GRAIN.matcher(text);
        if (unit.find()) {
            grain = ObjectGrammar.grain(unit.group());
            text = unit.replaceFirst(" ");
        }
        var structure = readWords();
        String calc = ObjectGrammar.operation(structure, mode != null);
        var links = paths();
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
                links,
                calc,
                grain);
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

    private TimeRange period() {
        var day = ObjectGrammar.SINGLE.matcher(text);
        if (day.find()) {
            var date = LocalDate.parse(day.group());
            text = day.replaceFirst(" ");
            return TimeRange.absolute(date, date);
        }
        var period = ObjectGrammar.RELATIVE.matcher(text);
        if (!period.find()) {
            throw invalid("TIME_ROLE_REQUIRED", "请明确本次统计时间，例如上月或一个完整起止区间");
        }
        String key = ObjectGrammar.period(period.group());
        text = period.replaceFirst(" ");
        if (key.equals("day_minus_two") || key.equals("day_minus_three")) {
            var date = clock.today().minusDays(key.equals("day_minus_two") ? 2 : 3);
            return TimeRange.absolute(date, date);
        }
        return TimeRange.relative(key, null);
    }

    private String readWords() {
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
                if (best != null
                        && (!java.util.Objects.equals(best.measure(), w.measure())
                                || !java.util.Objects.equals(best.group(), w.group()))) {
                    throw unclear();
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
                shape.append(ObjectGrammar.GROUP);
            }
        }
        if (measures.isEmpty() || measures.size() > 5) {
            throw unclear();
        }
        return shape.toString();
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
