package io.staffos.agent.nlq;

import io.staffos.agent.nlq.TableVocabulary.Column;
import io.staffos.agent.nlq.TableVocabulary.Hit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 问题里的名称与维值写法略有不同时补充识别。只采用唯一对应的维值，有歧义的留给未读检查去追问。 */
final class TableNames {
    private TableNames() {}

    /** 公司后缀、行政区后缀、标点和计量单位的写法不影响名称本身。 */
    private static final Pattern VARIANT =
            Pattern.compile(
                    "股份有限|有限责任|有限|毫升|毫米|厘米|公斤|千克|(?<=[0-9])克|(?<=\\p{IsHan}{2})[省市县牌]|[\"“”'‘’()\\[\\]{}<>《》「」·•・\\-—_、,，。:：;；]");

    private static final Pattern ENTERPRISE = Pattern.compile("(?:公司|集团)$");

    /** 去掉这些词以后没有剩下内容的片段，不能用来认定一个维值。 */
    private static final Pattern GENERIC =
            Pattern.compile(
                    "公司|企业|单位|集团|项目|产品|商品|工程|中心|建设|管理|服务|技术|研究|系统|设备|仪器|学校|学院|医院|大学|岗位|职位|人员|招聘|生产|销售|材料|数量|名称|价格|金额"
                        + "|规格|型号|标准|要求|日期|时间|地区|部门|机构|中国|全国|国家|科技|发展|检测|检验|使用|专用|一次性|出版社|出版|以上|以下|相关|其他|其它|专业|工作|教育|文化");

    private static final int LONGEST = 60;
    private static final int MANY = 5000;

    /** 折叠写法后的文本，每个字都能还原到原文位置。 */
    record Folded(String text, int[] from, int[] to) {}

    private record Name(Column column, String value) {}

    private record Span(int from, int to) {}

    /**
     * @param all 全部维值连在一起，先用它排除没有出现过的片段
     */
    private record Catalog(Map<Name, String> names, String all, TableVocabulary dict) {}

    static Folded fold(String text) {
        var out = new StringBuilder();
        int[] from = new int[text.length() + 1];
        int[] to = new int[text.length() + 1];
        var m = VARIANT.matcher(text);
        int at = 0;
        while (m.find()) {
            at = copy(text, at, m.start(), out, from, to);
            String unit =
                    switch (m.group()) {
                        case "毫升" -> "ml";
                        case "毫米" -> "mm";
                        case "厘米" -> "cm";
                        case "公斤", "千克" -> "kg";
                        case "克" -> "g";
                        default -> "";
                    };
            for (char c : unit.toCharArray()) {
                from[out.length()] = at;
                to[out.length()] = m.end();
                out.append(c);
            }
            at = m.end();
        }
        copy(text, at, text.length(), out, from, to);
        return new Folded(out.toString(), from, to);
    }

    private static int copy(
            String text, int start, int end, StringBuilder out, int[] from, int[] to) {
        for (int i = start; i < end; i++) {
            from[out.length()] = i;
            to[out.length()] = i + 1;
            out.append(text.charAt(i));
        }
        return end;
    }

    static List<Hit> complete(String text, TableVocabulary dict, List<Hit> exact) {
        var hits = new ArrayList<>(exact);
        if (dict.words().size() <= MANY) {
            variants(text, dict, hits);
            fragments(text, dict, hits);
        }
        thresholds(text, dict, hits);
        repeated(text, hits);
        hits.sort(Comparator.comparingInt(Hit::start));
        return hits;
    }

    /** 同一个维值出现在两列时，问题提到了其中一列的名称才能确定。 */
    private static void repeated(String text, List<Hit> hits) {
        var rest = new StringBuilder(text);
        hits.forEach(h -> rest.replace(h.start(), h.end(), " ".repeat(h.end() - h.start())));
        for (var hit : List.copyOf(hits)) {
            var same =
                    hits.stream()
                            .filter(h ->
                                    h.entity() && h.start() == hit.start() && h.end() == hit.end())
                            .toList();
            if (same.size() > 1) {
                var named =
                        same.stream().filter(h -> mentioned(rest.toString(), h.column())).toList();
                if (named.size() == 1) {
                    hits.removeAll(same);
                    hits.add(named.getFirst());
                }
            }
        }
    }

    private static boolean mentioned(String rest, Column column) {
        String label = TableVocabulary.normalize(column.name()).replaceAll("名称$", "");
        for (int i = 0; i + 2 <= label.length(); i++) {
            if (rest.contains(label.substring(i, i + 2))) {
                return true;
            }
        }
        return false;
    }

    private static void variants(String text, TableVocabulary dict, List<Hit> hits) {
        var said = fold(text);
        Map<Span, Set<Name>> found = new LinkedHashMap<>();
        for (var word : dict.words()) {
            if (word.value().isEmpty()) {
                continue;
            }
            String name = fold(word.word()).text();
            for (String form :
                    new LinkedHashSet<>(List.of(name, ENTERPRISE.matcher(name).replaceFirst("")))) {
                if (form.length() < (form.matches(".*\\p{IsHan}.*") ? 3 : 5) || generic(form)) {
                    continue;
                }
                for (int i = said.text().indexOf(form);
                        i >= 0;
                        i = said.text().indexOf(form, i + 1)) {
                    if (whole(said.text(), i, i + form.length())) {
                        var span = new Span(said.from()[i], said.to()[i + form.length() - 1]);
                        found.computeIfAbsent(span, k -> new LinkedHashSet<>())
                                .add(new Name(word.column(), word.value()));
                    }
                }
            }
        }
        found.entrySet().stream()
                .sorted(Comparator.comparingInt(e -> e.getKey().from() - e.getKey().to()))
                .forEach(e -> {
                    var span = e.getKey();
                    var overlapping =
                            hits.stream()
                                    .filter(h -> h.start() < span.to() && h.end() > span.from())
                                    .toList();
                    boolean wider =
                            overlapping.stream()
                                    .allMatch(h ->
                                            span.from() <= h.start()
                                                    && span.to() >= h.end()
                                                    && span.to() - span.from()
                                                            > h.end() - h.start());
                    if (wider && e.getValue().size() == 1) {
                        hits.removeAll(overlapping);
                        hits.add(hit(span, e.getValue().iterator().next()));
                    }
                });
    }

    private static Hit hit(Span span, Name name) {
        return new Hit(span.from(), span.to(), name.column(), name.value());
    }

    /** 「教学楼」只出现在一个维值里时，可以认定说的就是它。 */
    private static void fragments(String text, TableVocabulary dict, List<Hit> hits) {
        Map<Name, String> names = new LinkedHashMap<>();
        for (var word : dict.words()) {
            if (!word.value().isEmpty()) {
                names.putIfAbsent(
                        new Name(word.column(), word.value()),
                        fold(TableVocabulary.normalize(word.value())).text());
            }
        }
        var catalog = new Catalog(names, String.join("\n", names.values()), dict);
        boolean[] taken = new boolean[text.length() + 1];
        taken[text.length()] = true;
        hits.forEach(h -> Arrays.fill(taken, h.start(), h.end(), true));
        int start = 0;
        for (int i = 0; i <= text.length(); i++) {
            if (taken[i]) {
                if (i - start >= 3) {
                    fragment(text, new Span(start, i), catalog, hits);
                }
                start = i + 1;
            }
        }
    }

    private static void fragment(String text, Span within, Catalog catalog, List<Hit> hits) {
        if (within.to() - within.from() < 3) {
            return;
        }
        var said =
                fold(text.substring(within.from(), Math.min(within.to(), within.from() + LONGEST)));
        String s = said.text();
        for (int size = s.length(); size >= 3; size--) {
            for (int i = 0; i + size <= s.length(); i++) {
                String part = s.substring(i, i + size);
                if (!catalog.all().contains(part)
                        || !telling(part, catalog.dict())
                        || !whole(s, i, i + size)) {
                    continue;
                }
                var owners =
                        catalog.names().entrySet().stream()
                                .filter(e -> e.getValue().contains(part))
                                .map(Map.Entry::getKey)
                                .limit(2)
                                .toList();
                if (owners.isEmpty()) {
                    continue;
                }
                if (owners.size() == 1) {
                    var span =
                            new Span(
                                    within.from() + said.from()[i],
                                    within.from() + said.to()[i + size - 1]);
                    hits.add(hit(span, owners.getFirst()));
                    fragment(text, new Span(within.from(), span.from()), catalog, hits);
                    fragment(text, new Span(span.to(), within.to()), catalog, hits);
                }
                return;
            }
        }
    }

    private static boolean telling(String part, TableVocabulary dict) {
        return part.matches(".*\\p{IsHan}{2}.*|[a-z0-9.]{5,}")
                && !generic(part)
                && !EntityNames.place(part)
                && TableUnread.meaningful(part)
                && dict.columns().stream()
                        .noneMatch(c -> TableVocabulary.normalize(c.name()).contains(part));
    }

    private static boolean generic(String text) {
        return GENERIC.matcher(text).replaceAll("").length() < 2;
    }

    private static boolean whole(String text, int from, int to) {
        return !(from > 0 && code(text.charAt(from - 1)) && code(text.charAt(from)))
                && !(to < text.length() && code(text.charAt(to)) && code(text.charAt(to - 1)));
    }

    private static boolean code(char c) {
        return c < 128 && Character.isLetterOrDigit(c);
    }

    /** 「座位超过50个」里的座位对应「座位数」。只在紧接着比较条件时认列名的一部分。 */
    private static void thresholds(String text, TableVocabulary dict, List<Hit> hits) {
        var m = TableIntent.COMPARISON.matcher(text);
        while (m.find()) {
            if (m.group(1).matches("[为是在]") && m.group(5) == null) {
                continue;
            }
            int end = m.start();
            while (end > 0 && "也都已了要能是在又".indexOf(text.charAt(end - 1)) >= 0) {
                end--;
            }
            int at = m.start();
            int floor =
                    hits.stream().filter(h -> h.start() < at).mapToInt(Hit::end).max().orElse(0);
            int stop = end;
            if (hits.stream().anyMatch(h -> h.start() < m.end() && h.end() > at)) {
                continue;
            }
            for (int from = Math.max(floor, stop - 12); from <= stop - 2; from++) {
                Column column = measure(text.substring(from, stop), dict);
                if (column != null) {
                    hits.add(new Hit(from, stop, column, ""));
                    break;
                }
            }
        }
    }

    private static @Nullable Column measure(String part, TableVocabulary dict) {
        if (part.matches("金额|数量|合计|总计|平均")) {
            return null;
        }
        var found =
                dict.columns().stream()
                        .filter(c ->
                                c.measure() && TableVocabulary.normalize(c.name()).contains(part))
                        .toList();
        return found.size() == 1 ? found.getFirst() : null;
    }
}
