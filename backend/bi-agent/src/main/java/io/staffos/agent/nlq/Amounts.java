package io.staffos.agent.nlq;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/** Reads amounts as people write them: 100万, 1.5亿, 1,000, 五十万, 100w. */
final class Amounts {
    /** 千克、千米和千瓦是完整单位。不得把单位首字吃进数字再乘一千。 */
    static final String NUMBER = "[0-9零一二两三四五六七八九十百千万亿](?:(?!千[克米瓦])[0-9.,零一二两三四五六七八九十百千万亿])*+";

    private static final String DIGITS = "零一二三四五六七八九";

    /** 「一百五」是 150 还是 105 说不准，「十五」没有歧义。 */
    private static final String TEENS = ".*十[一二三四五六七八九]";

    private Amounts() {}

    private static int end(String s, int from) {
        int end = from;
        while (end < s.length() && "0123456789.".indexOf(s.charAt(end)) >= 0) {
            end++;
        }
        return end;
    }

    /** 单位前面的数，没有写时为空。 */
    private static @Nullable BigDecimal before(BigDecimal section, @Nullable BigDecimal digit) {
        if (digit != null) {
            return section.add(digit);
        }
        return section.signum() == 0 ? null : section;
    }

    /**
     * 到「万」或「亿」为止的数。
     *
     * @param sum 单位前面的数，没有写时为空
     * @param first 单位是否在最前面，「过万」就是过一万
     */
    private static @Nullable BigDecimal raised(
            BigDecimal total, @Nullable BigDecimal sum, boolean tenThousand, boolean first) {
        BigDecimal part = sum == null && first ? BigDecimal.ONE : sum;
        if (!tenThousand) {
            return total.add(part == null ? BigDecimal.ZERO : part).movePointRight(8);
        }
        // 「万万」「零万」说不清是多少。
        return part == null ? null : total.add(part.movePointRight(4));
    }

    /**
     * The number, or null when the words are not one unambiguous number (一百五, 2万3). 「过万」「破亿」前面没有数字，指一万和一亿。
     */
    static @Nullable BigDecimal read(String text) {
        String s = text.replaceAll("[,\\s]", "").replaceAll("[wW]$", "万").replaceAll("[kK]$", "千");
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal section = BigDecimal.ZERO;
        BigDecimal digit = null;
        boolean unit = false;
        boolean zero = false;
        for (int i = 0; i < s.length(); ) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                int end = end(s, i);
                String number = s.substring(i, end);
                if (digit != null || !number.matches("[0-9]+(\\.[0-9]+)?")) {
                    return null;
                }
                digit = new BigDecimal(number);
                i = end;
                continue;
            }
            int value = c == '两' ? 2 : DIGITS.indexOf(c);
            if (value > 0) {
                if (digit != null) {
                    return null;
                }
                digit = BigDecimal.valueOf(value);
            } else if (value == 0) {
                zero = true;
            } else {
                int power = "十百千万亿".indexOf(c);
                if (power < 0) {
                    return null;
                }
                unit = true;
                zero = false;
                if (power < 3) {
                    section =
                            section.add(
                                    (digit == null ? BigDecimal.ONE : digit)
                                            .movePointRight(power + 1));
                } else {
                    total = raised(total, before(section, digit), power == 3, i == 0);
                    if (total == null) {
                        return null;
                    }
                    section = BigDecimal.ZERO;
                }
                digit = null;
            }
            i++;
        }
        if (digit != null && unit && !zero && !s.matches(TEENS)) {
            return null;
        }
        return total.add(section).add(digit == null ? BigDecimal.ZERO : digit);
    }
}
