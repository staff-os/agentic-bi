package io.staffos.agent.nlq;

import io.staffos.semantic.model.Metric;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Words of a question that nothing recognized. Leaving out 新客 in 上周新客的GMV would show everybody's
 * GMV, so such words are asked about. Everyday words that do not change the figures are ignored.
 */
final class Leftover {
    /**
     * An unread word.
     *
     * @param at where it starts
     */
    record Word(int at, String text, @Nullable Metric target) {
        Word(int at, String text) {
            this(at, text, null);
        }
    }

    /** Calculations over a metric that cannot be asked for yet. */
    private static final Pattern COMPUTED =
            Pattern.compile(
                    "人均|周均|月均|平均值?|均值|中位数|贡献[度率]|(?:增|降|涨|跌)(?:速|幅)|增长率|变化率|目标(?:完成率|达成率)?|完成率|达成率");

    /** Everyday words, longest first within the alternation. */
    private static final Pattern EVERYDAY =
            Pattern.compile(
                    "(?:"
                            + Everyday.WORDS.stream()
                                    .sorted(
                                            java.util.Comparator.comparingInt(String::length)
                                                    .reversed())
                                    .map(Leftover::everyday)
                                    .collect(java.util.stream.Collectors.joining("|"))
                            + ")(?!率)",
                    Pattern.CASE_INSENSITIVE);

    /** 「报告厅」「业务员」「图书」是另一个词，不能只当作报告、业务和图，否则剩下的一个字会被漏掉。 */
    private static String everyday(String word) {
        return switch (word) {
            case "原因" -> "原因(?!个?数)";
            case "报告", "业务", "商品", "产品", "公司", "数据", "经营", "图" -> word + "(?![厅会员线部组处队店仓库书纸片册])";
            default -> Pattern.quote(word);
        };
    }

    /** 「高不高」一类评价不改变统计范围。 */
    static final Pattern EVAL_QUESTION = Pattern.compile("([高低多少大小好行稳])不\\1");

    private static final Pattern TOKEN =
            Pattern.compile("(?:[\\p{IsHan}A-Za-z0-9_%％]|(?<=[0-9])[./:](?=[0-9]))+");
    private static final String EDGES = "的地得在里内有和与及按各每个是为看从到给把将都还再也只那这了吗呢吧啊呀哦嘛我你请让用以之且但并或又名位";

    /** 不能忽略的单字限定或计量词，例如「未支付订单数」「GMV率」。 */
    private static final Pattern NARROWING =
            Pattern.compile("[未非无净毛](?=\\s)|[率额费价税量]|[退卖]了?|[有无]效");

    /** An exclusion of something that is not a known value, e.g. 不含周末. */
    private static final Pattern LEFT_OUT =
            Pattern.compile("(?<![解免扣去清])除(?!以)[了去开]?|不含|不包括|不包含|不算|不计|排除|剔除|扣除|[以之除]外");

    private static final Pattern LEFT_OUT_SPAN =
            Pattern.compile("除(?:(?!以外|之外|外).)*(?:以外|之外|外)|[^，,的\\s）)]*?(?=的|[，,\\s）)]|$)");

    private static final Pattern WHOLE = Pattern.compile("到[账货店期]|有效|用户");

    private Leftover() {}

    /** An exclusion nothing recognized, or null. */
    static @Nullable Word leftOut(String question, String unread) {
        Matcher m = LEFT_OUT.matcher(unread);
        if (!m.find()) {
            return null;
        }
        Matcher span = LEFT_OUT_SPAN.matcher(question).region(m.start(), question.length());
        String text = span.lookingAt() && span.end() >= m.end() ? span.group() : m.group();
        return new Word(m.start(), text);
    }

    /**
     * The first calculation asked for that cannot be done, or null.
     *
     * @param compared whether the period to compare with is known, which is all that 增速 needs
     */
    static @Nullable String computed(String unread, boolean compared) {
        Matcher m = COMPUTED.matcher(unread);
        while (m.find()) {
            if (!compared || !rate(m.group())) {
                return m.group();
            }
        }
        return null;
    }

    /** Whether a calculation is a change that only lacks the period to compare with. */
    static boolean rate(String word) {
        return word.matches("[增降涨跌][速幅]|增长率|变化率");
    }

    /**
     * @param unread the question with everything recognized blanked out
     */
    static List<Word> words(String unread) {
        String s = EVERYDAY.matcher(unread).replaceAll(m -> " ".repeat(m.group().length()));
        s = EVAL_QUESTION.matcher(s).replaceAll(m -> " ".repeat(m.group().length()));
        List<Word> out = new ArrayList<>();
        Matcher m = TOKEN.matcher(s);
        while (m.find()) {
            int from = m.start();
            int to = m.end();
            while (from < to
                    && EDGES.indexOf(s.charAt(from)) >= 0
                    && !(s.charAt(from) == '地' && named(s, from, to))
                    && !WHOLE.matcher(s).region(from, to).lookingAt()) {
                from++;
            }
            while (to > from && EDGES.indexOf(s.charAt(to - 1)) >= 0 && !classified(s, from, to)) {
                to--;
            }
            Matcher narrowing =
                    NARROWING.matcher(unread).region(from, m.end()).useTransparentBounds(true);
            if (to - from < 2 && narrowing.lookingAt()) {
                out.add(new Word(from, narrowing.group()));
            } else if (to - from >= 2 || to > from && Character.isDigit(s.charAt(from))) {
                // 单个数字也是条件，漏掉「5所医院」里的 5 会多给结果。
                out.add(new Word(from, s.substring(from, to)));
            }
        }
        return out;
    }

    /** 「地推」「地铁」里的地不是助词，去掉后只剩一个字，会被当作没有意义而漏掉条件。 */
    private static boolean named(String s, int from, int to) {
        return to - from >= 2 && EDGES.indexOf(s.charAt(from + 1)) < 0;
    }

    /** 「席位」里的位和「基地」里的地不能当成虚词删掉，否则两字专名只剩一个字。 */
    private static boolean classified(String s, int from, int to) {
        char last = s.charAt(to - 1);
        return (last == '位' || last == '名' || last == '地')
                && to - from >= 2
                && s.substring(to - 2, to - 1).matches("\\p{IsHan}")
                && !s.substring(from, to - 1).matches("[一二两三四五六七八九十几哪每各这那多]+");
    }

    /** 没有指标时，「出了多少台」里的单字也可能在说要看什么，比 {@link #words} 更严格，只放过日常用语和虚词。 */
    static boolean anything(String unread) {
        String s = EVERYDAY.matcher(unread).replaceAll(" ");
        return EVAL_QUESTION
                .matcher(s)
                .replaceAll(" ")
                .codePoints()
                .anyMatch(c -> Character.isLetterOrDigit(c) && EDGES.indexOf(c) < 0 && c != '分');
    }

    private static final class Everyday {
        static final List<String> WORDS =
                List.of(
                        """
                        帮我 帮忙 麻烦 麻烦了 老板 领导 要看 我想 想要 想看 想知道 想了解 了解 知道 需要 可以 能否 能不能 是否 有没有 有无 告诉 给我 看看 看一下 看下
                        查看 查询 查一下 查下 查查 一下 显示 展示 列出 列一下 统计 汇总 计算 算一下 算算 输出 拉一下 拉取 导出 获取 生成 出一份
                        整体 总体 总计 总共 全部 所有 合计 累计 全公司 公司 我们 咱们 我司 目前 当前 现在 截至 截止 为止 以来 至今 期间
                        当天 那天 当日 当月 当周 同期 全年 全月 整月 整周 整年 一共 共计 分别 各自 各项 各类 每天 每日 每周 每月 每个 每一个 逐日 逐周 逐月 按天 按日 按周 按月 时间
                        哪个 哪些 哪种 哪类 不同 哪位 哪家 哪几个 哪几天 哪天 哪一天 哪周 哪一周 哪几周 哪月 哪个月 哪一个月 哪几个月 什么 多少 几个 如何 怎么样 怎样 怎么 咋样 情况 数据 指标 数值 数字 结果 表现 水平 规模 走势 趋势 曲线 变化
                        日趋势 周趋势 月趋势 环比 同比 对比 比较 相比 相较 比一比 不对比 不排名 不排序 取消 去掉 去除 筛选 限制 条件 数值条件 大小 不限 不按 不看 不分 不拆 不要 拆分 拆开 拆解 拆成 细分
                        分布 构成 排名 排行 排行榜 排序 排列 从高到低 从低到高 降序 升序 最高 最低 最多 最少 最大 最小 最好 最差 最长 最短 较高 较低 偏高 偏低 倒数 名列 前几 TOP
                        换成 改成 改为 换为 只看 仅看 只要 单看 单独 同时 以及 还有 另外 然后 接着 继续 那么 那个 这个 这些 那些 其中 刚才 上面 前者 后者 前一个 后一个 第一个 第二个 最后一个 首个
                        实际 大概 大约 具体 详细 最新 最近 近期 真实 准确 简单 直接 一起 一下子 维度 口径 角度 方面 粒度 层面 级别 范围 之内 以内 里面 当中 全国 各地
                        为什么 为何 为啥 原因 归因 诊断 分析 解释 异常 突然 怎么回事 下滑 下降 下跌 减少 上涨 上升 增长 增加 波动 涨了 跌了 降了 多了 少了 变多 变少
                        经营 周报 日报 月报 报告 报表 图表 图 表格 看板 业务 商品 产品 符合 满足 达标 只算 只统计 仅算 仅统计 仅限 只限 只含 升高 走高 走低 季度 分季度 哪个季度 哪几个季度 哪一季度 哪一个季度 每季度 各季度 按季度 每个季度 各个季度 季度趋势 季度走势 逐季 增速 增幅 降幅 涨幅 跌幅 增长率 变化率 的话 时候 就是 使用
                        谢谢 感谢 多谢 辛苦了 辛苦 拜托 开会 汇报 要用 急用 着急 请问 您好 你好 问一下 问下 问问 顺便 尽快 发我 给个数 给个数字 报个数 就行 确认一下 心里有个数 急着用 都要 怎么评价
                        """
                                .strip()
                                .split("\\s+"));
    }
}
