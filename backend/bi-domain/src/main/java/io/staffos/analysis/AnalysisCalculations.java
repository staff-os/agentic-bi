package io.staffos.analysis;

import io.staffos.analysis.AnalysisLayout.Calculation;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.query.compile.OutputColumn;
import io.staffos.query.protocol.SemanticQuery;
import io.staffos.query.protocol.SemanticQuery.DimensionRef;
import io.staffos.query.protocol.SemanticQuery.OrderBy;
import io.staffos.query.protocol.TimeSpec;
import io.staffos.query.result.QueryResult;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** 分析级字段只引用已选指标。固定粒度和小计按原筛选和当前身份重新编译，分析台与看板共用。 */
public final class AnalysisCalculations {
    public record PivotSummary(List<String> keys, List<Map<String, Object>> rows) {}

    /** 每份分析或每个看板组件的计算字段上限。 */
    public static final int MAX_CALCULATIONS = 10;

    /** 计算使用的整页行数上限，超过后结果会缺行，因此查询行数不得更大。 */
    public static final int PAGE_ROWS = QueryService.PAGE_ROWS;

    private static final Set<String> OPS =
            Set.of(
                    "sum", "avg", "min", "max", "count", "running", "moving", "rank", "lag",
                    "share", "fixed");
    private final QueryService queries;
    private final Scope scope;
    private final SemanticQuery query;
    private final List<Calculation> calculations;
    private final Map<List<String>, PivotSummary> groups = new HashMap<>();
    private TimeSpec.@Nullable TimeRange appliedRange;

    public AnalysisCalculations(
            QueryService queries,
            Scope scope,
            SemanticQuery query,
            List<Calculation> calculations) {
        this.queries = queries;
        this.scope = scope;
        this.query = query;
        this.calculations = List.copyOf(calculations);
    }

    static void validate(AnalysisLayout l) {
        if (l.total() && l.column() != null && !l.conditions().isEmpty()) {
            throw invalid("按指标条件筛选后无法重新计算交叉表小计，请取消合计或移除指标条件");
        }
        var allowed = new HashSet<>(l.dimensions());
        if (l.time().grain() != null) {
            allowed.add(AnalysisLayout.PERIOD);
        }
        validate(l.calculations(), l.metrics(), allowed, !l.conditions().isEmpty());
    }

    /**
     * 校验计算字段，分析与看板组件使用同一组规则。
     *
     * @param calculations 计算字段
     * @param metrics 查询已选的指标
     * @param allowed 可用于分组的维度，按时间拆分时包含 {@value AnalysisLayout#PERIOD}
     * @param conditions 查询是否带指标条件
     */
    public static void validate(
            List<Calculation> calculations,
            Collection<String> metrics,
            Collection<String> allowed,
            boolean conditions) {
        if (calculations.size() > MAX_CALCULATIONS) {
            throw invalid("每份分析最多 " + MAX_CALCULATIONS + " 个计算字段");
        }
        var labels = new HashSet<String>();
        for (var c : calculations) {
            if (c.label() == null
                    || c.label().isBlank()
                    || c.label().length() > 60
                    || !labels.add(c.label().strip())) {
                throw invalid("请填写唯一的计算字段名称，最多 60 字");
            }
            if (c.op() == null || !OPS.contains(c.op()) || !metrics.contains(c.metric())) {
                throw invalid("计算方式无效或引用了未选择的指标");
            }
            if (!allowed.containsAll(c.by()) || new HashSet<>(c.by()).size() != c.by().size()) {
                throw invalid("分组只能使用当前分析中的维度或时间");
            }
            Integer n = c.window();
            if (!validWindow(n)) {
                throw invalid("窗口长度范围为 1 至 100");
            }
            if (c.op().equals("fixed") && conditions) {
                throw invalid("固定粒度计算请使用维度筛选，不能同时设置指标条件");
            }
        }
    }

    private static boolean validWindow(@Nullable Integer n) {
        return n == null || n >= 1 && n <= 100;
    }

    private static BiException invalid(String text) {
        return new BiException(ErrorCode.INVALID_REQUEST, text);
    }

    /** 以当前身份取整页结果并追加计算列，不使用截断的预览行。 */
    public QueryResult result() {
        var page = queries.analysisData(query, scope);
        var raw = page.full().result();
        // 固定粒度、小计和合计会移除时间粒度。它们必须与主查询共用同一次解析的区间。
        var resolved = raw.lineage().resolvedTime();
        appliedRange =
                resolved == null
                        ? null
                        : TimeSpec.TimeRange.absolute(resolved.start(), resolved.end());
        groups.clear();
        if (calculations.isEmpty()) {
            return raw;
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        raw.rows().forEach(r -> rows.add(new LinkedHashMap<>(r)));
        var columns = new ArrayList<>(raw.columns());
        var warnings = new ArrayList<>(raw.warnings());
        for (var c : calculations) {
            // 脱敏后的不同取值可能相同，既不能按它分区，也不能用作固定粒度的匹配键。
            if (c.by().stream().anyMatch(page.maskedColumns()::contains)) {
                warnings.add("分组维度对你脱敏，计算字段「" + c.label() + "」不显示");
                continue;
            }
            for (String by : c.by()) {
                if (!hasKey(columns, by)) {
                    throw invalid("无法定位计算字段「" + c.label() + "」的分组");
                }
            }
            String key = "calc_" + columns.size();
            while (hasKey(columns, key)) {
                key = "_" + key;
            }
            OutputColumn source =
                    raw.columns().stream()
                            .filter(x -> x.name().equals(c.metric()) && "metric".equals(x.role()))
                            .findFirst()
                            .orElseThrow(() -> invalid("无法定位计算指标"));
            boolean scalar = Set.of("rank", "count", "share").contains(c.op());
            columns.add(
                    new OutputColumn(
                            key,
                            "derived",
                            "analysis:" + c.op(),
                            c.label(),
                            null,
                            scalar ? null : source.unit(),
                            "share".equals(c.op())
                                    ? "percent"
                                    : scalar ? "number" : source.format(),
                            null));
            calculate(rows, c, key);
        }
        queries.replaceRows(raw, download(columns, rows, raw.columns().size()), scope);
        return new QueryResult(
                raw.status(),
                columns,
                rows,
                raw.total(),
                raw.rowCount(),
                raw.truncated(),
                raw.resultId(),
                raw.lineage(),
                warnings,
                raw.cached(),
                raw.sql(),
                raw.freshness(),
                raw.quality(),
                raw.executedAt());
    }

    /** 下载文件按列键输出表头，计算列改用字段名称，与已有列重名时保留列键。 */
    private static List<Map<String, Object>> download(
            List<OutputColumn> columns, List<Map<String, Object>> rows, int plain) {
        var names = new LinkedHashMap<String, String>();
        for (int i = 0; i < columns.size(); i++) {
            var c = columns.get(i);
            names.put(c.name(), i < plain || hasKey(columns, c.label()) ? c.name() : c.label());
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (var row : rows) {
            var line = new LinkedHashMap<String, Object>();
            row.forEach((k, v) -> line.put(names.getOrDefault(k, k), v));
            out.add(line);
        }
        return out;
    }

    private static boolean hasKey(List<OutputColumn> columns, String key) {
        return columns.stream().anyMatch(c -> c.name().equals(key));
    }

    /** 交叉表各层小计，按原筛选重新编译。 */
    List<PivotSummary> pivot(AnalysisLayout layout) {
        String col = layout.column();
        if (col == null || !layout.total()) {
            return List.of();
        }
        List<String> rowKeys = new ArrayList<>(layout.rows());
        if (layout.time().grain() != null) {
            rowKeys.add(AnalysisLayout.PERIOD);
        }
        return pivot(rowKeys, col);
    }

    /**
     * 交叉表各层小计，分析台与看板组件共用。
     *
     * @param rowKeys 行分组，由粗到细，按时间拆分时最后一项为 {@value AnalysisLayout#PERIOD}
     * @param col 列维度
     */
    public List<PivotSummary> pivot(List<String> rowKeys, String col) {
        List<PivotSummary> out = new ArrayList<>();
        for (int i = 0; i <= rowKeys.size(); i++) {
            List<String> level = new ArrayList<>(rowKeys.subList(0, i));
            out.add(group(List.copyOf(level)));
            if (i < rowKeys.size()) {
                level.add(col);
                out.add(group(List.copyOf(level)));
            }
        }
        return out;
    }

    private PivotSummary group(List<String> keys) {
        return groups.computeIfAbsent(
                keys,
                k -> {
                    var page = queries.analysisData(grouped(k), scope);
                    if (!page.maskedColumns().isEmpty()) {
                        throw invalid("分组维度对你脱敏，不能用于计算小计或固定值");
                    }
                    var r = page.full();
                    if (r.truncated()) {
                        throw invalid("分组数量达到上限，请缩小筛选范围后再计算");
                    }
                    return new PivotSummary(k, r.rows());
                });
    }

    /** 只保留分组所需的维度和时间粒度，筛选与口径沿用原查询。 */
    private SemanticQuery grouped(List<String> keys) {
        boolean period = keys.contains(AnalysisLayout.PERIOD);
        TimeSpec t = query.time();
        if (appliedRange != null && t == null) {
            t = new TimeSpec(null, null, appliedRange, List.of(), null, null);
        }
        TimeSpec time =
                t == null
                        ? null
                        : new TimeSpec(
                                t.field(),
                                period ? t.grain() : null,
                                t.range() == null ? appliedRange : t.range(),
                                List.of(),
                                t.timezone(),
                                t.calendar(),
                                t.days());
        var dims =
                keys.stream()
                        .filter(x -> !AnalysisLayout.PERIOD.equals(x))
                        .map(DimensionRef::of)
                        .toList();
        List<OrderBy> order = List.of();
        if (period) {
            order = List.of(new OrderBy(AnalysisLayout.PERIOD, false));
        } else if (!dims.isEmpty()) {
            order = List.of(new OrderBy(query.metrics().getFirst().metric(), true));
        }
        return new SemanticQuery(
                query.version(),
                query.dataset(),
                query.metrics(),
                List.of(),
                dims,
                query.filters(),
                null,
                time,
                order,
                PAGE_ROWS,
                SemanticQuery.Options.DEFAULTS);
    }

    private static List<Object> tuple(Map<String, Object> row, List<String> keys) {
        return keys.stream().map(row::get).toList();
    }

    private void calculate(List<Map<String, Object>> rows, Calculation c, String key) {
        if ("fixed".equals(c.op())) {
            var lookup = new HashMap<List<Object>, Object>();
            for (var row : group(c.by()).rows()) {
                lookup.put(tuple(row, c.by()), row.get(c.metric()));
            }
            for (var row : rows) {
                row.put(key, lookup.get(tuple(row, c.by())));
            }
            return;
        }
        var partitions = new LinkedHashMap<List<Object>, List<Map<String, Object>>>();
        for (var row : rows) {
            partitions.computeIfAbsent(tuple(row, c.by()), ignored -> new ArrayList<>()).add(row);
        }
        for (var part : partitions.values()) {
            var values = part.stream().map(row -> number(row.get(c.metric()))).toList();
            var sorted =
                    values.stream()
                            .filter(java.util.Objects::nonNull)
                            .sorted(java.util.Comparator.reverseOrder())
                            .toList();
            BigDecimal sum = sorted.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal running = BigDecimal.ZERO;
            int n = java.util.Objects.requireNonNullElse(c.window(), 3);
            for (int i = 0; i < part.size(); i++) {
                BigDecimal v = values.get(i);
                if (v != null) {
                    running = running.add(v);
                }
                Object value =
                        switch (c.op()) {
                            case "sum" -> sorted.isEmpty() ? null : sum;
                            case "count" -> sorted.size();
                            case "avg" -> divide(sum, BigDecimal.valueOf(sorted.size()));
                            case "max" -> sorted.isEmpty() ? null : sorted.getFirst();
                            case "min" -> sorted.isEmpty() ? null : sorted.getLast();
                            case "running" -> v == null ? null : running;
                            case "rank" -> v == null ? null : sorted.indexOf(v) + 1;
                            case "lag" -> i == 0 ? null : values.get(i - 1);
                            case "moving" -> mean(values.subList(Math.max(0, i + 1 - n), i + 1));
                            case "share" -> v == null ? null : divide(v, sum);
                            default -> throw invalid("未知计算方式");
                        };
                part.get(i).put(key, value);
            }
        }
    }

    private static @Nullable BigDecimal number(Object value) {
        return value instanceof Number n ? new BigDecimal(n.toString()).stripTrailingZeros() : null;
    }

    private static @Nullable BigDecimal mean(List<BigDecimal> values) {
        var present = values.stream().filter(java.util.Objects::nonNull).toList();
        return divide(
                present.stream().reduce(BigDecimal.ZERO, BigDecimal::add),
                BigDecimal.valueOf(present.size()));
    }

    private static @Nullable BigDecimal divide(BigDecimal value, BigDecimal divisor) {
        return divisor.signum() == 0 ? null : value.divide(divisor, MathContext.DECIMAL64);
    }
}
