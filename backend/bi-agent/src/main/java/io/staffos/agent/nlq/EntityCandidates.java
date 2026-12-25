package io.staffos.agent.nlq;

import io.staffos.agent.nlq.TableVocabulary.Column;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 只在本地对可见维值找证据，发给模型的只有原话中的片段和列号。 */
final class EntityCandidates {
    private EntityCandidates() {}

    record Match(int start, int end, Column column, String value, String evidence, boolean exact) {}

    private static final Pattern COMPANY =
            Pattern.compile("(?:股份有限公司|有限责任公司|集团有限公司|有限公司|控股集团|公司|股份|控股|集团|[(][^()]{1,8}[)])$");
    private static final Pattern CODE = Pattern.compile("[0-9A-Za-z]{2,10}[.](?:sz|sh|hk|us|o|n)");
    private static final Set<String> GENERIC =
            Set.of(
                    "公司", "集团", "中国", "股票", "银行", "证券", "企业", "行业", "城市", "商品", "数量", "合计", "总计",
                    "平均", "最大", "最小", "名称", "市场", "全国", "同比", "环比", "增长", "投资", "客户", "产品", "业务",
                    "其他", "其它", "全部", "本周", "上周", "时间", "日期");

    static List<Match> find(String text, TableVocabulary vocabulary) {
        List<Match> candidates = new ArrayList<>();
        for (var word : vocabulary.words()) {
            if (word.value().isEmpty()) {
                continue;
            }
            String token = word.word();
            if (token.length() > 80 || GENERIC.contains(token) || token.matches("[0-9.,%+/-]+")) {
                continue;
            }
            add(text, word, token, true, candidates);
            aliases(text, word, token, candidates);
        }
        return select(candidates);
    }

    private static void aliases(
            String text, TableVocabulary.Word word, String token, List<Match> candidates) {
        String shortName = COMPANY.matcher(token).replaceFirst("");
        if (CODE.matcher(token).matches()) {
            shortName = token.substring(0, token.indexOf('.'));
        }
        if (!shortName.equals(token) && shortName.length() >= 2 && !GENERIC.contains(shortName)) {
            add(text, word, shortName, false, candidates);
        }
        if (token.endsWith("视频")
                && token.length() >= 4
                && word.column().name().matches(".*(平台|网站|渠道).*")) {
            add(text, word, token.substring(0, token.length() - 2), false, candidates);
        }
        if (token.length() >= 6
                && word.column().name().matches(".*(剧名|电影|影片|名称|片名|作品).*")
                && !text.contains(token)) {
            for (int size = Math.min(token.length() - 1, 10); size >= 4; size--) {
                String prefix = token.substring(0, size);
                if (text.contains(prefix) && prefix.matches("[一-龥]+")) {
                    add(text, word, prefix, false, candidates);
                    break;
                }
            }
        }
        if (token.endsWith("市")
                && token.length() >= 3
                && word.column().name().matches(".*(市|地区|区域).*")) {
            add(text, word, token.substring(0, token.length() - 1), false, candidates);
        }
    }

    private static void add(
            String text,
            TableVocabulary.Word word,
            String key,
            boolean exact,
            List<Match> candidates) {
        int at = text.indexOf(key);
        if (at < 0) {
            return;
        }
        int end = at + key.length();
        if (key.matches("[a-z0-9.]+")
                && (at > 0 && ascii(text.charAt(at - 1))
                        || end < text.length() && ascii(text.charAt(end)))) {
            return;
        }
        candidates.add(new Match(at, end, word.column(), word.value(), key, exact));
    }

    private static boolean ascii(char ch) {
        return ch >= '0' && ch <= '9' || ch >= 'a' && ch <= 'z';
    }

    private static List<Match> select(List<Match> candidates) {
        candidates.sort(
                Comparator.comparingInt((Match m) -> m.start() - m.end())
                        .thenComparing(m -> !m.exact()));
        Map<String, Match> chosen = new LinkedHashMap<>();
        for (var item : candidates) {
            var overlap =
                    chosen.values().stream()
                            .filter(other ->
                                    item.start() < other.end() && item.end() > other.start())
                            .findFirst();
            if (overlap.isPresent()) {
                var other = overlap.get();
                if (item.start() == other.start()
                        && item.end() == other.end()
                        && item.exact() == other.exact()
                        && (!item.column().equals(other.column())
                                || !item.value().equals(other.value()))) {
                    throw new IllegalArgumentException("实体重名，请提供全称");
                }
                continue;
            }
            chosen.putIfAbsent(item.column().field() + "\n" + item.value(), item);
            if (chosen.size() > 12) {
                throw new IllegalArgumentException("请缩小实体范围");
            }
        }
        return chosen.values().stream().sorted(Comparator.comparingInt(Match::start)).toList();
    }
}
