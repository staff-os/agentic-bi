package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.query.protocol.FilterNode;
import io.staffos.semantic.model.Metric;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 核对原始记录的有效性。空白、有值、零值、非零对应四种不同的条件。 */
record SpokenObservation(String field, Kind kind, String unit) {
    private static final Vocabulary LEXICON = Vocabulary.of("spoken");

    enum Kind {
        EMPTY("为空"),
        PRESENT("非空（含零）"),
        ZERO("等于零"),
        NONZERO("非零");

        private final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    private static final String ABSENT =
            LEXICON.expand("(?:为空|空白|没填(?:写)?|未填(?:写)?|{{observed.empty}}|没有填写?)");
    private static final String KNOWN =
            "(?:有值|非空|不为空|已填(?:写)?|有填写?|填了|已登记|已记录|有登记|有记录|(?:留下了|有)有效数值)";
    static final Pattern PRESENCE =
            Pattern.compile(
                    ABSENT + "|" + KNOWN + "|" + LEXICON.expand("(?:{{observed.operator}})零"));
    private static final String ZERO = LEXICON.expand("(?:{{observed.operator}})(?:零|0)");
    private static final Pattern TEST =
            Pattern.compile(
                    "^(.{1,48}?)(" + ABSENT + "|" + KNOWN + "|" + ZERO + ")([^，,、的]{0,8})$");
    private static final Pattern INVERSE =
            Pattern.compile("^(.{1,18}?)(" + ABSENT + "|" + KNOWN + ")(.{1,48})$");
    private static final Pattern COUNT =
            Pattern.compile("^(.+?)的(.{1,18}?)?([，,]?)(?:一共|共|总共)?有?(?:几|多少)(.{1,4})$");
    private static final Pattern QUESTION = Pattern.compile("^(?:总共|共|一共)?有?(?:多少|几)(.+)$");
    private static final Pattern INCLUDE_ZERO =
            Pattern.compile("[，,](?:零|0|零值)(?:也|都)(?:要)?(?:算|计入|算上)$");

    static @Nullable SpokenObservation parse(String text, Metric count, SpokenRowLimits limits) {
        String body = text.replaceFirst(LEXICON.expand("^(?:{{observed.request}})?的?"), "");
        var inclusive = INCLUDE_ZERO.matcher(body);
        boolean includeZero = inclusive.find();
        if (includeZero) {
            body = inclusive.replaceFirst("");
        }
        var result = read(body, count, limits);
        if (result == null
                || includeZero && result.kind() != Kind.PRESENT
                || !limits.recordKey(count)) {
            return null;
        }
        return result;
    }

    private static @Nullable SpokenObservation read(
            String body, Metric count, SpokenRowLimits limits) {
        var normal = COUNT.matcher(body);
        if (normal.matches()
                && normal.group(2) != null
                && limits.matchesObject(count, normal.group(2), normal.group(4))) {
            return condition(normal.group(1));
        }
        var ask = QUESTION.matcher(body);
        if (!ask.matches()) {
            return null;
        }
        String requested = ask.group(1);
        var inverse = INVERSE.matcher(requested);
        if (inverse.matches() && object(inverse.group(1), count, limits)) {
            return condition(inverse.group(3) + inverse.group(2));
        }
        int separator = requested.indexOf('的');
        if (separator > 0 && object(requested.substring(0, separator), count, limits)) {
            return condition(requested.substring(separator + 1));
        }
        return null;
    }

    private static boolean object(String text, Metric count, SpokenRowLimits limits) {
        String name = text;
        if (!count.unit().isBlank()
                && text.startsWith(count.unit())
                && text.length() > count.unit().length()) {
            name = text.substring(count.unit().length());
        }
        return limits.matchesObject(count, text, count.unit())
                || limits.matchesObject(count, name, count.unit());
    }

    static @Nullable SpokenObservation condition(String term) {
        var inverted = Pattern.compile("^(" + ABSENT + "|" + KNOWN + ")(.+)$").matcher(term);
        if (inverted.matches()) {
            term = inverted.group(2) + inverted.group(1);
        }
        var match = TEST.matcher(term);
        if (!match.matches()) {
            return null;
        }
        String cmp = match.group(2);
        String unit = match.group(3);
        Kind kind;
        if (cmp.matches(ZERO)) {
            kind = cmp.startsWith("不") ? Kind.NONZERO : Kind.ZERO;
        } else {
            if (!unit.isEmpty()) {
                return null;
            }
            kind = cmp.matches(ABSENT) ? Kind.EMPTY : Kind.PRESENT;
        }
        return new SpokenObservation(match.group(1), kind, unit);
    }

    String label() {
        return kind.label;
    }

    FilterNode predicate(String key) {
        return switch (kind) {
            case EMPTY, PRESENT -> FilterNode.leaf(key, "is_null", kind == Kind.EMPTY);
            case ZERO, NONZERO -> FilterNode.leaf(key, kind == Kind.ZERO ? "eq" : "ne", 0);
        };
    }
}
