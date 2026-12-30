package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import java.math.BigDecimal;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** How the words before a number describe a change: 环比下降, 同比增幅, 环比增速. */
enum Change {
    /** Not about a change. */
    NONE,
    DOWN,
    UP,
    /** A signed rate, e.g. 环比增速低于5% includes falls. */
    SIGNED,
    /** About a change, but the direction cannot be told: 波动, 没有下降, 增减. */
    UNCLEAR;
    private static final Vocabulary LEXICON = Vocabulary.of("request");

    private static final String DOWN_WORDS =
            LEXICON.expand("{{change.decrease}}|(?<!涨)跌(?!涨)|(?<![升下])降(?![低幅价])");
    private static final String UP_WORDS =
            LEXICON.expand("(?<!负)增长(?!率)|{{change.increase}}|涨(?![跌幅])|(?<![上提])升(?![降级高])");
    private static final String RATE_WORDS = "增速|增长率|变化率|环比|同比";
    private static final String EITHER_WORDS = LEXICON.expand("波动|变化(?!率)|{{change.unknown}}");
    private static final Pattern FALLS = Pattern.compile(DOWN_WORDS);
    private static final Pattern RISES = Pattern.compile(UP_WORDS);
    private static final Pattern RATE = Pattern.compile(RATE_WORDS);
    private static final Pattern EITHER = Pattern.compile(EITHER_WORDS);
    private static final Pattern NEGATED =
            Pattern.compile("(?:没有?|未|不|无)(?:出现|再)?\\s*(?:" + DOWN_WORDS + "|" + UP_WORDS + ")");

    /** Any word about a change. */
    static final String WORDS =
            "(?:" + String.join("|", DOWN_WORDS, UP_WORDS, RATE_WORDS, EITHER_WORDS) + ")";

    /** Plain falls and rises, as in 环比下降的省份. */
    static final String MOVES =
            LEXICON.expand("(?:{{change.down}}|降(?![低幅价])|(?<!负)增长(?!率)|{{change.up}}|涨(?![跌幅]))");

    private static final Pattern ANY = Pattern.compile(WORDS);

    static Change of(String words) {
        boolean down = FALLS.matcher(words).find();
        boolean up = RISES.matcher(words).find();
        if (EITHER.matcher(words).find() || down && up || NEGATED.matcher(words).find()) {
            return UNCLEAR;
        }
        if (down || up) {
            return down ? DOWN : UP;
        }
        return RATE.matcher(words).find() ? SIGNED : NONE;
    }

    /** Where the words about a change start; -1 when there are none. */
    static int start(String words) {
        Matcher m = ANY.matcher(words);
        return m.find() ? m.start() : -1;
    }

    /**
     * The limits a size means for the signed change: 下降不到5% is below 0 and above -5%.
     *
     * @param kind {@link Threshold#CHANGE} or {@link Threshold#POINTS}
     * @param size the change's size, or the signed value for {@link #SIGNED}
     */
    List<Threshold> limits(String metric, String kind, String op, BigDecimal size) {
        if (this == SIGNED) {
            return List.of(new Threshold(metric, op, size, kind));
        }
        boolean down = this == DOWN;
        boolean atLeast = op.startsWith("g");
        String signed = down ? (atLeast ? "l" : "g") + op.substring(1) : op;
        Threshold limit = new Threshold(metric, signed, down ? size.negate() : size, kind);
        // 「下降不到5%」不包含上涨的。
        return atLeast ? List.of(limit) : List.of(moved(metric, kind, down), limit);
    }

    static Threshold moved(String metric, String kind, boolean down) {
        return new Threshold(metric, down ? "lt" : "gt", BigDecimal.ZERO, kind);
    }
}
