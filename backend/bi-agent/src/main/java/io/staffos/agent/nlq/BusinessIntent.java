package io.staffos.agent.nlq;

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
    private enum Part {
        UNSUPPORTED("复购|未售罄|净额|补贴|手续费|成本|利润|运费|运货费|货值|余额|资金|几人|多少人|人数|多少次|次数|客单价"),
        FAILED_TRADE("未付款|未支付|未成交|没成交|取消|撤销|没成|交易失败|付款失败|拒付"),
        VISIT("访问者|来访者|访客|来访|访问|进店|浏览|到访"),
        REFUND("退单|退还|退回|退给|返还|返给|退了|退掉|退到|退的|退多少|还给"),
        STOCK("余下|剩下|剩余|剩|余|积压|压着|压了|没卖掉|没卖出|没售出|未卖出|未售出"),
        DEPOT("仓库|库房|仓内|库内|库里|仓里|在库"),
        DEAL("做成|做了|做"),
        TRADE("卖出|卖掉|售出|卖|成交|交易|生意|成了|出单|出了|下单|下了单|购买|下了|买单"),
        PAY("付了钱|付过钱|付款|付钱|支付|付费|买了|付了"),
        MONEY("金额|款项|款额|价款|总额|钱数|多少元|多少钱|多少款|几元|钱|元"),
        ORDERS("笔数|单数|多少张单|几张单|多少单|几单|多少笔|几笔"),
        ITEMS("件数|多少件|几件|多少货|多少个商品|多少个货品"),
        RATE("百分比|几成|比例|比率|转化|率"),
        COUNT("数量|几个|多少位|多少名"),
        SCALE("规模|多少"),
        GOODS("商品|货品|货物|货|产品"),
        PERSON("消费者|顾客|买家|用户|客户|人"),
        SHOP("店铺|商店"),
        LINK("总共|一共|还在|还有|还|有|着|了|的|给|里|中|后|又|总|占|在|过");

        private final String expression;

        Part(String expression) {
            this.expression = expression;
        }
    }

    // 各分类内部只放词素，捕获组次序与枚举一致。保留空格以便核对原问题中的准确位置。
    private static final Part[] PARTS = Part.values();
    private static final Pattern TERMS =
            Pattern.compile(
                    Stream.of(PARTS)
                            .map(p -> "(" + p.expression + ")")
                            .collect(Collectors.joining("|")));
    private static final Pattern NEGATED = Pattern.compile("未|不|没|非|净|毛|仅|只|取消|排除|去掉|剔除|扣除");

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
