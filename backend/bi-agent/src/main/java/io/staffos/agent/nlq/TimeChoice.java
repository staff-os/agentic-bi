package io.staffos.agent.nlq;

import java.util.regex.Pattern;

/** 仅允许用户明确改选整个未支持的时间短语，保留指标、分组、筛选和其余原文。 */
public final class TimeChoice {
    private static final String NUMBER = "[0-9一二两三四五六七八九十]{1,3}";
    static final Pattern RECENT_DAYS =
            Pattern.compile("(?:最近|过去|近|这)\\s*" + NUMBER + "个?(?:非?工作日|休息日)");
    private static final Pattern MONTH_EDGE =
            Pattern.compile("(?:(?:(?:20)?[0-9]{2}|去|今|本)年的?)?" + NUMBER + "月[初底末]");
    private static final Pattern INCOMPLETE =
            Pattern.compile("(?:[0-9一二两三四五六七八九十年月最第]|不含|排除|去掉|除了?|不包括|剔除)\\s*$");

    private TimeChoice() {}

    static boolean explicit(String text) {
        return RECENT_DAYS.matcher(text).matches() || MONTH_EDGE.matcher(text).matches();
    }

    static boolean complete(String message, String text) {
        int start = message.indexOf(text);
        return start >= 0
                && start == message.lastIndexOf(text)
                && !INCOMPLETE.matcher(message.substring(0, start)).find();
    }

    /** 展示及回放共用同一个候选集，不放宽其他替换的数量保护。 */
    public static boolean permitted(String message, String text, String value) {
        return message.length() <= 512
                && explicit(text)
                && complete(message, text)
                && TimePhrases.instead(text).contains(value);
    }
}
