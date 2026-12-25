package io.staffos.agent.nlq;

import io.staffos.agent.nlq.TableVocabulary.Column;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 独立核对模型选列。缺失的限定词、错误的期间和低置信度匹配均不得直接取数。 */
final class TableEvidence {
    private TableEvidence() {}

    private static final Pattern YEAR =
            Pattern.compile("(?<!\\d)((?:19|20)?\\d\\d)(?:年|[ae]|q[1-4])");
    private static final Pattern NUMERIC =
            Pattern.compile("\\d+(?:\\.\\d+)?(?:万亿|亿|万)?(?:元|%|股|块|人次|平方米)");
    private static final Pattern BOUNDARY = Pattern.compile("以上|以下|不超过|不低于|不少于|不高于");
    private static final Pattern LIST = Pattern.compile("和|与|以及|还有|、");
    private static final Set<String> WEAK =
            Set.of(
                    "公司", "股票", "证券", "金额", "数量", "市值", "平均", "增长", "数据", "价格", "月份", "情况", "最新",
                    "成交", "上周", "本周", "去年", "同比", "环比");

    static boolean confirmBoundary(String q) {
        return BOUNDARY.matcher(q).find() && !q.matches(".*(包括边界|含本数|含等号|大于等于|小于等于).*");
    }

    static boolean missing(TableReasoner.Context ctx) {
        var stripped = new StringBuilder(ctx.text());
        for (var condition : ctx.conditions()) {
            stripped.replace(
                    condition.start(),
                    condition.end(),
                    " ".repeat(condition.end() - condition.start()));
        }
        for (var entity : ctx.entities()) {
            stripped.replace(
                    entity.start(), entity.end(), " ".repeat(entity.end() - entity.start()));
        }
        // 日期是过滤条件还是列标题，需要有可定位的列证据。
        var years = Pattern.compile("(?<![0-9])((?:19|20)[0-9]{2})年").matcher(stripped);
        while (years.find()) {
            String year = years.group(1);
            if (ctx.table().columns().stream()
                    .noneMatch(c ->
                            c.name().contains(year)
                                    || c.name().contains(year.substring(2) + "E"))) {
                return true;
            }
        }
        if (stripped.toString().matches(".*(今天|昨天|上个月|过去|近[一二三四五六七八九十0-9]|本季度|去年|今年).*")) {
            return true;
        }
        if (NUMERIC.matcher(stripped).find()
                || stripped.toString().matches(".*(不是|未达到|没超过|不等于|剔除|不要|不含|都超过|都低于|均高于|均小于).*")) {
            return true;
        }
        if (LIST.matcher(stripped).find()
                && ctx.entities().size() < 2
                && ctx.conditions().size() < 2) {
            return true;
        }
        return ctx.entities().isEmpty() && ctx.conditions().isEmpty();
    }

    static boolean supportsTarget(
            TableReasoner.Context ctx,
            Column target,
            char code,
            List<TableIntent.Condition> filters) {
        if (code == 'C') {
            if (target.measure() || target.name().matches(".*(编码|代码|编号).*")) {
                return false;
            }
            String s = ctx.text();
            if (s.matches(".*(多少|几)个?频道.*") && !target.name().matches(".*(频道|电视台|卫视).*")) {
                return false;
            }
            if (s.contains("城市") && !target.name().matches(".*(城市|地区|地域|市名|地市|区域).*")) {
                return false;
            }
            if (s.matches(".*(几家|多少家)(公司|企业|门店|影院).*")
                    && !target.name().matches(".*(公司|企业|店|院|名称|简称|证券|股票).*")) {
                return false;
            }
            return true;
        }
        if (!target.measure() || filters.stream().anyMatch(c -> c.hit().column().equals(target))) {
            return false;
        }
        if (code == 'D'
                && ctx.text()
                        .replace(clean(target.name()), "")
                        .matches(".*(平均|最大|最小|最高|最低|总共|合计|加起来|共卖|总和|之和).*")) {
            return false;
        }
        if (ctx.text().matches(".*总(播放量|销售量|销售额|访问量|票房).*")
                && code == 'D'
                && !target.name().contains("总")) {
            return false;
        }
        return supported(ctx, target, ctx.text());
    }

    static boolean supportsConstraint(
            TableReasoner.Context ctx, Column col, TableReasoner.Constraint threshold) {
        int start = 0;
        for (var previous : ctx.conditions()) {
            if (previous.start() >= threshold.start()) {
                break;
            }
            start = previous.end();
        }
        String clause = ctx.text().substring(start, threshold.start());
        return supported(ctx, col, clause);
    }

    private static String clean(String label) {
        return TableVocabulary.normalize(label)
                .replaceAll("\\([^()]*\\)$", "")
                .replaceAll("%$", "");
    }

    private static String business(String s) {
        return s.replace("房租", "租金")
                .replace("每股收益", "eps")
                .replace("每股盈余", "eps")
                .replace("股票价格", "股价")
                .replace("市净率", "pb")
                .replace("市盈率", "pe")
                .replace("净资产收益率", "roe")
                .replace("营业收入", "营收")
                .replace("增长率", "增速")
                .replace("影片", "电影")
                .replace("第一季度", "q1")
                .replace("第二季度", "q2")
                .replace("第三季度", "q3")
                .replace("第四季度", "q4")
                .replace("收盘价格", "收盘价")
                .replace("上星期", "上周")
                .replace("年", "")
                .replace("最新", "");
    }

    private static boolean supported(TableReasoner.Context ctx, Column selected, String text) {
        String name = clean(selected.name());
        if (name.isEmpty() || text.isBlank()) {
            return false;
        }
        String normalized = business(text);
        String label = business(name);
        var year = YEAR.matcher(name);
        if (year.find()
                && !normalized.contains(year.group(1).substring(year.group(1).length() - 2))) {
            return false;
        }
        if (label.length() >= 2 && normalized.contains(label)) {
            return true;
        }
        if (ctx.table().words().stream()
                .anyMatch(w ->
                        w.value().isEmpty()
                                && w.column().equals(selected)
                                && text.contains(w.word()))) {
            return true;
        }
        for (String period :
                List.of("本周", "上周", "本月", "上月", "累计", "同比", "环比", "q1", "q2", "q3", "q4")) {
            if (label.contains(period) && !normalized.contains(period)) {
                return false;
            }
        }
        int overlap = overlap(normalized, label);
        if (overlap < 2) {
            return false;
        }
        return ctx.table().columns().stream()
                .filter(c -> c.measure() && !c.equals(selected))
                .noneMatch(c -> overlap(normalized, business(clean(c.name()))) >= overlap);
    }

    private static int overlap(String text, String label) {
        for (int n = Math.min(12, label.length()); n >= 2; n--) {
            for (int i = 0; i + n <= label.length(); i++) {
                String phrase = label.substring(i, i + n);
                if (!WEAK.contains(phrase)
                        && !phrase.matches("[0-9.-]+")
                        && text.contains(phrase)) {
                    return n;
                }
            }
        }
        return 0;
    }
}
