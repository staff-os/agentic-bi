package io.staffos.agent;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 经营报告的周期：统计哪一段，与哪一段比较。 */
public enum ReportPeriod {
    /** 昨天与上周同一天比较。日环比会把周末规律当成变化。 */
    DAY("yesterday", "wow", "经营日报"),
    WEEK("last_week", "wow", "经营周报"),
    MONTH("last_month", "mom", "经营月报");

    /** 「上月报废数量」「12月7日报告」里没有日报、月报。 */
    private static final Pattern DAILY = Pattern.compile("(?<![\\d一二三四五六七八九十])日报(?![废修名工价警销错税关损])");

    private static final Pattern MONTHLY =
            Pattern.compile("(?<![\\d一二三四五六七八九十])月报(?![废修名工价警销错税关损])");

    private final String range;
    private final String compare;
    private final String title;

    ReportPeriod(String range, String compare, String title) {
        this.range = range;
        this.compare = compare;
        this.title = title;
    }

    /** 统计的相对时间。 */
    public String range() {
        return range;
    }

    public String compare() {
        return compare;
    }

    String title() {
        return title;
    }

    /** 接口与任务参数中的名称。 */
    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** 任务参数中的周期。没有记录周期的任务是周报。 */
    public static ReportPeriod of(Map<String, Object> variables) {
        Object value = variables.get("period");
        if (value == null) {
            return WEEK;
        }
        for (ReportPeriod p : values()) {
            if (p.key().equals(value)) {
                return p;
            }
        }
        throw new BiException(ErrorCode.INVALID_REQUEST, "报告周期只支持日报、周报和月报");
    }

    /** 问句要的是哪种报告，没有说明时按周报处理。 */
    static ReportPeriod asked(@Nullable String message) {
        if (message == null || message.contains("周报")) {
            return WEEK;
        }
        if (DAILY.matcher(message).find()) {
            return DAY;
        }
        return MONTHLY.matcher(message).find() ? MONTH : WEEK;
    }
}
