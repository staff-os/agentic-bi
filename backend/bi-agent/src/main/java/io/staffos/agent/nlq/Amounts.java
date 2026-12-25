package io.staffos.agent.nlq;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/** Reads amounts as people write them: 100万, 1.5亿, 1,000, 五十万, 100w. */
final class Amounts {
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

    /** The number, or null when the words are not one unambiguous number (一百五, 2万3). */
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
                    BigDecimal sum = section.add(digit == null ? BigDecimal.ZERO : digit);
                    total =
                            power == 3
                                    ? total.add(sum.movePointRight(4))
                                    : total.add(sum).movePointRight(8);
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
