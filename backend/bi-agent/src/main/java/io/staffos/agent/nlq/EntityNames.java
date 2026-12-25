package io.staffos.agent.nlq;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 一个维度的全部取值，以及用户可能使用的简称。 */
final class EntityNames {
    private static final Pattern BRACKETS = Pattern.compile("[（(\\[【][^）)\\]】]*[）)\\]】]");
    private static final Pattern COMPANY =
            Pattern.compile("(?:控股|投资)?(?:集团)?(?:股份)?(?:有限)?(?:责任)?公司$|集团$|（?有限合伙）?$");
    private static final Pattern INDUSTRY =
            Pattern.compile(
                    "(?:新能源|新材料|科技|技术|信息|网络|电子|电器|电气|机械|机电|设备|制造|实业|工业|工程|建设|建筑|建材|钢铁|化工|材料"
                        + "|教育|培训|文化|传媒|广告|金融|保险|租赁|地产|置业|物业|酒店|餐饮|旅游|零售|百货|服饰|服装|家居|纺织|农业|生物|通信|软件|数据|贸易|商贸|物流|供应链|运输|食品|医药|制药|医疗|汽车|能源|环保|服务|咨询|发展|控股|投资|电动汽车服务)$");
    private static final String PROVINCES =
            "北京|天津|上海|重庆|河北|山西|辽宁|吉林|黑龙江|江苏|浙江|安徽|福建|江西|山东|河南|湖北|湖南|广东|海南|四川|贵州|云南"
                    + "|陕西|甘肃|青海|台湾|内蒙古|广西|西藏|宁夏|新疆|香港|澳门";
    private static final Pattern PLACE_PREFIX =
            Pattern.compile("^(?:(?:" + PROVINCES + ")省?市?|\\p{IsHan}{2,3}[省市])(?=\\p{IsHan}{2,})");
    private static final Pattern PLACE =
            Pattern.compile(
                    "(?:"
                            + PROVINCES
                            + "|华[东南西北中]|东北|西[南北]|广州|深圳|杭州|南京|苏州|武汉|成都|西安|郑州|长沙|青岛|宁波|厦门|合肥|济南|沈阳|大连"
                            + "|哈尔滨|长春|石家庄|太原|南昌|福州|昆明|贵阳|南宁|海口|兰州|无锡|佛山|东莞|珠海)[省市区]?|\\p{IsHan}{2,4}[省市区县]");
    private static final Pattern PLACE_DIMENSION = Pattern.compile(".*(?:省|市|区|县|城|地).*");

    private final List<String> values;
    private final Map<String, Set<String>> shorts = new LinkedHashMap<>();

    EntityNames(String dimension, List<String> values) {
        this.values = values;
        String suffix = commonSuffix(values);
        for (String value : values) {
            for (String form : forms(dimension, value, suffix)) {
                shorts.computeIfAbsent(key(form), k -> new LinkedHashSet<>()).add(value);
            }
        }
    }

    List<String> values() {
        return values;
    }

    /** 省份、城市和大区名常是其他名称的开头，不能只凭开头相同就当作简称。 */
    static boolean place(String word) {
        return PLACE.matcher(word).matches();
    }

    /** 全称相同的取值。 */
    List<String> exact(String word) {
        return values.stream().filter(v -> v.equalsIgnoreCase(word)).toList();
    }

    /** 简称相同的取值，例如「华兴」对应「上海华兴建材有限公司」。 */
    Collection<String> shortened(String word) {
        Set<String> found = shorts.getOrDefault(key(word), Set.of());
        if (found.isEmpty() || word.length() < 2) {
            return found;
        }
        // 「安捷」是「安捷机电」的简称时，「安捷消防」也要列出来，不能替用户选定。
        Set<String> all = new LinkedHashSet<>(found);
        shorts.forEach((form, named) -> {
            if (form.startsWith(key(word))) {
                all.addAll(named);
            }
        });
        values.stream().filter(v -> key(v).startsWith(key(word))).forEach(all::add);
        return all;
    }

    /** 取自全称一部分的说法：开头几个字，开头加末尾一两个字，或中间至少三个字。 */
    List<String> partial(String word) {
        if (!word.matches("\\p{IsHan}{2,}.*")) {
            return List.of();
        }
        List<String> starts = values.stream().filter(v -> v.startsWith(word)).toList();
        if (!starts.isEmpty()) {
            return starts;
        }
        for (int tail = 1; tail <= 2 && word.length() - tail >= 3; tail++) {
            String head = word.substring(0, word.length() - tail);
            String end = word.substring(word.length() - tail);
            List<String> joined =
                    values.stream().filter(v -> v.startsWith(head) && v.endsWith(end)).toList();
            if (!joined.isEmpty()) {
                return joined;
            }
        }
        return word.length() < 3
                ? List.of()
                : values.stream().filter(v -> v.contains(word)).toList();
    }

    private static String key(String word) {
        return word.toLowerCase(Locale.ROOT);
    }

    private static Set<String> forms(String dimension, String value, String suffix) {
        Set<String> out = new LinkedHashSet<>();
        if (value.length() == 1 && dimension.matches(".*(?:级别?|等级|类别?|类型|分类)$")) {
            out.add(value + "级");
            out.add(value + "类");
            return out;
        }
        List<String> bases = new ArrayList<>();
        String plain = BRACKETS.matcher(value).replaceAll("").strip();
        bases.add(plain);
        if (!suffix.isEmpty() && plain.endsWith(suffix)) {
            bases.add(plain.substring(0, plain.length() - suffix.length()));
        }
        String company = COMPANY.matcher(plain).replaceFirst("");
        if (!company.equals(plain)) {
            bases.add(company);
            String local = PLACE_PREFIX.matcher(company).replaceFirst("");
            bases.add(local);
            for (String name : List.of(company, local)) {
                String brand = name;
                for (int i = 0; i < 3; i++) {
                    String next = INDUSTRY.matcher(brand).replaceFirst("");
                    if (next.length() < 2) {
                        break;
                    }
                    brand = next;
                }
                bases.add(brand);
            }
        } else if (PLACE_DIMENSION.matcher(dimension).matches()) {
            bases.add(plain.replaceFirst("(?:壮族|回族|维吾尔)?(?:特别行政区|自治区|自治州|地区|大区|[省市区县])$", ""));
        } else {
            bases.add(plain.replaceFirst("(?:分公司|门店|中心|[店站仓厂部])$", ""));
        }
        for (String form : bases) {
            if (form.length() >= 2 && !form.equalsIgnoreCase(value)) {
                out.add(form);
            }
        }
        return out;
    }

    private static String commonSuffix(List<String> values) {
        if (values.size() < 3) {
            return "";
        }
        String suffix = values.getFirst();
        for (String v : values) {
            while (!v.endsWith(suffix)) {
                suffix = suffix.substring(1);
            }
        }
        return suffix.matches("\\p{IsHan}{2,}") ? suffix : "";
    }
}
