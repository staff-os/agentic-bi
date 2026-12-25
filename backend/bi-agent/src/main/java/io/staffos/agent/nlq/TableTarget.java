package io.staffos.agent.nlq;

import io.staffos.agent.nlq.TableVocabulary.Column;
import io.staffos.semantic.model.Enums.AggFunction;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 问题没有写出列名时，按问法判断要看哪一列：多少钱看价格，什么时候看日期，多少台看数量。对应多列时不替用户选。 */
final class TableTarget {
    private TableTarget() {}

    /**
     * @param counting 数符合条件的记录，而不是读取表里已有的数字
     * @param total 问的是总量。「有几台」要的是各条记录的数量之和
     */
    record Choice(Column column, boolean counting, boolean total) {}

    /** 一类问法和对应的列名。 */
    private enum Kind {
        PEOPLE("(?:多少|几)个?(?:人|员工|职工)|(?:多少|几)[名位]|人数", "人数|[(]人[)]|名额"),
        MONEY("多少钱|几块钱|多少元|价格|价钱|售价|单价|定价|报价|价位|费用|收费|经费|资金|金额|投资额", "价|费|金额|资金|投资|[(][十百千万亿]*元"),
        WHEN("什么时候|何时|几时|哪一?年|哪一?天|日期|时间|年份", "日期|时间|年月|年份|[版产]年|有效期"),
        CODE("代码|编号|编码|号码", "代码|编号|编码|号码");

        private final Pattern asked;
        private final Pattern label;

        Kind(String asked, String label) {
            this.asked = Pattern.compile(asked);
            this.label = Pattern.compile(label);
        }
    }

    private static final Pattern PLAIN = Pattern.compile("多少钱|几块钱|什么时候|何时|哪一?年");
    private static final String CLASSIFIER = "[个家部只支座款条笔所种名位项辆间档张艘单台套件把本瓶份根枚块盒包册幅棵株副双对箱桶袋卷盏]";
    private static final Pattern QUANTITY =
            Pattern.compile(
                    "(?:多少|几)[个只支座条辆张艘台套件把本瓶份根枚块盒包册幅棵株副双对箱桶袋卷盏](?!类|种)|(?:多少|几)\\s|有多少|数量|总数|[件台套]数");
    private static final Pattern NEEDED = Pattern.compile("招|需|缺|买|购|采购|申请|库存|存");
    private static final Pattern THING =
            Pattern.compile("名称|品名|品种|货物|物品|物资|产品|商品|设备|仪器|器材|材料|药品|耗材|配件|书名|型号|规格|岗位|职位|动物|植物");
    private static final Pattern STOCK =
            Pattern.compile("(?:数量|台数|件数|套数|册数|库存|采购量)(?:[(].*)?$|^数量|数量");
    private static final Pattern HOW_MANY =
            Pattern.compile("(?:多少|几)(?:" + CLASSIFIER + ")?\\s*(\\p{IsHan}{1,10})");
    private static final Pattern MANY_LAST =
            Pattern.compile(
                    "(\\p{IsHan}{1,12}?)(?:一共|总共|总计|共计|共|到底|大概|目前|会|可以|能|达到)*(?:有|是|为)?(?:多少|几)"
                            + CLASSIFIER
                            + "?(?!(?![是在被的呢了啊呀吗])\\p{IsHan}{2})");
    private static final Pattern MANY_NAMED = Pattern.compile("(\\p{IsHan}{1,12}?)(?:数量|总数|个数|家数)");

    /** 「多少个出版单位是某社的光盘」要数的是最后说的光盘。 */
    private static final Pattern LAST =
            Pattern.compile("(?:多少|几)" + CLASSIFIER + ".* (\\p{IsHan}{2,10}?)[吗呢呀啊?。]*$");

    private static final Pattern MEASURED =
            Pattern.compile("(?:多少|几)(公里|公斤|万元|人次|[页集年天户吨米升斤岁分度人])");

    /** 列名里也会出现、但说的是动作或范围的词。 */
    private static final Pattern NOT_OBJECT =
            Pattern.compile(
                    "名称|数量|一共|总共|所在|计划|.*(?:被抽|抽检|抽查|检验|检测|生产|招聘|申请|举办|购买|采购|出版|销售|是|为|有|在|被|要).*");

    /** 同一类对象的不同叫法。只有找不到字面相同的列时才使用。 */
    private static final List<Pattern> ALIKE =
            List.of(
                    Pattern.compile("公司|企业|单位|厂家|厂商|商家|商户|机构|经营者"),
                    Pattern.compile("股票|证券|公司|企业"),
                    Pattern.compile("书籍|图书|书名|题名|书"),
                    Pattern.compile("项目|工程|课题|选题"),
                    Pattern.compile("产品|商品|货物|货品|样品|物品|食品|品名|品种"),
                    Pattern.compile("药品|药|品名"),
                    Pattern.compile("职位|岗位|职务"),
                    Pattern.compile("客户|顾客|用户"),
                    Pattern.compile("电影|影片|片名"));

    /**
     * @param rest 已经识别的部分替换成空格后的问题
     * @param bound 已经用来筛选的列。数「结论」等于同意的有几条时，要数的不是结论
     */
    static @Nullable Choice find(String rest, TableVocabulary dict, Collection<Column> bound) {
        var measures =
                dict.columns().stream().filter(c -> c.measure() && !bound.contains(c)).toList();
        Column unit = measured(rest, measures);
        if (unit != null) {
            return new Choice(unit, false, false);
        }
        String asked = without(rest, bound);
        var kinds =
                List.of(Kind.values()).stream().filter(k -> k.asked.matcher(asked).find()).toList();
        if (kinds.size() > 1) {
            return null;
        }
        if (kinds.size() == 1) {
            Kind kind = kinds.getFirst();
            Column column = labelled(asked, measures, kind.label);
            if (column == null && kind == Kind.PEOPLE && NEEDED.matcher(asked).find()) {
                column = labelled(asked, measures, STOCK);
            }
            return column == null ? null : new Choice(column, false, kind == Kind.PEOPLE);
        }
        Column stock = labelled(asked, measures, STOCK);
        Column object = object(rest, dict, bound);
        if (object != null) {
            if (stock == null) {
                return new Choice(object, true, false);
            }
            if (stated(asked, stock)) {
                return new Choice(stock, false, true);
            }
            // 「申请多少设备」可能是数量之和，也可能是有几种设备。
            return NEEDED.matcher(asked).find() ? null : new Choice(object, true, false);
        }
        if (stock == null || bound.isEmpty() || !QUANTITY.matcher(asked).find() || named(asked)) {
            return null;
        }
        // 只说了科室、没说是什么东西时，不知道要数记录还是加总数量。
        return bound.stream().anyMatch(c -> THING.matcher(c.name()).find()) || asked.contains("数量")
                ? new Choice(stock, false, true)
                : null;
    }

    /** 「口岸一共有多少」对应「口岸数量」，不用再数记录。 */
    private static boolean stated(String asked, Column stock) {
        String subject =
                TableVocabulary.normalize(stock.name())
                        .replaceAll("(?:数量|总数|台数|件数|套数|册数|数)(?:[(].*)?$", "");
        return subject.length() >= 2 && asked.contains(subject);
    }

    private static String without(String rest, Collection<Column> bound) {
        String text = rest;
        for (var column : bound) {
            String label = TableVocabulary.normalize(column.name());
            for (String name : List.of(label, label.replaceAll("(?:名称|[(].*)$", ""))) {
                text = name.length() < 2 ? text : text.replace(name, " ");
            }
        }
        return text;
    }

    /** 问题写了一个数值列，又问了另一类内容，例如既问数量又问多少钱。「市值是多少钱」问的是同一件事。 */
    static boolean another(String rest, Column column) {
        String label = TableVocabulary.normalize(column.name());
        List<Kind> own =
                List.of(Kind.values()).stream().filter(k -> k.label.matcher(label).find()).toList();
        boolean other = !own.isEmpty() || STOCK.matcher(label).find();
        return other
                && PLAIN.matcher(rest)
                        .results()
                        .map(m -> m.group())
                        .anyMatch(
                                word -> own.stream().noneMatch(k -> k.asked.matcher(word).find()));
    }

    /** 「多少个设备」说了要数的对象，但没有对应的列。 */
    private static boolean named(String rest) {
        var m = HOW_MANY.matcher(rest);
        while (m.find()) {
            if (ALIKE.stream().anyMatch(p -> p.matcher(m.group(1)).lookingAt())) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable Column measured(String rest, List<Column> measures) {
        var m = MEASURED.matcher(rest);
        if (!m.find()) {
            return null;
        }
        String unit = m.group(1);
        var found =
                measures.stream()
                        .filter(c -> {
                            String label = TableVocabulary.normalize(c.name());
                            return label.contains(unit + "数")
                                    || label.matches(".*[(]" + unit + "[)]")
                                    || unit.equals("年") && label.endsWith("年限");
                        })
                        .toList();
        return found.size() == 1 ? found.getFirst() : null;
    }

    /** 同类的列只有一个时采用；有多个时，问题里的字必须能区分出一个。 */
    private static @Nullable Column labelled(String rest, List<Column> measures, Pattern label) {
        var found =
                measures.stream()
                        .filter(c -> label.matcher(TableVocabulary.normalize(c.name())).find())
                        .toList();
        if (found.size() <= 1) {
            return found.isEmpty() || closer(rest, found.getFirst(), measures)
                    ? null
                    : found.getFirst();
        }
        int best = found.stream().mapToInt(c -> shared(rest, c)).max().orElse(0);
        var closest = found.stream().filter(c -> shared(rest, c) == best).toList();
        return best >= 2 && closest.size() == 1 ? closest.getFirst() : null;
    }

    /** 问题里的说法更像另一列，例如问「计划招聘人数」而另有「原招聘计划数」。 */
    private static boolean closer(String rest, Column chosen, List<Column> measures) {
        String label = TableVocabulary.normalize(chosen.name());
        for (var other : measures) {
            String name = TableVocabulary.normalize(other.name());
            for (int i = 0; !other.equals(chosen) && i + 2 <= name.length(); i++) {
                String part = name.substring(i, i + 2);
                if (part.matches("\\p{IsHan}{2}") && !label.contains(part) && rest.contains(part)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int shared(String text, Column column) {
        String label = TableVocabulary.normalize(column.name());
        for (int size = Math.min(label.length(), 12); size >= 2; size--) {
            for (int i = 0; i + size <= label.length(); i++) {
                if (text.contains(label.substring(i, i + size))) {
                    return size;
                }
            }
        }
        return 0;
    }

    /** 问题要数的对象对应的维度列；说不清或对应多列时返回 null。 */
    static @Nullable Column object(String text, TableVocabulary dict, Collection<Column> bound) {
        String rest = text.replaceAll("[(][^()]*[)]", "");
        var dims =
                dict.dimensions().stream()
                        .filter(d -> d.metric(AggFunction.COUNT) != null && !bound.contains(d))
                        .toList();
        for (Pattern phrase : List.of(HOW_MANY, LAST, MANY_LAST, MANY_NAMED)) {
            var m = phrase.matcher(rest);
            while (m.find()) {
                String noun = m.group(1);
                if (bound.stream().anyMatch(c -> filter(noun, c))) {
                    continue;
                }
                Column column = object(noun, rest, dims, phrase == HOW_MANY);
                if (column != null) {
                    return column;
                }
            }
        }
        return null;
    }

    /** 「出版单位是」说的是筛选条件，不是要数的对象。 */
    private static boolean filter(String noun, Column column) {
        String label = TableVocabulary.normalize(column.name()).replaceAll("名称$", "");
        return label.length() >= 2
                && noun.startsWith(label)
                && noun.substring(label.length()).matches("[为是在].*|");
    }

    private static @Nullable Column object(
            String noun, String rest, List<Column> dims, boolean leading) {
        int best = 0;
        List<Column> found = List.of();
        for (int size = Math.min(noun.length(), 10); size >= 2 && best == 0; size--) {
            for (int k = 0; k + size <= noun.length(); k++) {
                int i = leading ? k : noun.length() - size - k;
                String part = noun.substring(i, i + size);
                if (NOT_OBJECT.matcher(part).matches()) {
                    continue;
                }
                found =
                        dims.stream()
                                .filter(d -> TableVocabulary.normalize(d.name()).contains(part))
                                .filter(d -> !d.name().matches(".*(?:日期|时间|备注|说明|地址)$"))
                                .toList();
                var same =
                        found.stream()
                                .filter(d ->
                                        TableVocabulary.normalize(d.name()).equals(part + "名称"))
                                .toList();
                if (same.size() == 1) {
                    return same.getFirst();
                }
                if (!found.isEmpty()) {
                    best = size;
                    break;
                }
            }
        }
        if (found.isEmpty()) {
            for (var alike : ALIKE) {
                if (alike.matcher(noun).find()) {
                    found = dims.stream().filter(d -> alike.matcher(d.name()).find()).toList();
                    if (!found.isEmpty()) {
                        break;
                    }
                }
            }
        }
        return only(found, rest);
    }

    private static @Nullable Column only(List<Column> found, String rest) {
        if (found.size() == 1) {
            return found.getFirst();
        }
        var names =
                found.stream()
                        .filter(d -> d.name().matches(".*(?:名称|简称|姓名|书名|品名)(?:[(（].*)?"))
                        .toList();
        if (names.size() == 1) {
            return names.getFirst();
        }
        // 「几家公司生产」指生产企业，不是承检机构。
        int best = found.stream().mapToInt(d -> shared(rest, d)).max().orElse(0);
        var closest = found.stream().filter(d -> shared(rest, d) == best).toList();
        return best >= 2 && closest.size() == 1 ? closest.getFirst() : null;
    }
}
