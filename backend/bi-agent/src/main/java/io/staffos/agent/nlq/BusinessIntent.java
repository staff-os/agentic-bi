package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Hint.Measure;
import io.staffos.semantic.model.Hint.Topic;
import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/** 组合中文动作、对象和量纲。只接收连续且能完整解释的业务片段。 这里不认识具体指标，解析结果还须与当前租户授权的映射相交。 */
record BusinessIntent(Topic topic, Set<Measure> measures, String span) {
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private enum Part {
        UNSUPPORTED("specific"),
        FAILED_TRADE("cancel"),
        VISIT("visitor"),
        REFUND("refund"),
        STOCK("balance"),
        DEPOT("warehouse"),
        DEAL("deal"),
        TRADE("sale"),
        PAY("pay"),
        MONEY("amount"),
        ORDERS("count"),
        ITEMS("stock"),
        RATE("ratio"),
        COUNT("quantity"),
        SCALE("scale"),
        GOODS("goods"),
        PERSON("client"),
        SHOP("shop"),
        LINK("filler");

        private final String key;

        Part(String key) {
            this.key = key;
        }
    }

    // 各分类内部只放词素，捕获组次序与枚举一致。保留空格以便核对原问题中的准确位置。
    private static final Part[] PARTS = Part.values();
    private static final Pattern TERMS =
            Pattern.compile(
                    Stream.of(PARTS)
                            .map(p -> "(" + LEXICON.alternatives("business." + p.key) + ")")
                            .collect(Collectors.joining("|")));
    private static final Pattern NEGATED =
            Pattern.compile(LEXICON.alternatives("business.modifier"));

    /** 量纲为空时识别到了业务对象，但没有可安全推荐的计量方式。 */
    static @Nullable BusinessIntent read(String text) {
        Matcher words = TERMS.matcher(text);
        EnumSet<Part> parts = EnumSet.noneOf(Part.class);
        int start = -1;
        int end = 0;
        BusinessIntent found = null;
        while (words.find()) {
            if (start >= 0 && !text.substring(end, words.start()).isBlank()) {
                var prior = interpret(text, start, end, parts);
                if (prior != null) {
                    if (found != null) {
                        return found.conflict();
                    }
                    found = prior;
                }
                parts.clear();
                start = -1;
            }
            Part part = part(words);
            if (start < 0) {
                if (part == Part.LINK) {
                    continue;
                }
                start = words.start();
            }
            // 同一个计量槽重复出现时可能含多项要求，不能把整段折叠为一项。
            if (!parts.add(part)
                    && switch (part) {
                        case MONEY, ORDERS, ITEMS, RATE, SCALE -> true;
                        default -> false;
                    }) {
                parts.add(Part.UNSUPPORTED);
            }
            end = words.end();
        }
        var last = start < 0 ? null : interpret(text, start, end, parts);
        if (found == null) {
            return last;
        }
        return last == null ? found : found.conflict();
    }

    private BusinessIntent conflict() {
        return new BusinessIntent(topic, Set.of(), span);
    }

    private static Part part(Matcher matcher) {
        for (Part p : PARTS) {
            if (matcher.start(p.ordinal() + 1) >= 0) {
                return p;
            }
        }
        throw new IllegalStateException("业务词片段没有类型");
    }

    private static @Nullable BusinessIntent interpret(
            String text, int start, int end, Set<Part> parts) {
        Topic topic = topic(parts);
        if (topic == null) {
            return null;
        }
        String span = text.substring(start, end);
        var units = EnumSet.noneOf(Measure.class);
        if (parts.contains(Part.ITEMS)) {
            units.add(Measure.ITEMS);
        }
        if (parts.contains(Part.MONEY)) {
            units.add(Measure.AMOUNT);
        }
        if (parts.contains(Part.ORDERS)) {
            units.add(Measure.ORDERS);
        }
        if (parts.contains(Part.RATE)) {
            units.add(Measure.RATE);
        }

        boolean conflict =
                parts.contains(Part.UNSUPPORTED)
                        || parts.contains(Part.FAILED_TRADE)
                        || parts.contains(Part.COUNT);
        if (units.isEmpty() && !parts.contains(Part.SCALE) && !conflict) {
            return null;
        }
        // 范围不明确的交易规模可以给出两个角度，不能擅自选择其中一个。
        if (units.isEmpty() && parts.contains(Part.SCALE) && topic == Topic.TRADE) {
            units.add(Measure.AMOUNT);
            units.add(Measure.ORDERS);
        } else if (units.size() != 1) {
            units.clear();
        }
        if (conflict
                || incompatible(topic, parts)
                || NEGATED.matcher(text.substring(0, start)).find()) {
            units.clear();
        }
        return new BusinessIntent(topic, Set.copyOf(units), span);
    }

    /** 话题和量词不相邻时，仅用于排除错误量纲，不能据此替换问句。 */
    static @Nullable Topic mentionedTopic(String text) {
        var parts = EnumSet.noneOf(Part.class);
        var matcher = TERMS.matcher(text);
        while (matcher.find()) {
            parts.add(part(matcher));
        }
        return topic(parts);
    }

    private static @Nullable Topic topic(Set<Part> parts) {
        if (parts.contains(Part.VISIT)) {
            return Topic.CONVERSION;
        }
        if (parts.contains(Part.REFUND)) {
            return Topic.REFUND;
        }
        if (parts.contains(Part.STOCK) || parts.contains(Part.DEPOT)) {
            return Topic.STOCK;
        }
        if (parts.contains(Part.TRADE)
                || parts.contains(Part.PAY)
                || parts.contains(Part.ORDERS)
                || parts.contains(Part.FAILED_TRADE)) {
            return Topic.TRADE;
        }
        return null;
    }

    private static boolean incompatible(Topic topic, Set<Part> p) {
        boolean stock = p.contains(Part.STOCK) || p.contains(Part.DEPOT);
        boolean sale = p.contains(Part.TRADE) || p.contains(Part.PAY);
        return switch (topic) {
            case CONVERSION -> !sale || !p.contains(Part.RATE) || p.contains(Part.REFUND) || stock;
            case REFUND -> sale || stock || p.contains(Part.RATE);
            case STOCK -> sale || p.contains(Part.RATE) || p.contains(Part.PERSON);
            case TRADE ->
                    p.contains(Part.RATE)
                            || p.contains(Part.PERSON)
                            || p.contains(Part.DEAL) && !p.contains(Part.TRADE);
        };
    }
}
