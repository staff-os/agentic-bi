package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import io.staffos.semantic.model.Metric;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 把具名定义、二元操作和可选分母拆开校验。临时名称只供核实复述，不参与召回或生成表达式。 */
record SpokenExpression(
        String left,
        String op,
        String right,
        @Nullable String divisor,
        @Nullable String name,
        @Nullable String action) {
    private static final Vocabulary WORDS = Vocabulary.of("spoken");
    private static final Vocabulary MEASURES = Vocabulary.of("measures");
    private static final Pattern OPERATOR = Pattern.compile(WORDS.rxGroup("binary"));
    private static final Pattern ASSIGN = WORDS.pattern("arithmetic.assign");
    private static final Pattern ASK = Pattern.compile("(?:了|是)?" + WORDS.rx("amount.ask") + "钱?$");
    private static final Pattern CONCLUDED =
            Pattern.compile("^(" + RecordLanguage.WORDS.rxGroup("activity") + ")完钱后");
    private static final Pattern SEPARATOR = Pattern.compile("[？?，,]");
    private static final Pattern END = Pattern.compile("(?:之?后(?:的结果)?|的结果)?$");
    private static final Pattern COMMAND = Pattern.compile("(?:计算|算|求|帮我算)(?:一下|结果|总数)?");
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{M}]{2,12}");

    static @Nullable SpokenExpression read(String text) {
        var parts = SEPARATOR.split(text.replaceFirst("。$", ""), -1);
        int length = parts.length;
        if (length > 3) {
            return null;
        }
        String denominator = null;
        var divide = WORDS.pattern("arithmetic.divide").matcher(parts[length - 1]);
        if (divide.lookingAt()) {
            denominator = divide.replaceFirst("");
            if (--length == 0 || denominator.isBlank() || OPERATOR.matcher(denominator).find()) {
                return null;
            }
        }
        if (length > 2) {
            return null;
        }
        if (length == 2 && denominator == null && COMMAND.matcher(parts[1]).matches()) {
            var name = WORDS.pattern("arithmetic.aggregate").matcher(parts[0]);
            if (!name.lookingAt()) {
                return null;
            }
            var assignment = ASSIGN.matcher(parts[0].substring(name.end()));
            return assignment.lookingAt()
                    ? binary(assignment.replaceFirst(""), null, name.group(), null)
                    : null;
        }
        String body = parts[length - 1];
        String label = null;
        String verb = null;
        if (length == 2) {
            var prefix = CONCLUDED.matcher(parts[0]);
            String subject = parts[0];
            if (prefix.find()) {
                verb = prefix.group(1);
                subject = prefix.replaceFirst("");
            }
            label = ASK.matcher(subject).replaceFirst("");
            if (!NAME.matcher(label).matches()
                    || !body.startsWith(label)
                    || WORDS.pattern("arithmetic.scope").matcher(label).find()) {
                return null;
            }
            var assignment = ASSIGN.matcher(body.substring(label.length()));
            if (!assignment.lookingAt()) {
                return null;
            }
            body = assignment.replaceFirst("");
        }
        return binary(body, denominator, label, verb);
    }

    private static @Nullable SpokenExpression binary(
            String body,
            @Nullable String denominator,
            @Nullable String label,
            @Nullable String verb) {
        var operation = OPERATOR.matcher(body);
        if (!operation.find()) {
            return null;
        }
        String left = body.substring(0, operation.start());
        String right = END.matcher(body.substring(operation.end())).replaceFirst("");
        String code = WORDS.meaning("binary", operation.group());
        if (left.isBlank() || right.isBlank() || operation.find() || code.isEmpty()) {
            return null;
        }
        return new SpokenExpression(left, code, right, denominator, label, verb);
    }

    boolean validDefinition(List<Metric> metrics, Metric a, Metric b) {
        if (divisor != null && !op.equals("subtract")) {
            return false;
        }
        if (name == null) {
            return true;
        }
        if (op.equals("multiply")
                || metrics.stream()
                        .anyMatch(m -> m.name().equals(name) || m.synonyms().contains(name))) {
            return false;
        }
        if (divisor != null) {
            return action == null
                    && WORDS.terms("arithmetic.rate").stream().anyMatch(name::endsWith);
        }
        boolean money = MEASURES.is("unit.currency", SpokenMetrics.unit(a));
        if (WORDS.is("arithmetic.aggregate", name)) {
            return action == null
                    && (money
                            || WORDS.terms("arithmetic.money").stream().noneMatch(name::endsWith));
        }
        if (!op.equals("subtract")
                || !money
                || WORDS.terms("arithmetic.net").stream().noneMatch(name::startsWith)) {
            return false;
        }
        // 动作不代替操作数，须能从已绑定减数得到同方向的独立证据。
        return action == null || describes(b, action) && !describes(a, action);
    }

    private static boolean describes(Metric metric, String verb) {
        var names =
                RecordLanguage.names(metric).stream().map(RecordLanguage::quantityStem).toList();
        return RecordLanguage.supports(verb, names);
    }

    String symbol() {
        return switch (op) {
            case "add" -> "+";
            case "subtract" -> "-";
            case "multiply" -> "*";
            default -> throw new IllegalArgumentException("未支持的运算");
        };
    }
}
