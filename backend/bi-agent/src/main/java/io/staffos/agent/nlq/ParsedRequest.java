package io.staffos.agent.nlq;

import io.staffos.query.protocol.TimeSpec.TimeRange;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 首问的原句证据，仅供离线对照。片段使用原文 UTF-16 半开区间，不保留问句。 */
public record ParsedRequest(
        SourceScope sourceScope,
        Language language,
        int originalLength,
        List<Requirement> requirements,
        List<Span> unresolved,
        Set<Problem> problems) {
    public static final String SCHEMA = "nlu/v1";

    public enum Language {
        ZH,
        EN,
        MIXED,
        UNKNOWN
    }

    public enum Problem {
        NO_EXECUTE,
        TOO_LONG,
        MISSING_METRIC,
        MISSING_TIME,
        AMBIGUOUS,
        UNBOUND,
        UNCOVERED
    }

    public record SourceScope(
            String tenant,
            String permissions,
            long catalog,
            List<String> datasets,
            LocalDate today) {
        public SourceScope {
            Objects.requireNonNull(today);
            if (tenant.isBlank() || permissions.isBlank()) {
                throw new IllegalArgumentException("缺少授权范围");
            }
            datasets = List.copyOf(datasets);
        }
    }

    public record Span(int start, int end) {
        public Span {
            if (start < 0 || end <= start) {
                throw new IllegalArgumentException("无效片段");
            }
        }

        public String slice(String original) {
            if (end > original.length() || split(original, start) || split(original, end)) {
                throw new IllegalArgumentException("片段超出原文或拆开字符");
            }
            return original.substring(start, end);
        }

        private static boolean split(String text, int index) {
            return index > 0
                    && index < text.length()
                    && Character.isSurrogatePair(text.charAt(index - 1), text.charAt(index));
        }
    }

    public sealed interface Requirement
            permits Measure, Group, Period, Condition, Comparison, Grain, Exclusion, Ratio {
        Span span();
    }

    /** 独立记录操作词的原始位置，避免按候选查询补写操作。 */
    public record Comparison(Span span, String shift) implements Requirement {}

    public record Grain(Span span, String unit) implements Requirement {}

    public record Exclusion(Span span, Condition target) implements Requirement {}

    public record Ratio(Span span, Measure numerator, Measure denominator) implements Requirement {}

    public record Measure(Span span, String key, String caliber) implements Requirement {
        public Measure {
            Objects.requireNonNull(span);
            if (key.isBlank() || caliber.isBlank()) {
                throw new IllegalArgumentException("缺少指标或口径");
            }
        }
    }

    public record Group(Span span, Span marker, String dimension) implements Requirement {
        public Group {
            Objects.requireNonNull(span);
            if (dimension.isBlank() || marker.end() > span.start()) {
                throw new IllegalArgumentException("分组与维度没有正确配对");
            }
        }
    }

    public record Period(Span span, TimeRange range) implements Requirement {
        public Period {
            Objects.requireNonNull(span);
            String relative = range.relative();
            LocalDate start = range.start();
            LocalDate end = range.end();
            Integer n = range.n();
            if (relative == null) {
                if (start == null || end == null || end.isBefore(start) || n != null) {
                    throw new IllegalArgumentException("起止日期无效");
                }
            } else if (start != null
                    || end != null
                    || relative.isBlank()
                    || relative.startsWith("last_n_") != (n != null)
                    || n != null && n <= 0) {
                throw new IllegalArgumentException("相对时间无效");
            }
        }
    }

    /** 仅表示目录中明确出现的等值条件，不能据此认定成员已获准取数。 */
    public record Condition(Span span, String dimension, String value) implements Requirement {
        public Condition {
            Objects.requireNonNull(span);
            if (dimension.isBlank() || value.isBlank()) {
                throw new IllegalArgumentException("缺少条件绑定");
            }
        }
    }

    public ParsedRequest {
        Objects.requireNonNull(sourceScope);
        Objects.requireNonNull(language);
        requirements = List.copyOf(requirements);
        unresolved = List.copyOf(unresolved);
        problems = Set.copyOf(problems);
        if (originalLength < 0
                || requirements.stream().anyMatch(r -> r.span().end() > originalLength)
                || unresolved.stream().anyMatch(s -> s.end() > originalLength)) {
            throw new IllegalArgumentException("原句证据超出文本范围");
        }
        boolean uncovered = !unresolved.isEmpty();
        if (problems.contains(Problem.UNCOVERED) != uncovered) {
            throw new IllegalArgumentException("未解释的片段与原因不一致");
        }
    }

    public <T extends Requirement> List<T> select(Class<T> type) {
        return requirements.stream().filter(type::isInstance).map(type::cast).toList();
    }
}
