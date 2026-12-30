package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Dataset;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 按原句区分统计目标、明细门槛和分组后门槛。未闭合的列表和残缺的连接词都需重新确认。 */
final class ConditionalText {
    enum Stage {
        PLAIN,
        ROW,
        TOTAL
    }

    record Part(Stage stage, String text, @Nullable String group, boolean named) {
        Part(Stage stage, String text, @Nullable String group) {
            this(stage, text, group, false);
        }

        Part(Stage stage, String text) {
            this(stage, text, null);
        }
    }

    private static final Vocabulary TERMS = Vocabulary.of("conditions");
    private static final Vocabulary QUERY = Vocabulary.of("query");
    private static final String LINK = TERMS.rx("link.of");
    private static final String EXCLUDE = TERMS.words("filter.exclude");
    private static final Pattern BOUNDARY =
            pattern(
                    "[,;]",
                    Vocabulary.boundary(TERMS.rxGroup("clause")),
                    TERMS.words("join.and"),
                    EXCLUDE,
                    "%s(?=%s|%s)"
                            .formatted(
                                    TERMS.rx("join.modifier"), EXCLUDE, TERMS.rx("join.attach")));
    private static final Pattern LIST = Pattern.compile("\\(([^()]{1,150})\\)");
    private static final String NON_LINK = "(?:(?!" + LINK + ")[^,])";
    private static final Pattern LINKED_OUTPUT =
            pattern(
                    "([0-9][\\p{L}\\p{M}%%]{0,6}?)%s(?=%s+%s)"
                            .formatted(
                                    TERMS.rx("link.boundary"), NON_LINK, TERMS.rx("ask.repeat")));
    private static final Pattern RECORD_LINK =
            pattern(
                    "%s%s(?:%s|$)"
                            .formatted(LINK, TERMS.rx("record.noun"), TERMS.rx("scope.within")));
    private static final Pattern NAMED_LINK = pattern(LINK + TERMS.rx("scope.one") + "(?=\\p{L})");
    private static final Pattern TOTAL_UNIT =
            pattern(
                    "(?:%s)?(?:%s)([\\p{L}\\p{M}]{1,12})$"
                            .formatted(TERMS.rx("ask.basis"), TERMS.rx("ask.count")));
    private static final Pattern DETAIL_SUFFIX = pattern(TERMS.rx("scope.detail") + "$");
    private static final Pattern ID_SUFFIX = pattern(TERMS.rx("scope.identifier") + "$");
    private static final Pattern MEMBER_ROW =
            pattern(
                    "^(%s.+?)%s(?=%s)"
                            .formatted(
                                    Vocabulary.boundary(TERMS.rxGroup("filter")),
                                    LINK,
                                    TERMS.words("scope.row")));
    private static final Pattern MEMBER_OUTPUT =
            pattern(
                    "^(.+?%s.{1,40})%s(%s.+|%s+%s)$"
                            .formatted(
                                    TERMS.rx("ask.relation"),
                                    LINK,
                                    TERMS.rx("group.marker"),
                                    NON_LINK,
                                    TERMS.rx("ask.subject")));
    private static final Pattern FRONT_GROUP =
            pattern(
                    "^(%s[^,]{1,24}?%s)(?=%s)"
                            .formatted(
                                    TERMS.rx("group.anchor"),
                                    QUERY.rx("group.suffix"),
                                    TERMS.rx("scope.row")));
    private static final Pattern BACK_GROUP =
            pattern("(?<=\\d) +(" + TERMS.rx("group.back") + " +[^,()]{1,32})$");
    private static final Pattern SUBTOTAL =
            pattern(TERMS.rx("scope.total") + "$", TERMS.rx("scope.after") + "$");
    private static final Pattern ASKED_GROUP =
            pattern("%s(%s{1,24}?)%s?$".formatted(LINK, NON_LINK, TERMS.rx("ask.which")));
    private static final Pattern GROUP_QUESTION = TERMS.pattern("ask.select");
    private static final Pattern NOT_GROUP =
            pattern(TERMS.words("ask.unspecific"), TERMS.words("record.noun"));
    private static final Pattern PREAMBLE =
            pattern(
                    "^(?:%s)? *(?:%s)? *"
                            .formatted(QUERY.words("request.polite"), TERMS.words("ask.action")));
    private static final Pattern OUTPUT_PREFIX = TERMS.pattern("ask.output");
    private static final Pattern ROW_TAIL = pattern(" +" + TERMS.rx("record.filter") + "$");
    private static final Pattern RECORDS = countForms();

    private static Pattern pattern(String... alternatives) {
        return Pattern.compile(
                String.join("|", alternatives), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    /** “有多少条记录”“记录有几条”和独立行数短语只对应经过核实的记录计数。 */
    private static Pattern countForms() {
        String number = TERMS.rx("ask.count") + TERMS.rx("record.unit");
        String record = TERMS.rx("record.noun");
        String has = TERMS.rx("ask.contains") + "?";
        return pattern(
                TERMS.rx("ask.quantity") + "?" + has + number + record,
                record + has + number,
                "(?:%s +)?(?:%s|%s +%s)"
                        .formatted(
                                TERMS.rx("ask.presentation"),
                                TERMS.rx("ask.records"),
                                TERMS.rx("ask.number"),
                                TERMS.rx("record.plural")));
    }

    private ConditionalText() {}

    static List<Part> split(String body) {
        String text = PREAMBLE.matcher(body.strip().replaceFirst("^, *", "")).replaceFirst("");
        // 列表内的逗号不能断句；其余括号仍留给各自的语法检查。
        text =
                LIST.matcher(text)
                        .replaceAll(m ->
                                java.util.regex.Matcher.quoteReplacement(
                                        "(" + m.group(1).replace(',', '、') + ")"));

        var sub = BOUNDARY.matcher(text);
        var parts = new ArrayList<Part>();
        int start = 0;
        Stage phase = Stage.PLAIN;
        boolean required = false;
        while (sub.find()) {
            if (parts.size() >= 8) {
                return List.of();
            }
            String term = text.substring(start, sub.start()).strip();
            String separator = sub.group();
            boolean keep = TERMS.is("filter.exclude", separator);
            if (!term.isEmpty()) {
                append(parts, phase, term);
            } else if (required && !keep) {
                return List.of();
            }
            if (TERMS.is("clause.row", separator)) {
                if (phase != Stage.PLAIN) {
                    return List.of();
                }
                phase = Stage.ROW;
            } else if (TERMS.is("clause.total", separator)) {
                if (phase == Stage.TOTAL) {
                    return List.of();
                }
                phase = Stage.TOTAL;
            }
            required = !separator.matches("[,，；;]");
            start = keep ? sub.start() : sub.end();
        }
        String last = text.substring(start).strip();
        if (last.isBlank()) {
            return List.of();
        }
        append(parts, phase, last);
        return parts.size() == 1 ? joinedTotal(parts.getFirst()) : moveGrouping(parts);
    }

    /** 分组、指标和汇总后门槛可以写在同一句。只拆分紧靠比较符的汇总词，完整后缀仍须核对维度与单位。 */
    private static List<Part> joinedTotal(Part part) {
        var edge = ConditionalLimits.ORDERED.matcher(part.text());
        if (part.stage() != Stage.PLAIN || !edge.find()) {
            return List.of(part);
        }
        String title = part.text().substring(0, edge.start()).strip();
        var subtotal = SUBTOTAL.matcher(title);
        if (!subtotal.find() || subtotal.start() == 0) {
            return List.of(part);
        }
        String output =
                TERMS.is("scope.after", subtotal.group())
                        ? title.substring(0, subtotal.start()).strip()
                        : title;
        String group = null;
        if (!QUERY.pattern("group.by").matcher(output).lookingAt()
                && !GROUP_QUESTION.matcher(output).lookingAt()) {
            var specified = ASKED_GROUP.matcher(part.text());
            if (!specified.find(edge.end()) || NOT_GROUP.matcher(specified.group(1)).find()) {
                return List.of(part);
            }
            group = specified.group(1);
        }
        String threshold = subtotal.group() + part.text().substring(edge.start());
        return List.of(new Part(Stage.PLAIN, output, group), new Part(Stage.TOTAL, threshold));
    }

    /** 仅在明确的单笔条件前或数值边界后提取分组，仍用同一份授权目录校验分组名。 */
    private static List<Part> moveGrouping(List<Part> parts) {
        if (parts.size() > 1) {
            var first = parts.getFirst();
            var last = parts.getLast();
            var front = FRONT_GROUP.matcher(first.text());
            var back = BACK_GROUP.matcher(last.text());
            if (front.find() && last.stage() == Stage.PLAIN) {
                String group = front.group(1);
                parts.set(0, new Part(first.stage(), front.replaceFirst("")));
                parts.set(parts.size() - 1, new Part(last.stage(), group + last.text()));
            } else if (back.find()
                    && first.stage() == Stage.PLAIN
                    && last.stage() == Stage.ROW
                    && ConditionalLimits.numeric(last.text())) {
                parts.set(0, new Part(first.stage(), first.text() + " " + back.group(1)));
                parts.set(parts.size() - 1, new Part(last.stage(), back.replaceFirst("")));
            }
        }
        return List.copyOf(parts);
    }

    private static void append(List<Part> parts, Stage stage, String text) {
        // 前置成员和后续单笔比较各自成句。既不允许未声明的连接词，也不接受空的右侧。
        var prefix = MEMBER_ROW.matcher(text);
        if (stage == Stage.PLAIN
                && prefix.find()
                && ConditionalLimits.ORDERED.matcher(text).find(prefix.end())) {
            parts.add(new Part(Stage.PLAIN, prefix.group(1)));
            text = text.substring(prefix.end());
        }
        if (stage == Stage.PLAIN && rowClause(parts, text)) {
            return;
        }
        var last = MEMBER_OUTPUT.matcher(text);
        if (stage == Stage.PLAIN && last.matches()) {
            parts.add(new Part(stage, last.group(1)));
            parts.add(new Part(stage, last.group(2)));
        } else {
            parts.add(new Part(stage, text));
        }
    }

    /** 明确的后置记录修饰语给出行级范围。比较词、数字和单位原样交给行条件核验。 */
    private static boolean rowClause(List<Part> parts, String text) {
        var edge = ConditionalLimits.ORDERED.matcher(text);
        if (!edge.find()) {
            return false;
        }
        var record = RECORD_LINK.matcher(text);
        if (record.find(edge.end())) {
            parts.add(new Part(Stage.ROW, text.substring(0, record.start()).strip()));
            if (record.end() < text.length()) {
                parts.add(new Part(Stage.PLAIN, text.substring(record.end()).strip()));
            }
            return true;
        }
        var named = NAMED_LINK.matcher(text);
        if (named.find(edge.end())) {
            parts.add(new Part(Stage.ROW, text.substring(0, named.start()).strip()));
            parts.add(new Part(Stage.PLAIN, text.substring(named.end()).strip(), null, true));
            return true;
        }
        var linked = LINKED_OUTPUT.matcher(text);
        if (!linked.find()) {
            return false;
        }
        parts.add(new Part(Stage.PLAIN, text.substring(0, linked.end(1))));
        parts.add(new Part(Stage.PLAIN, text.substring(linked.end())));
        return true;
    }

    /** 带名称的行粒度须能落在当前授权模型的记录身份或单一粒度，不能把未识别的限定词删去。 */
    private static boolean confirmedSubject(String subject, Dataset ds, LanguageCatalog catalog) {
        if (subject.length() < 2
                || subject.length() > 20
                || ds.customSql()
                || ds.family() != null) {
            return false;
        }
        if (TERMS.is("record.noun", subject)) {
            return true;
        }
        String grain = java.util.Objects.toString(ds.grain(), "").strip();
        // 组合粒度按完整记录筛选，不据其中一段推定唯一性或生成去重计数。
        var detail = DETAIL_SUFFIX.matcher(ds.name());
        if (detail.find() && ds.name().substring(0, detail.start()).endsWith(subject)) {
            var keys = java.util.Arrays.stream(grain.split("×", -1)).map(String::strip).toList();
            if (keys.size() <= 8
                    && keys.stream().noneMatch(String::isBlank)
                    && keys.stream().distinct().count() == keys.size()
                    && keys.stream()
                                    .filter(k ->
                                            ID_SUFFIX.matcher(k).replaceFirst("").equals(subject))
                                    .count()
                            == 1) {
                return true;
            }
        }
        var matches =
                ds.fields().stream()
                        .filter(f ->
                                f.alias().equals(ds.baseAlias())
                                        && !f.calculated()
                                        && f.sensitivity() == 0
                                        && f.semanticType()
                                                == io.staffos.semantic.model.Enums.SemanticType
                                                        .IDENTIFIER)
                        .filter(f -> {
                            String label =
                                    java.util.Objects.toString(f.description(), "")
                                            .split("[：:]", 2)[0]
                                            .strip();
                            return (grain.equals(f.key()) || grain.equals(label))
                                    && ID_SUFFIX.matcher(label).replaceFirst("").equals(subject);
                        })
                        .count();
        if (matches == 1) {
            return true;
        }
        return catalog.model().metrics().stream()
                        .filter(m -> ds.equals(catalog.common(List.of(m.key()))))
                        .filter(m ->
                                new SpokenRowLimits(
                                                ds, catalog.scope(), catalog.model(), List.of(m))
                                        .recordKey(m))
                        .filter(m -> RecordLanguage.nouns(m).contains(subject))
                        .limit(2)
                        .count()
                == 1;
    }

    /** 输出量纲仅可使用原单位或等价写法，不允许直接删掉倍率。 */
    private static @Nullable String outputBody(
            String body,
            LanguageCatalog.Mention hit,
            LanguageCatalog catalog,
            Dataset ds,
            boolean named) {
        int begin = 0;
        if (named) {
            String subject = body.substring(0, hit.start()).strip();
            if (!confirmedSubject(subject, ds, catalog)) {
                return null;
            }
            begin = hit.start();
        }
        var end = TOTAL_UNIT.matcher(body);
        if (!end.find(hit.end())) {
            return body.substring(begin);
        }
        var metric = catalog.model().metric(hit.key()).orElseThrow();
        var quantity =
                MetricQuantity.convert(java.math.BigDecimal.ONE, end.group(1), metric.unit());
        var caliber = catalog.model().caliber(metric.defaultCaliber()).orElseThrow();
        var agg = caliber.aggregation();
        if (quantity == null
                || quantity.compareTo(java.math.BigDecimal.ONE) != 0
                || agg == null
                || agg.fn() != io.staffos.semantic.model.Enums.AggFunction.SUM
                || caliber.additivity() != io.staffos.semantic.model.Enums.Additivity.ADDITIVE) {
            return null;
        }
        return body.substring(begin, end.start()).strip();
    }

    /** 只有被目标句式完整识别的片段才可成为输出；不能从条件里借另一个指标。 */
    record Output(String metric, LanguageRequest request, Dataset source, Part part) {}

    static @Nullable Output output(List<Part> parts, LanguageCatalog catalog) {
        Output answer = null;
        for (var part : parts) {
            if (part.stage() != Stage.PLAIN) {
                continue;
            }
            var body = part.text();
            var prefix = OUTPUT_PREFIX.matcher(body);
            if (prefix.lookingAt()) {
                body = body.substring(prefix.end()).strip();
            }
            if (parts.size() > 1 && part == parts.getFirst() && parts.get(1).stage() == Stage.ROW) {
                body = ROW_TAIL.matcher(body).replaceFirst("");
            }
            var hits = catalog.measures(body);
            if (hits.size() != 1) {
                continue;
            }
            String key = hits.getFirst().key();
            var measures = List.of(key);
            var ds = catalog.common(measures);
            if (ds == null) {
                continue;
            }
            var normalized = outputBody(body, hits.getFirst(), catalog, ds, part.named());
            if (normalized == null) {
                continue;
            }
            var request = read(normalized, part.group(), catalog, measures, ds);
            if (request == null || !request.predicates().isEmpty() || request.ratio()) {
                continue;
            }
            if (answer != null) {
                return null;
            }
            answer = new Output(key, request, ds, part);
        }
        if (answer == null
                && !parts.isEmpty()
                && RECORDS.matcher(parts.getFirst().text()).matches()) {
            return count(parts.getFirst(), catalog);
        }
        if (answer == null
                && !parts.isEmpty()
                && RECORDS.matcher(parts.getLast().text()).matches()) {
            return count(parts.getLast(), catalog);
        }
        return answer;
    }

    /** 指标前或门槛后的独立分组名，必须完整对应同一来源中唯一的已发布维度。 */
    private static @Nullable LanguageRequest read(
            String body,
            @Nullable String group,
            LanguageCatalog catalog,
            List<String> metrics,
            Dataset ds) {
        var dimensions = catalog.dimensions(ds);
        String key = null;
        if (group != null) {
            var hits = catalog.groups(group, dimensions);
            if (hits.size() != 1
                    || hits.getFirst().start() != 0
                    || hits.getFirst().end() != group.length()) {
                return null;
            }
            key = hits.getFirst().key();
        }
        var select = GROUP_QUESTION.matcher(body);
        if (select.lookingAt()) {
            String rest = body.substring(select.end()).strip();
            var hits = catalog.groups(rest, dimensions);
            if (key != null || hits.size() != 1 || hits.getFirst().start() != 0) {
                return null;
            }
            key = hits.getFirst().key();
            body = rest.substring(hits.getFirst().end()).strip();
        }
        var result = LanguageRequest.read(body, catalog, metrics, dimensions);
        if (result == null || key == null) {
            return result;
        }
        if (!result.groups().isEmpty()) {
            return null;
        }
        return new LanguageRequest(
                metrics,
                List.of(key),
                result.predicates(),
                result.ratio(),
                result.rank(),
                result.clearRank());
    }

    /** 记录数只能落在唯一的已发布行计数，去重对象和带业务过滤的计数均不能充当原始记录数。 */
    private static @Nullable Output count(Part phrase, LanguageCatalog catalog) {
        if (phrase.stage() != Stage.PLAIN) {
            return null;
        }
        Output result = null;
        for (var m : catalog.model().metrics()) {
            var keys = List.of(m.key());
            var ds = catalog.common(keys);
            if (ds == null
                    || !new SpokenRowLimits(ds, catalog.scope(), catalog.model(), List.of(m))
                            .recordKey(m)) {
                continue;
            }
            if (result != null) {
                return null;
            }
            result =
                    new Output(
                            m.key(),
                            new LanguageRequest(keys, List.of(), List.of(), false, null, false),
                            ds,
                            phrase);
        }
        return result;
    }
}
