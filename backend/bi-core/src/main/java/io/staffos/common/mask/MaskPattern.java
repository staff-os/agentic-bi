package io.staffos.common.mask;

import org.jspecify.annotations.Nullable;

/** How a masked text value is shown to a user whose clearance is below the field's sensitivity. */
public enum MaskPattern {
    /** Every value becomes {@code ******}. */
    FULL("full", "全遮盖"),
    /** The first 3 and last 4 characters stay when the value is longer than 7; otherwise as FULL. */
    KEEP_ENDS("keep_ends", "保留前3后4"),
    /** The first character stays, every other character becomes {@code *}. */
    FIRST_CHAR("first_char", "保留首字");

    /** What a fully masked value looks like. */
    public static final String FULL_MASK = "******";

    private final String code;
    private final String label;

    MaskPattern(String code, String label) {
        this.code = code;
        this.label = label;
    }

    /** The code used in requests and stored settings. */
    public String code() {
        return code;
    }

    /** The label shown to users. */
    public String label() {
        return label;
    }

    /**
     * The pattern with this code.
     *
     * @param code a pattern code
     * @return the pattern, or null when no pattern has that code
     */
    public static @Nullable MaskPattern of(@Nullable String code) {
        for (MaskPattern p : values()) {
            if (p.code.equals(code)) {
                return p;
            }
        }
        return null;
    }

    /**
     * 同一列的取值来自脱敏方式不同的字段时采用的方式。{@link #KEEP_ENDS} 和 {@link #FIRST_CHAR}
     * 保留的字符不同，哪一种都不能代替另一种，因此方式不同时一律全遮盖。
     */
    public MaskPattern strictest(MaskPattern other) {
        return this == other ? this : FULL;
    }

    /**
     * Masks one value. Null stays null.
     *
     * @param value the value as read
     * @return the masked text
     */
    public @Nullable String apply(@Nullable Object value) {
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value);
        int[] cps = s.codePoints().toArray();
        switch (this) {
            case KEEP_ENDS -> {
                if (cps.length <= 7) {
                    return FULL_MASK;
                }
                return new String(cps, 0, 3)
                        + "*".repeat(cps.length - 7)
                        + new String(cps, cps.length - 4, 4);
            }
            case FIRST_CHAR -> {
                if (cps.length == 0) {
                    return s;
                }
                return new String(cps, 0, 1) + "*".repeat(cps.length - 1);
            }
            default -> {
                return FULL_MASK;
            }
        }
    }
}
