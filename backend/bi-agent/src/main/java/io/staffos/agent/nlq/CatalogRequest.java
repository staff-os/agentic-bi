package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.FilterNode;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.MetricRef;
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Metric;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 以已授权目录为词表。只在整句的目标、范围和输出要求都能表达时才给出计划。 */
record CatalogRequest(SpokenCalculations source, SpokenValues values, Dates dates) {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final Pattern CLEAN =
            Pattern.compile(LEXICON.expand("^(?:{{query.prefix}}|[，,]){1,4}"));
    private static final Pattern SUM =
            Pattern.compile(LEXICON.expand("(?:{{query.total}})(?:有|是)?(?:多少|几)?$"));
    private static final Pattern END = Pattern.compile(LEXICON.expand("(?:{{query.suffix}})$"));
    private static final Pattern START = Pattern.compile(LEXICON.expand("^(?:{{query.sum}}|用了?)"));
    private static final Pattern PLAIN = Pattern.compile(LEXICON.expand("^(?:{{query.filter}})"));
    private static final String NUM = "(?:[1-9][0-9]?|[一二两三四五六七八九十])";
    private static final String LINK = "(?:以及|或者|和|与|、|跟|或|及)";
    private static final Pattern MEMBERS =
            Pattern.compile(
                    "^(.{1,62}?)(?:这|以上|共)?("
                            + NUM
                            + ")"
                            + SpokenMembers.CLASSIFIER
                            + LEXICON.expand("(?:{{catalog.merge}})?$"));

    ParseOutcome.@Nullable Understood read(String raw) {
        String body = CLEAN.matcher(raw.replaceFirst("[。？?！!]$", "")).replaceFirst("");
        body = body.replaceFirst("^" + Pattern.quote(source.ds().name()) + "[的，,]?", "");
        body =
                body.replaceFirst(
                        "^(?:(?:在)?(?:我|本人|当前用户)的?(?:权限|授权|可见)范围内|(?:我|本人|当前用户)(?:可见|可访问|能查到|有权查看)的)[，,]?",
                        "");
        if (body.isEmpty()) {
            return null;
        }
        var filteredTotal = new RecordPredicate(this).total(body);
        if (filteredTotal != null) {
            return filteredTotal;
        }
        var scoped = new ScopedReport(this).read(body);
        if (scoped != null) {
            return scoped;
        }
        var reportList = new ListedMeasures(this).read(body);
        if (reportList != null) {
            return reportList;
        }
        var paired = new PairedReading(this).read(body);
        if (paired != null) {
            return paired;
        }
        var counter = source.count();
        if (counter != null) {
            var row = new RecordPredicate(this).read(body, counter);
            if (row != null) {
                return row;
            }
        }
        var report = new GroupRequest(this).read(body);
        if (report != null) {
            return report;
        }
        var computed = new AggregateRequest(this).read(body);
        if (computed != null) {
            return computed;
        }
        var qualified = new QualifiedRequest(this).read(body);
        if (qualified != null) {
            return qualified;
        }
        var total = measure(body);
        if (total != null
                && additive(total)
                && (body.matches(LEXICON.expand(".*(?:{{catalog.total}}).*"))
                        || !raw.equals(body) && body.equals(total.name()))) {
            return answer(total, null, List.of(), null, null, null);
        }
        return filtered(body);
    }

    @Nullable Metric measure(String text) {
        String stripped = text.strip().replaceFirst("^[，,]", "").replaceFirst("[，,]$", "");
        var direct = source.measure(stripped);
        if (direct != null) {
            return direct;
        }
        List<Metric> options = new ArrayList<>();
        for (var m : source.metrics()) {
            String unit = SpokenMetrics.unit(m);
            String body = stripped;
            if ("元".equals(unit)) {
                body = body.replaceFirst("(?:有|是)?(?:多少|几)(?:人民币元?|块钱|钱)$", "");
            }
            if (!unit.isBlank()) {
                body = body.replaceFirst("(?:有|是|为)?(?:多少|几)" + Pattern.quote(unit) + "$", "");
                if ("元".equals(unit)) {
                    body = body.replaceFirst("(?:为|是|有)?(?:多少|几)(?:钱|块钱)$", "");
                }
            }
            var end = END.matcher(body).replaceFirst("");
            var main = SUM.matcher(end).replaceFirst("");
            String term = START.matcher(main).replaceFirst("");
            if ((!main.equals(end)
                            || !main.equals(term)
                                    && main.matches(LEXICON.expand("^(?:{{catalog.sum}}).*")))
                    && !additive(m)) {
                continue;
            }
            if ((m.name().equals(term) || m.synonyms().contains(term)) && !term.isBlank()) {
                options.add(m);
            }
        }
        return options.size() == 1 ? options.getFirst() : null;
    }

    boolean additive(Metric m) {
        return new SpokenColumns(source.ds(), source.metrics(), source.model()).additive(m);
    }

    @Nullable Dimension dimension(String label) {
        var ds =
                source.dimensions().stream()
                        .filter(d -> d.name().equals(label) || d.synonyms().contains(label))
                        .toList();
        return ds.size() == 1 ? ds.getFirst() : null;
    }

    ParseOutcome.@Nullable Understood filtered(String body) {
        if (body.length() < 4
                || body.contains("占")
                || body.matches(LEXICON.expand(".*(?:{{query.rank}}).*"))) {
            return null;
        }
        var result = new ArrayList<Choice>();
        for (var m : source.metrics()) {
            if (!additive(m)) {
                continue;
            }
            if (matches(body, m)) {
                return null;
            }
            for (int i = 1; i <= body.length() - 2; i++) {
                String suffix = body.substring(i);
                if (!containsName(suffix, m) || !matches(suffix, m)) {
                    continue;
                }
                String text =
                        body.substring(0, i).replaceFirst("[，,的]$", "").replaceFirst("的$", "");
                if (text.isBlank() || text.length() > 60) {
                    continue;
                }
                var phrase = PLAIN.matcher(text).replaceFirst("");
                if (phrase.isBlank() || phrase.matches(LEXICON.expand("(?:{{query.scope}})"))) {
                    continue;
                }
                result.add(new Choice(m, phrase));
                break;
            }
        }
        if (result.size() != 1) {
            return null;
        }
        var match = result.getFirst();
        var filter = selection(match.qualifier());
        if (filter == null) {
            return null;
        }
        return answer(match.metric(), filter, List.of(), null, null, null);
    }

    private boolean matches(String text, Metric metric) {
        return metric.equals(measure(text));
    }

    private static boolean containsName(String suffix, Metric m) {
        return suffix.contains(m.name()) || m.synonyms().stream().anyMatch(suffix::contains);
    }

    @Nullable FilterNode selection(String text) {
        String phrase = PLAIN.matcher(text).replaceFirst("").replaceFirst("的$", "");
        if (phrase.isBlank()) {
            return null;
        }
        if (phrase.matches(LEXICON.expand(".*(?:{{catalog.negative}}).*"))) {
            var filter = NamedConditions.read(phrase, source.dimensions());
            if (filter != null) {
                return NamedConditions.verified(filter, source) ? filter : null;
            }
        }
        var explicit = Pattern.compile("^(.{1,22}?)(?:等于|是|为|=)(.{1,36})$").matcher(phrase);
        if (explicit.matches()) {
            var d = dimension(explicit.group(1));
            if (d == null) {
                return null;
            }
            String value = d.normalize(explicit.group(2));
            var visible =
                    source.queries()
                            .values(
                                    d.key(),
                                    source.ds(),
                                    source.model(),
                                    source.scope(),
                                    List.of(value));
            return visible.isPresent()
                            && visible.get().complete()
                            && visible.get().values().contains(value)
                    ? FilterNode.leaf(d.key(), "eq", value)
                    : null;
        }
        boolean negative = phrase.matches("^(?:除了?|不含|排除|不要|去掉|不包括).*");
        if (negative) {
            phrase =
                    phrase.replaceFirst("^(?:除了?|不含|排除|不要|去掉|不包括)", "")
                            .replaceFirst("(?:以外|之外|外|的记录)$", "");
        }
        var members = MEMBERS.matcher(phrase);
        if (members.matches()) {
            var words = List.of(members.group(1).split(LINK, -1));
            if (words.size() != TimePhrases.number(members.group(2))) {
                return null;
            }
            return many(words, negative);
        }
        if (phrase.matches(".*(?:和|、|与|或|跟|以及).*")) {
            var parts = List.of(phrase.split(LINK, -1));
            if (parts.size() < 2 || parts.size() > 8 || parts.contains("")) {
                return null;
            }
            return many(parts, negative);
        }
        var binding = new MemberBinding(this);
        var test = binding.find(phrase, negative);
        return test == null && !negative && phrase.contains("的") ? binding.records(phrase) : test;
    }

    private @Nullable FilterNode many(List<String> terms, boolean negative) {
        if (terms.size() < 2 || terms.size() > 8 || terms.contains("")) {
            return null;
        }
        var dim = values.uniqueDimension(terms);
        if (dim == null) {
            return null;
        }
        var canonical = terms.stream().map(dim::normalize).distinct().toList();
        if (canonical.size() != terms.size()) {
            return null;
        }
        return FilterNode.leaf(dim.key(), negative ? "not_in" : "in", canonical);
    }

    ParseOutcome.Understood answer(
            Metric m,
            @Nullable FilterNode filter,
            List<Dimension> group,
            @Nullable FilterNode having,
            @Nullable Boolean descending,
            @Nullable Integer limit) {
        var order =
                descending == null ? List.<OrderBy>of() : List.of(new OrderBy(m.key(), descending));
        var query =
                new SemanticQuery(
                        SemanticQuery.VERSION,
                        source.ds().key(),
                        List.of(MetricRef.of(m.key())),
                        List.of(),
                        group.stream().map(d -> DimensionRef.of(d.key())).toList(),
                        filter,
                        having,
                        new TimeSpec(null, null, dates.range(), List.of(), null, null),
                        order,
                        limit,
                        null);
        source.queries().compile(query, source.model(), source.scope());
        var hints = new ArrayList<String>();
        hints.add("指标：" + m.name());
        for (var d : group) {
            hints.add("分组：" + d.name());
        }
        if (filter != null) {
            hints.add("筛选：" + describe(filter));
        }
        if (having != null) {
            hints.add("汇总后：" + m.name() + operator(having.op()) + having.value() + m.unit());
        }
        if (descending != null) {
            hints.add(
                    "排序："
                            + m.name()
                            + (descending ? "降序" : "升序")
                            + (limit == null ? "" : "，取前" + limit + "名"));
        }
        hints.add("时间：" + dates.start() + " 至 " + dates.end());
        return new ParseOutcome.Understood(query, QuestionFrame.fromQuery(query, hints), "rule");
    }

    String describe(FilterNode test) {
        if (!test.isLeaf()) {
            var parts = test.and() != null ? test.and() : test.or();
            return "（"
                    + String.join(
                            test.and() != null ? "且" : "或",
                            Objects.requireNonNull(parts).stream().map(this::describe).toList())
                    + "）";
        }
        var key = Objects.requireNonNull(test.field());
        var label =
                source.model()
                        .dimension(key)
                        .map(Dimension::name)
                        .orElseGet(() -> source.ds().field(key).orElseThrow().description());
        if ("is_null".equals(test.op())) {
            return label + (Boolean.TRUE.equals(test.value()) ? "为空" : "非空");
        }
        return label + operator(test.op()) + test.value();
    }

    private static String operator(@Nullable String op) {
        return switch (Objects.toString(op, "")) {
            case "eq" -> "等于";
            case "ne" -> "不等于";
            case "lt" -> "小于";
            case "gt" -> "大于";
            case "lte" -> "不超过";
            case "gte" -> "至少";
            case "in" -> "属于";
            case "not_in" -> "不属于";
            default -> "范围";
        };
    }

    private record Choice(Metric metric, String qualifier) {}
}
