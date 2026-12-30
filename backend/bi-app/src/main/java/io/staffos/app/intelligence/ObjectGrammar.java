package io.staffos.app.intelligence;

import io.staffos.language.Vocabulary;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 对象入口只解析能展示并确认的属性和计算。词汇与普通问数共享，未消费的条件使整个计划失效。 */
final class ObjectGrammar {
    private static final Vocabulary OBJECT = Vocabulary.of("objects");
    private static final Vocabulary QUERY = Vocabulary.of("query");
    private static final Vocabulary TIME = Vocabulary.of("time");

    private static final String DATE = "[0-9]{4}-[0-9]{2}-[0-9]{2}";
    static final Pattern CALENDAR =
            Pattern.compile(
                    "(?<![0-9])([0-9]{4})%s([0-9]{1,2})%s([0-9]{1,2})%s"
                            .formatted(
                                    TIME.rx("calendar.year"),
                                    TIME.rx("calendar.month"),
                                    word("date.day")));
    static final Pattern OBSERVED =
            Pattern.compile(
                    "%s *(%s(?:[t ]\\d{2}:\\d{2}(?::\\d{2})?)?)%s?%s?%s?%s?(?![0-9])"
                            .formatted(
                                    word("observe"),
                                    DATE,
                                    word("instant"),
                                    word("observation"),
                                    word("possessive"),
                                    word("assignment")));
    static final Pattern EVENT =
            Pattern.compile(
                    "%s?%s?%s?%s%s?%s?|%s"
                            .formatted(
                                    word("event.lead"),
                                    word("event.qualifier"),
                                    word("event.source"),
                                    word("event.time"),
                                    word("possessive"),
                                    word("event.role"),
                                    OBJECT.words("event.literal")));
    static final Pattern LABEL_END =
            Pattern.compile(Vocabulary.of("concepts").rx("label.ending") + "$");
    static final Pattern DAY_CUE = OBJECT.pattern("event.sameDay");
    static final Pattern QUALIFIED_DAY =
            Pattern.compile(word("event.lead") + "[\\p{L}]{1,16}" + word("event.sameDay"));
    static final Pattern CURRENT = assignment("observe.today");
    static final Pattern SPECIFIED = assignment("observe.specify");
    static final Pattern HISTORY_CUE = OBJECT.pattern("observe.cue");
    static final Pattern ANSWER_END = Pattern.compile(word("event.answer") + "$");
    static final Pattern DIRECT_ANSWER = OBJECT.pattern("group.direct");
    static final Pattern SAME_DAY =
            Pattern.compile(word("event.lead") + word("event.sameDay") + word("event.role") + "?");
    static final Pattern DATE_ANSWER =
            Pattern.compile(DATE + "(?:[t ][0-9]{2}:[0-9]{2}(?::[0-9]{2})?)?");
    static final Pattern RANGE =
            Pattern.compile(
                    "(?:%s|%s)? *(%s) *(?:%s|%s) *(%s)"
                            .formatted(
                                    TIME.rx("date.start"),
                                    word("range.start"),
                                    DATE,
                                    TIME.rx("date.end"),
                                    word("range.end"),
                                    DATE));
    static final Pattern SINGLE = Pattern.compile("(?<![0-9-])" + DATE + "(?![0-9-])");
    static final Pattern RELATIVE = Pattern.compile(Vocabulary.boundary(TIME.rxGroup("period")));
    static final Pattern GRAIN =
            Pattern.compile(
                    Vocabulary.boundary(TIME.rxGroup("grain") + "|" + OBJECT.rxGroup("grain")));

    static final String GROUP = "\u0001";
    static final String METRIC = "\u0002";
    private static final Pattern INTRO =
            Pattern.compile("^" + QUERY.rx("request.polite") + "? *" + word("request") + "? *");
    private static final String GROUPING =
            "(?:%s|%s) *%s *%s?"
                    .formatted(
                            QUERY.rx("group.edit"),
                            QUERY.rx("group.by"),
                            GROUP,
                            word("group.tail"));
    private static final Pattern DIRECT = Pattern.compile("^" + GROUPING + "|" + GROUPING + "$");
    private static final Pattern INDIRECT =
            Pattern.compile(
                    "^%s *%s?|%s *%s?$"
                            .formatted(GROUP, word("group.event"), GROUP, word("group.final")));
    private static final Pattern REQUEST =
            Pattern.compile(
                    "^%s? *%s? *%s? *%s? *"
                            .formatted(
                                    word("possessive"),
                                    word("parallel"),
                                    word("list"),
                                    word("possessive")));
    private static final Pattern ASK =
            Pattern.compile(" *" + word("list.each") + "? *" + word("list.ask") + "$");
    private static final Pattern SUM =
            Pattern.compile(" *" + word("list.separate") + "? *" + QUERY.rx("sum") + "$");
    private static final Pattern DIFFERENCE =
            Pattern.compile(
                    String.join(
                            "|",
                            binary(word("difference")),
                            binary(word("pair"))
                                    + " *"
                                    + word("possessive")
                                    + "? *"
                                    + word("delta"),
                            word("delta.lead") + " *" + binary(word("delta.and"))));
    private static final Pattern RATIO =
            Pattern.compile(
                    String.join(
                            "|",
                            binary("(?:" + QUERY.rx("binary.divide") + "|" + word("divide") + ")")
                                    + "(?: *"
                                    + word("possessive")
                                    + "? *"
                                    + word("ratio.suffix")
                                    + ")?",
                            word("ratio.lead") + " *" + binary(word("ratio.to")),
                            binary(word("ratio.pair"))
                                    + " *"
                                    + word("possessive")
                                    + "? *"
                                    + word("ratio.name")));
    private static final Pattern LIST =
            Pattern.compile(
                    "%s(?: *(?:%s|%s) *%s)*"
                            .formatted(METRIC, QUERY.rx("binary.pair"), word("together"), METRIC));

    private ObjectGrammar() {}

    private static String word(String key) {
        return OBJECT.rx(key);
    }

    private static Pattern assignment(String key) {
        return Pattern.compile(word(key) + word("possessive") + "?" + word("event.role") + "?");
    }

    static Pattern sourceEvent(String name) {
        return Pattern.compile(
                word("event.lead")
                        + "?"
                        + word("event.qualifier")
                        + "?"
                        + Pattern.quote(name)
                        + "(?:"
                        + word("event.time")
                        + "|"
                        + word("event.sameDay")
                        + ")"
                        + word("possessive")
                        + "?"
                        + word("event.role")
                        + "?");
    }

    static java.util.List<String> roles() {
        return OBJECT.terms("event.role");
    }

    private static String binary(String operator) {
        return METRIC + " *" + operator + " *" + METRIC;
    }

    static String period(String value) {
        return TIME.meaning("period", value);
    }

    static String grain(String value) {
        String key = TIME.meaning("grain", value);
        return key.isEmpty() ? OBJECT.meaning("grain", value) : key;
    }

    static java.util.List<String> possessives() {
        return OBJECT.terms("possessive");
    }

    static @Nullable String operation(String masked, boolean historical) {
        String shape = INTRO.matcher(trim(masked.replaceAll("[ ,]+", " "))).replaceFirst("");
        if (shape.contains(GROUP)) {
            var group = DIRECT.matcher(shape);
            if (!group.find()) {
                group = INDIRECT.matcher(shape);
                if (!historical || !group.find()) {
                    throw ObjectQuestion.unclear();
                }
            }
            shape = trim(group.replaceFirst(""));
        }
        shape = REQUEST.matcher(shape).replaceFirst("");
        shape = ASK.matcher(shape).replaceFirst("");
        shape = SUM.matcher(shape).replaceFirst("");
        if (DIFFERENCE.matcher(shape).matches()) {
            return "DIFFERENCE";
        }
        if (RATIO.matcher(shape).matches()) {
            return "RATIO";
        }
        if (!LIST.matcher(shape).matches()) {
            throw ObjectQuestion.unclear();
        }
        return null;
    }

    private static String trim(String text) {
        return text.replaceAll("^ +| +$", "");
    }
}
