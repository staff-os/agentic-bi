package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch.Hit;
import io.staffos.semantic.service.SemanticSearch.Kind;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Reads the limits in one question: on a metric (超过100万), its change (环比下降超过10%), its share
 * (占比超过30%), the average (高于平均值) or the rank (前10%). When two metrics are divided, the ratio takes
 * the place of a metric under the name {@link QuestionFrame#RATIO_COLUMN}.
 */
final class Limits {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final String AMOUNT =
            "("
                    + Amounts.NUMBER
                    + "(?:[wWkK](?![A-Za-z]))?+)\\s*+(千克|千米|千瓦时?|[%％]|个?百分点|个点|倍(?!数)|成(?![交本功员为立])|)";
    private static final String UNIT = "(?:[元块单件笔]|个(?!月|星期|季度|百分点|点))?+";

    /** Days, ranks and counts of things are not amounts of a metric. */
    private static final String NOT_TIME = "(?!\\s*(?:[天日周月年号名位季]|个(?:月|星期|季度)))";

    private static final Vocabulary BOUNDS = Vocabulary.of("comparison");
    static final String OP =
            "("
                    + Stream.concat(
                                    BOUNDS.keys("bound").stream()
                                            .flatMap(k -> BOUNDS.terms(k).stream()),
                                    Vocabulary.of("conditions", "und").keys("compare").stream()
                                            .flatMap(k ->
                                                    Vocabulary.of("conditions", "und")
                                                            .terms(k)
                                                            .stream()))
                            .distinct()
                            .sorted(Comparator.comparingInt(String::length).reversed())
                            .map(w -> w.equals("过") ? "(?<![通经去度])过" : Pattern.quote(w))
                            .collect(Collectors.joining("|"))
                    + ")了?\\s*";

    static @Nullable String op(@Nullable String word) {
        return word == null ? null : NumericComparison.resolve(word, null);
    }

    /** 环比为负: always a condition, unlike 环比下降, which may only describe what to show. */
    private static final Pattern SIGN =
            Pattern.compile("(?:环比|同比)(?:增[速幅]|增长率)?\\s*(?:为|是)\\s*(负|正)(?:增长|数|值)?");

    private static final Pattern AVERAGE =
            Pattern.compile(
                    "(?:"
                            + OP
                            + "(\\p{IsHan}{0,5}?)\\s*(?:平均(?:值|水平|数|线)?+|均值|均线)|在?平均(?:值|水平|线)?(以上|以下|之上|之下))"
                            + "(\\s*的?\\s*[0-9.一二两三四五六七八九十]+\\s*(?:倍|成|[%％]))?");

    private static final Pattern BESIDE_AVERAGE =
            Pattern.compile(
                    "比(\\p{IsHan}{0,5}?)\\s*(?:平均(?:值|水平|数|线)?+|均值|均线)(?:要|还|更)?([高低大小多少])");

    private static final Pattern OWN_AVERAGE =
            Pattern.compile(LEXICON.expand("(?:{{limit.population}}|组内)?的?"));

    /** 分组范围必须来自本轮已绑定的维度。重名维度和未参与分组的字段不能替换为全局均值。 */
    private boolean averageScope(String text) {
        if (OWN_AVERAGE.matcher(text).matches()) {
            return true;
        }
        String name = text.replaceFirst("^各", "").replaceFirst("的$", "");
        return hits.stream()
                        .filter(h -> h.kind() == Kind.DIMENSION)
                        .filter(h ->
                                h.matchedText().equals(name)
                                        || model.dimension(h.key())
                                                .filter(d ->
                                                        d.name().equals(name)
                                                                || d.synonyms().contains(name))
                                                .isPresent())
                        .map(Hit::key)
                        .distinct()
                        .count()
                == 1;
    }

    private static final Pattern RANK =
            Pattern.compile(
                    "(?:(?:排名?在?|排行|位[于居]|处[于在])\\s*)?(前|top|最?后|倒数|末尾|垫底的?)\\s*([0-9]+(?:\\.[0-9]+)?)\\s*[%％]",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern BETWEEN =
            Pattern.compile(
                    "(?:(?:介于|在)|(?=[0-9零一二两三四五六七八九十百千万亿.,%％wWkK元块单件笔个分点到至和~～—\\s-]{3,30}之间)"
                            + "|(?<="
                            + Change.MOVES
                            + "了?)(?=[0-9.%％\\s]+[到至~～—-]))"
                            + AMOUNT
                            + UNIT
                            + "\\s*[到至和~～—-]\\s*"
                            + AMOUNT
                            + UNIT
                            + NOT_TIME
                            + "(?:之间)?");
    private static final Pattern BEFORE = Pattern.compile(OP + "[-−]?" + AMOUNT + UNIT + NOT_TIME);
    private static final Pattern AFTER =
            Pattern.compile("在?" + AMOUNT + UNIT + "(及?以上|及?以下|以内|左右|上下)");

    private static final String COUNT = "(?:[0-9]+|[一二两三四五六七八九十]+)";

    /** 下降最多, 增长最快的5个, 降幅最大, 环比增长 before 前5名. */
    private static final Pattern MOST_CHANGED =
            Pattern.compile(
                    "(?:(?:环比|同比)的?)?"
                            + Change.WORDS
                            + "+了?(?:幅度|比例|百分比|(?<size>金?额|数?量|绝对值))?得?\\s*(?:最[多大高快猛少小慢低]|最厉害)(?:的?\\s*"
                            + "(?<count>"
                            + COUNT
                            + ")"
                            + "\\s*[个名家位座条种](?!月))?|最[多大快猛慢]的?\\s*[增降涨跌]幅|(?:(?:环比|同比)的?)?(?:"
                            + Change.MOVES
                            + "|[增降涨跌]幅|增速|增长率|变化率)了?(?=的?(?:前|top)\\s*"
                            + COUNT
                            + "(?![0-9.%％]))",
                    Pattern.CASE_INSENSITIVE);

    /** What a ranking by change measures: 变化率 or 变化量. */
    private static final Pattern MEASURE =
            Pattern.compile("[（(]?按照?(?:变化|变动|增减|增长|下降)(量|额|金额|率|幅度)(?:来?(?:排名?|排序|看|算))?[）)]?");

    /** 翻倍, 翻两番, 腰斩. */
    private static final Pattern DOUBLED =
            Pattern.compile("(?:(?:环比|同比)的?)?(?:实现|出现)?(翻了?(?:一番|倍|番)|翻了?[两二2]番|减半|腰斩)了?");

    /** A fall or rise that picks groups: 环比下降的省份, 哪些省份环比下降了. */
    private static final Pattern MOVED =
            Pattern.compile(
                    LEXICON.expand(
                                    "(?:(?:环比|同比)(?:{{limit.state}})?正?\\s*)?(?:(?:没有?|未|不)(?:出现)?)?")
                            + Change.MOVES
                            + "了?");

    private static final String LINK = LEXICON.expand("(?:{{limit.connector}}|、|，|,)");

    /** More conditions between a fall or rise and the groups it picks: 增长但订单数下降的省份. */
    private static final Pattern ALSO_MOVED =
            Pattern.compile(
                    "^(?:\\s*"
                            + LINK
                            + "+\\s*(?:(?:[\\p{IsHan}&&[^的]]{0,2}\\s+)?"
                            + MOVED.pattern()
                            + ")?)*");

    private static final Pattern WHICH = Pattern.compile(LEXICON.alternatives("limit.selection"));
    private static final Pattern WHY = Pattern.compile(LEXICON.alternatives("limit.reason"));

    /** A number that is a part of something. */
    private static final Pattern PART = Pattern.compile("[%％]|百分点|个点|成");

    private static final List<Pattern> PATTERNS =
            List.of(
                    MOST_CHANGED,
                    DOUBLED,
                    SIGN,
                    BESIDE_AVERAGE,
                    AVERAGE,
                    RANK,
                    BETWEEN,
                    BEFORE,
                    AFTER);

    private final String question;
    private final StringBuilder rest;
    private final List<Hit> hits;
    private final List<String> metrics;
    private final @Nullable String calc;
    private final @Nullable Ratio ratio;
    private final SemanticModel model;
    private final Scope scope;

    private final List<Threshold> found = new ArrayList<>();
    private final List<Integer> starts = new ArrayList<>();
    private final List<Integer> ends = new ArrayList<>();
    private @Nullable String unclear;
    private @Nullable String instead;
    private @Nullable String first;
    private @Nullable Rank rank;
    private @Nullable String measure;
    private int at;
    private String saying = "";
    private boolean ofShare;

    /**
     * @param rest the question with time phrases, metric names and exclusions blanked out; limits are
     *     blanked out too as they are read
     * @param metrics the metrics asked for, or the previous answer's for a follow-up
     * @param calc share, daily or ratio when the question asks for it
     * @param ratio the division this question asks for, or null
     */
    Limits(
            String question,
            StringBuilder rest,
            List<Hit> hits,
            List<String> metrics,
            @Nullable String calc,
            @Nullable Ratio ratio,
            SemanticModel model,
            Scope scope) {
        this.question = question;
        this.rest = rest;
        this.hits = hits;
        this.metrics = metrics;
        this.calc = calc;
        this.ratio = ratio;
        this.model = model;
        this.scope = scope;
        this.at = question.length();
    }

    /**
     * A ranking by how much a metric changed.
     *
     * @param kind {@link Threshold#CHANGE} or {@link Threshold#POINTS}
     * @param ascending whether the largest fall comes first
     * @param at where the question says it
     * @param count how many are asked for right after it: 最快的3个
     */
    record Rank(String kind, boolean ascending, int at, @Nullable Integer count) {}

    Limits read() {
        Matcher by = MEASURE.matcher(rest.toString());
        if (by.find()) {
            measure = by.group(1).matches("率|幅度") ? Threshold.CHANGE : QuestionFrame.AMOUNT;
            Conditions.blank(rest, by.start(), by.end());
        }
        for (Pattern p : PATTERNS) {
            if (p == MOST_CHANGED && WHY.matcher(question).find()) {
                continue;
            }
            Matcher m = p.matcher(rest.toString());
            while (m.find()) {
                String metric = metricBefore(m.start());
                ofShare = shareChanges(m, metric);
                Phrase phrase = phrase(m, metric);
                if ((phrase.change() != Change.NONE || p == DOUBLED)
                        && WHY.matcher(question).find()) {
                    // 「为什么GMV下滑超过5%」说的是现象，不是筛选。
                    Conditions.blank(rest, m.start(), m.end());
                    continue;
                }
                saying = m.group();
                if (p == MOST_CHANGED && m.group("size") != null) {
                    measure = QuestionFrame.AMOUNT;
                }
                List<Threshold> read = metric == null ? List.of() : limits(p, m, metric, phrase);
                if (p != MOST_CHANGED) {
                    read = shared(read, p, m, phrase);
                }
                boolean told = !read.isEmpty() || rank != null && rank.at() == m.start();
                add(read, told, phrase.text(), m.start(), m.end());
            }
        }
        if (rank == null && !WHY.matcher(question).find()) {
            moved();
        }
        either();
        return this;
    }

    /** 「GMV和订单数都下降超过5%」的变化条件也用于并列在前面的指标。 */
    private List<Threshold> shared(List<Threshold> read, Pattern p, Matcher m, Phrase phrase) {
        if (read.isEmpty() || !read.getFirst().ofChange()) {
            return read;
        }
        List<Threshold> all = new ArrayList<>();
        for (String other : listedBefore(m.start()).reversed()) {
            all.addAll(limits(p, m, other, phrase));
        }
        all.addAll(read);
        return all;
    }

    List<Threshold> thresholds() {
        // 「增长超过5%但低于50%」已经大于 0，不用再写一遍。
        return found.stream()
                .distinct()
                .filter(t -> !t.ofChange() || t.value().signum() != 0 || !impliedByAnother(t))
                .toList();
    }

    private boolean impliedByAnother(Threshold zero) {
        return found.stream()
                .filter(t ->
                        t.metric().equals(zero.metric()) && Objects.equals(t.kind(), zero.kind()))
                .anyMatch(t ->
                        t.value().signum() != 0
                                && t.op().charAt(0) == zero.op().charAt(0)
                                && t.op().startsWith("g") == t.value().signum() > 0);
    }

    /** The first limit that cannot be told, or null. */
    @Nullable String unclear() {
        return unclear;
    }

    /** What the unclear limit should say to be understood, or null. */
    @Nullable String instead() {
        return instead;
    }

    /** The first limit's words, or null. */
    @Nullable String first() {
        return first;
    }

    @Nullable Rank rank() {
        return rank;
    }

    @Nullable String measure() {
        return measure;
    }

    /** 「低于10万或超过100万」要满足任意一个，条件之间只能同时成立，当作都要满足会查不到数据。 */
    private void either() {
        if (ends.size() < 2 || unclear != null) {
            return;
        }
        int last = ends.stream().max(Integer::compare).orElse(at);
        String span = question.substring(at, last);
        if (rest.substring(at, last).contains("或")) {
            unclear = span;
            instead = null;
        }
    }

    private void add(List<Threshold> read, boolean told, String words, int from, int to) {
        if (!told && unclear == null) {
            unclear = words;
        }
        // 按问句里的先后排列，标签读回来时顺序不变。
        int place = (int) starts.stream().filter(s -> s <= from).count();
        found.addAll(place, read);
        read.forEach(t -> starts.add(place, from));
        if (from < at) {
            at = from;
            first = words;
        }
        ends.add(to);
        Conditions.blank(rest, from, to);
    }

    /**
     * What a limit is about.
     *
     * @param change the kind of change, from the words before the number
     * @param share whether those words say 占比
     * @param text the limit as the user wrote it, from the words about the change on
     */
    private record Phrase(Change change, boolean share, String text) {}

    private Phrase phrase(Matcher m, @Nullable String metric) {
        int named = metric == null ? 0 : lastEnd(m.start(), metric);
        int from =
                Math.max(
                        named,
                        ends.stream().filter(e -> e <= m.start()).max(Integer::compare).orElse(0));
        String words = question.substring(from, m.start());
        // 「环比下降且低于平均值」后半句说的是指标本身。
        words = words.substring(Math.max(words.lastIndexOf('且'), words.lastIndexOf('，')) + 1);
        boolean own = words.length() == m.start() - named;
        if (!own && Change.of(words) == Change.NONE && PART.matcher(m.group()).find()) {
            // 「环比增长超过10%但低于20%」后半句说的仍是环比。
            words = question.substring(named, m.start());
            own = false;
        } else {
            own = true;
        }
        Change change = Change.of(words);
        int start = change == Change.NONE ? -1 : Change.start(words);
        String text =
                start < 0 || !own
                        ? m.group()
                        : question.substring(m.start() - words.length() + start, m.end());
        return new Phrase(change, Calculations.saysShare(words), text.strip());
    }

    private List<Threshold> limits(Pattern p, Matcher m, String metric, Phrase phrase) {
        if (p == MOST_CHANGED) {
            return mostChanged(m, metric);
        }
        if (p == DOUBLED) {
            return doubled(m.group(1), metric);
        }
        if (phrase.change() == Change.UNCLEAR
                || bothPeriods(phrase.change())
                || ofRatio(metric) && (p == BESIDE_AVERAGE || p == AVERAGE || p == RANK)) {
            return List.of();
        }
        if (p == SIGN) {
            return List.of(Change.moved(metric, changeKind(metric), m.group(1).equals("负")));
        }
        boolean plain = phrase.change() == Change.NONE;
        if (p == BESIDE_AVERAGE) {
            return plain && averageScope(m.group(1))
                    ? List.of(
                            new Threshold(
                                    metric,
                                    "高大多".contains(m.group(2)) ? "gt" : "lt",
                                    BigDecimal.ZERO,
                                    Threshold.VS_AVERAGE))
                    : List.of();
        }
        if (p == AVERAGE) {
            return plain ? average(m, metric) : List.of();
        }
        if (p == RANK) {
            return plain ? part(m, metric) : List.of();
        }
        return p == BETWEEN ? between(m, metric, phrase) : one(p, m, metric, phrase);
    }

    /** 前10% and 后10%. */
    private static List<Threshold> part(Matcher m, String metric) {
        BigDecimal part = new BigDecimal(m.group(2)).movePointLeft(2);
        String side = m.group(1).matches("(?i)前|top") ? Threshold.RANK_TOP : Threshold.RANK_BOTTOM;
        return part.signum() > 0 && part.compareTo(BigDecimal.ONE) < 0
                ? List.of(new Threshold(metric, "lt", part, side))
                : List.of();
    }

    /** 环比下降最多 keeps the groups that fell, the largest fall first. */
    private List<Threshold> mostChanged(Matcher m, String metric) {
        Change change = Change.of(m.group());
        boolean low = m.group().matches(".*最[少小慢低].*");
        boolean signed = change == Change.SIGNED;
        // 「GMV前10的省份里下降最多的」要先排一次名再排一次，一次查询做不到。
        if (rank != null
                || change == Change.UNCLEAR
                || low && !signed
                || bothPeriods(change)
                || Ranking.in(rest.substring(0, m.start()))) {
            return List.of();
        }
        String kind = changeKind(metric);
        boolean down = signed ? low : change == Change.DOWN;
        String count = m.group("count");
        rank = new Rank(kind, down, m.start(), count == null ? null : TimePhrases.number(count));
        // 「增速最高」不排除下降的分组。
        return signed ? List.of() : List.of(Change.moved(metric, kind, down));
    }

    private List<Threshold> doubled(String word, String metric) {
        if (bothPeriods(Change.UP) || !changeKind(metric).equals(Threshold.CHANGE)) {
            return List.of();
        }
        boolean half = word.matches("减半|腰斩");
        BigDecimal size =
                half
                        ? new BigDecimal("-0.5")
                        : BigDecimal.valueOf(word.matches(".*[两二2]番") ? 3 : 1);
        return List.of(new Threshold(metric, half ? "lte" : "gte", size, Threshold.CHANGE));
    }

    /** 「环比下降超过10%且同比增长」要同时比较两个时期，一次查询只能比一个。 */
    private boolean bothPeriods(Change change) {
        return change != Change.NONE && question.contains("环比") && question.contains("同比");
    }

    private List<Threshold> average(Matcher m, String metric) {
        String side = m.group(3);
        String over = m.group(2);
        // 「平均值的1.5倍」还不能表达。
        if (m.group(4) != null || over != null && !averageScope(over)) {
            return List.of();
        }
        String op = side == null ? op(m.group(1)) : side.endsWith("上") ? "gte" : "lt";
        return op == null
                ? List.of()
                : List.of(new Threshold(metric, op, BigDecimal.ZERO, Threshold.VS_AVERAGE));
    }

    private List<Threshold> between(Matcher m, String metric, Phrase phrase) {
        BigDecimal high = amount(m.group(3), m.group(4), metric, phrase);
        // 「50到100万之间」两头都是万。
        String unit = m.group(1).matches("[0-9.]+") ? m.group(3).replaceAll("^[0-9.,]+", "") : "";
        BigDecimal low =
                amount(
                        m.group(1) + unit,
                        m.group(2).isEmpty() ? m.group(4) : m.group(2),
                        metric,
                        phrase);
        if (low == null || high == null || low.compareTo(high) > 0) {
            return List.of();
        }
        if (phrase.change() == Change.DOWN) {
            String kind = changeKind(metric);
            return List.of(
                    new Threshold(metric, "gte", high.negate(), kind),
                    new Threshold(metric, "lte", low.negate(), kind));
        }
        String kind = kind(metric, phrase, m.group(4));
        return List.of(
                new Threshold(metric, "gte", low, kind), new Threshold(metric, "lte", high, kind));
    }

    private List<Threshold> one(Pattern p, Matcher m, String metric, Phrase phrase) {
        int number = p == BEFORE ? 2 : 1;
        String word = p == BEFORE ? m.group(1) : m.group(3);
        String op =
                p == BEFORE
                        ? op(word)
                        : word.endsWith("以上")
                                ? "gte"
                                : word.equals("以内") ? "lte" : word.endsWith("以下") ? "lt" : null;
        String sign = m.group(number + 1);
        BigDecimal value = amount(m.group(number), sign, metric, phrase);
        if (op == null || value == null) {
            return List.of();
        }
        if (p == BEFORE && "-−".indexOf(rest.charAt(m.start(2) - 1)) >= 0) {
            if (phrase.change() != Change.SIGNED) {
                return List.of();
            }
            value = value.negate();
        }
        String kind = kind(metric, phrase, sign);
        return phrase.change() == Change.NONE
                ? List.of(new Threshold(metric, op, value, kind))
                : phrase.change().limits(metric, changeKind(metric), op, value);
    }

    private @Nullable String kind(String metric, Phrase phrase, String sign) {
        if (phrase.change() != Change.NONE) {
            return changeKind(metric);
        }
        if (ofRatio(metric)) {
            return null;
        }
        if (phrase.share()
                || QuestionFrame.SHARE.equals(calc) && !sign.isEmpty() && !percent(metric)) {
            return QuestionFrame.SHARE;
        }
        return QuestionFrame.DAILY.equals(calc) ? QuestionFrame.DAILY : null;
    }

    /** 「占比环比下降」说的是占比的变化。「占比超过30%且环比下降」后半句说的仍是指标。 */
    private boolean shareChanges(Matcher m, @Nullable String metric) {
        if (!QuestionFrame.SHARE.equals(calc)) {
            return false;
        }
        String words = question.substring(metric == null ? 0 : lastEnd(m.start(), metric), m.end());
        return Calculations.saysShareChange(
                words.substring(Math.max(words.lastIndexOf('且'), words.lastIndexOf('，')) + 1));
    }

    private String changeKind(String metric) {
        if (ofShare) {
            return Threshold.SHARE_POINTS;
        }
        if (ofRatio(metric)) {
            return Ratio.sameUnit(metrics, model) ? Threshold.POINTS : Threshold.CHANGE;
        }
        return Additive.changesInPoints(metric, model, scope) ? Threshold.POINTS : Threshold.CHANGE;
    }

    /** 明示物理单位时只按已知的同量纲倍率换算，变化率和占比不能使用实物单位。 */
    private @Nullable BigDecimal quantity(BigDecimal v, String sign, String metric, Phrase phrase) {
        if (phrase.change() != Change.NONE || phrase.share() || calc != null) {
            return null;
        }
        String unit = model.metric(metric).map(SpokenMetrics::unit).orElse("");
        if (unit.equals(sign)) {
            return v;
        }
        var scale = io.staffos.query.protocol.QuantityUnit.pricing(sign, unit);
        return scale == null
                ? null
                : v.multiply(BigDecimal.valueOf(scale.numerator()))
                        .divide(
                                BigDecimal.valueOf(scale.denominator()),
                                java.math.MathContext.DECIMAL64);
    }

    /** 计算当前指标单位下的门槛。 */
    private @Nullable BigDecimal amount(String digits, String sign, String metric, Phrase phrase) {
        BigDecimal v = Amounts.read(digits);
        if (v == null) {
            return null;
        }
        if (sign.startsWith("千")) {
            return quantity(v, sign, metric, phrase);
        }
        BigDecimal part = v.movePointLeft(sign.equals("倍") ? 0 : sign.equals("成") ? 1 : 2);
        if (phrase.change() != Change.NONE) {
            return fitsChange(sign, metric, phrase) ? part : null;
        }
        boolean share =
                phrase.share()
                        || QuestionFrame.SHARE.equals(calc) && !sign.isEmpty() && !percent(metric);
        if (!sign.isEmpty()) {
            return !sign.matches("倍|.*百分点") && (share || percent(metric)) ? part : null;
        }
        // 「转化率高于5」说不清是 5% 还是 500%。
        if (share || percent(metric) && v.compareTo(BigDecimal.ONE) > 0) {
            return null;
        }
        // 指标以万元计时，「超过500万」是 500，不是 5000000。
        BigDecimal scale =
                Threshold.scale(model.metric(metric).map(x -> x.unit().strip()).orElse(""));
        return digits.matches(".*[万亿wW].*") || saying.contains("元")
                ? v.divide(scale, java.math.MathContext.DECIMAL64)
                : v;
    }

    /** 变化的单位和指标是否一致：比率的变化用百分点，其他指标用百分比。 */
    private boolean fitsChange(String sign, String metric, Phrase phrase) {
        boolean inPoints = !changeKind(metric).equals(Threshold.CHANGE);
        if (inPoints && !ofShare && !percent(metric)) {
            // 客单价这类有单位的复合指标，变化以元计，百分比和百分点都对不上。
            return false;
        }
        if (inPoints && sign.matches("[%％]") && instead == null) {
            // 转化率从 10% 降到 9%，是下降 1 个百分点，也是下降 10%。
            instead = phrase.text().replaceAll("\\s*[%％]", "个百分点");
        }
        // 「10个点」两种说法都常用。
        return sign.equals("个点") || !sign.isEmpty() && inPoints == sign.endsWith("百分点");
    }

    private static boolean ofRatio(String metric) {
        return QuestionFrame.RATIO_COLUMN.equals(metric);
    }

    private boolean percent(String metric) {
        if (ofRatio(metric)) {
            return Ratio.sameUnit(metrics, model);
        }
        return model.metric(metric).filter(x -> "percent".equals(x.format())).isPresent();
    }

    // ------------------------------------------------------------------ falls and rises

    private void moved() {
        Matcher m = MOVED.matcher(rest.toString());
        while (m.find()) {
            String metric = metricBefore(m.start());
            ofShare = shareChanges(m, metric);
            if (metric != null && picksGroups(m) && !changes(metric)) {
                Change change = Change.of(m.group());
                List<Threshold> read = new ArrayList<>();
                if (change != Change.UNCLEAR && !bothPeriods(change)) {
                    listedBefore(m.start())
                            .reversed()
                            .forEach(x ->
                                    read.add(
                                            Change.moved(x, changeKind(x), change == Change.DOWN)));
                    read.add(Change.moved(metric, changeKind(metric), change == Change.DOWN));
                }
                add(read, !read.isEmpty(), m.group().strip(), m.start(), m.end());
            }
        }
    }

    /** Whether the question already limits how a metric changes; 下降超过10% says more than 下降. */
    private boolean changes(String metric) {
        String kind = changeKind(metric);
        return found.stream().anyMatch(t -> kind.equals(t.kind()) && t.metric().equals(metric));
    }

    /** 「各省份GMV环比下降」只是看变化，「环比下降的省份」和「哪些省份环比下降了」才是筛选。 */
    private boolean picksGroups(Matcher m) {
        String after = ALSO_MOVED.matcher(rest.substring(m.end())).replaceFirst("").strip();
        String before = rest.substring(0, m.start());
        Stream<String> groups =
                hits.stream().filter(h -> h.kind() == Kind.DIMENSION).map(Hit::matchedText);
        if (after.startsWith("的")) {
            String next = after.substring(1).strip();
            return next.startsWith("有哪些") || groups.anyMatch(g -> startsWith(next, g));
        }
        Matcher which = WHICH.matcher(before);
        return after.matches("[？?。！!呢]*")
                && which.find()
                && groups.anyMatch(g ->
                        startsWith(
                                before.substring(which.end()).replaceFirst("^\\s*的?\\s*", ""), g));
    }

    private static boolean startsWith(String text, String word) {
        return text.toLowerCase(Locale.ROOT).startsWith(word.toLowerCase(Locale.ROOT));
    }

    // ------------------------------------------------------------------ the metric

    /** 「GMV和订单数环比都下降」说的是两个指标，返回离条件最近的一个之外的其他指标。 */
    private List<String> listedBefore(int position) {
        String s = question.substring(0, position).toLowerCase(Locale.ROOT);
        Map<Integer, Hit> named = new java.util.TreeMap<>();
        for (Hit h : hits) {
            String word = h.matchedText().toLowerCase(Locale.ROOT);
            for (int i = h.kind() == Kind.METRIC ? s.indexOf(word) : -1;
                    i >= 0;
                    i = s.indexOf(word, i + 1)) {
                named.merge(
                        i,
                        h,
                        (a, b) -> a.matchedText().length() >= b.matchedText().length() ? a : b);
            }
        }
        List<String> out = new ArrayList<>();
        int next = -1;
        for (int start : new java.util.TreeMap<>(named).descendingMap().keySet()) {
            Hit h = named.get(start);
            int end = start + h.matchedText().length();
            if (next < 0) {
                // 中间隔着其他条件时，前面的指标不受这个条件限制。
                if (!s.substring(end).matches("[^，,且但或]*")) {
                    return List.of();
                }
            } else if (!s.substring(end, next).matches("\\s*(?:和|与|及|跟|以及|、)\\s*")) {
                break;
            } else if (!out.contains(h.key())) {
                out.add(h.key());
            }
            next = start;
        }
        return out;
    }

    /**
     * The metric a limit is about: the one named just before it, or else the only one. The ratio of
     * two metrics is meant when the words just before are part of the division.
     */
    private @Nullable String metricBefore(int position) {
        String s = question.toLowerCase(Locale.ROOT);
        if (QuestionFrame.RATIO.equals(calc) && metrics.size() == 2) {
            int near =
                    hits.stream()
                            .filter(h -> h.kind() == Kind.METRIC)
                            .mapToInt(h ->
                                    s.lastIndexOf(
                                            h.matchedText().toLowerCase(Locale.ROOT), position))
                            .max()
                            .orElse(-1);
            if (near < 0 || ratio != null && ratio.spans().stream().anyMatch(x -> x.holds(near))) {
                return QuestionFrame.RATIO_COLUMN;
            }
        }
        return hits.stream()
                .filter(h -> h.kind() == Kind.METRIC)
                .filter(h -> s.lastIndexOf(h.matchedText().toLowerCase(Locale.ROOT), position) >= 0)
                .max(
                        Comparator.comparingInt(h ->
                                s.lastIndexOf(h.matchedText().toLowerCase(Locale.ROOT), position)))
                .map(Hit::key)
                .orElse(metrics.size() == 1 ? metrics.getFirst() : null);
    }

    private int lastEnd(int position, String metric) {
        String s = question.substring(0, position).toLowerCase(Locale.ROOT);
        if (ofRatio(metric)) {
            return ratio == null
                    ? 0
                    : ratio.spans().stream()
                            .mapToInt(Ratio.Span::end)
                            .filter(end -> end <= position)
                            .max()
                            .orElse(0);
        }
        Stream<String> said =
                hits.stream().filter(h -> h.key().equals(metric)).map(Hit::matchedText);
        return Stream.concat(
                        said,
                        model.metric(metric)
                                .map(x -> Stream.concat(Stream.of(x.name()), x.synonyms().stream()))
                                .orElse(Stream.of()))
                .map(w -> w.toLowerCase(Locale.ROOT))
                .filter(s::contains)
                .mapToInt(w -> s.lastIndexOf(w) + w.length())
                .max()
                .orElse(0);
    }
}
