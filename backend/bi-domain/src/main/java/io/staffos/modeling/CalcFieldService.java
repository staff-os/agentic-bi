package io.staffos.modeling;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.common.mask.MaskPattern;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.TablePreview;
import io.staffos.datasource.ValueCount;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.semantic.model.Dataset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What the calculated and group field dialogs show before saving: whether the expression works, its
 * type and a few values, and how many rows fall into each group. Values are read with the user's
 * row permissions and masked above their clearance.
 */
public final class CalcFieldService {
    /** Sample values a check shows. */
    public static final int SAMPLES = 5;

    /** Rows a group preview lists. */
    public static final int MAX_GROUP_ROWS = CalcChecks.MAX_GROUPS + 1;

    private final ModelingService modeling;
    private final DataSourceService dataSources;

    CalcFieldService(ModelingService modeling, DataSourceService dataSources) {
        this.modeling = modeling;
        this.dataSources = dataSources;
    }

    /**
     * The result of checking a calculated field.
     *
     * @param type value type in words ({@code 数字}, {@code 文本}, {@code 日期}); empty on errors
     * @param sensitivity the level it publishes with: its own, raised to what it reads
     * @param samples up to {@link #SAMPLES} distinct non-empty values
     * @param masked the user may not see its values
     * @param issues errors and warnings for the field
     */
    public record CalcCheck(
            String type,
            int sensitivity,
            List<String> samples,
            boolean masked,
            List<Issue> issues) {}

    /**
     * Rows in one group.
     *
     * @param group the group name (or the value itself, when values outside the groups keep it)
     * @param rows rows the user may see in it
     */
    public record GroupCount(String group, long rows) {}

    /** Checks a calculated field as it would be added to (or replace its key in) the draft. */
    public CalcCheck check(
            String tenant, String key, DatasetSpec draft, FieldSpec field, Scope scope) {
        Context c = context(tenant, key, draft, field);
        List<Issue> issues = new ArrayList<>();
        CalcChecks.check(c.spec(), c.previous(), c.dialect(), issues);
        List<Issue> own =
                issues.stream().filter(i -> i.target().equals("field:" + field.key())).toList();
        if (own.stream().anyMatch(Issue::blocking)) {
            return new CalcCheck("", field.sensitivity(), List.of(), false, own);
        }
        CalcSql.Rendered r = CalcSql.render(c.spec(), field, c.dialect());
        int sensitivity = Math.max(field.sensitivity(), r.sensitivity());
        if (sensitivity > scope.clearance()) {
            return new CalcCheck(r.type().label(), sensitivity, List.of(), true, own);
        }
        List<Object> filter = new ArrayList<>();
        String where = where(c.dataset(), "(" + r.sql() + ") IS NOT NULL", scope, filter);
        List<Object> params = new ArrayList<>();
        String sql =
                "SELECT DISTINCT "
                        + r.sql()
                        + " AS v FROM "
                        + SpecCompiler.from(c.dataset(), where, c.dialect(), params)
                        + where
                        + CalcRenderer.of(c.dialect()).limit(SAMPLES);
        params.addAll(filter);
        TablePreview p =
                dataSources.select(tenant, c.source().key(), sql, params, Map.of(), SAMPLES);
        List<String> samples = p.rows().stream().map(row -> text(row.get(0))).toList();
        return new CalcCheck(r.type().label(), sensitivity, samples, false, own);
    }

    /** Rows per group of a group field, largest first. */
    public List<GroupCount> groups(
            String tenant, String key, DatasetSpec draft, FieldSpec field, Scope scope) {
        Context c = context(tenant, key, draft, field);
        if (!Objects.requireNonNull(field.calc()).group()) {
            throw invalid("不是分组字段");
        }
        CalcSql.Rendered r = render(c, field);
        int sensitivity = Math.max(field.sensitivity(), r.sensitivity());
        List<Object> filter = new ArrayList<>();
        String where = where(c.dataset(), "", scope, filter);
        List<Object> params = new ArrayList<>();
        String sql =
                "SELECT "
                        + r.sql()
                        + " AS g, COUNT(*) AS n FROM "
                        + SpecCompiler.from(c.dataset(), r.sql() + where, c.dialect(), params)
                        + where
                        + " GROUP BY "
                        + r.sql()
                        + " ORDER BY n DESC";
        params.addAll(filter);
        Map<String, MaskPattern> masked =
                sensitivity > scope.clearance() ? Map.of("g", MaskPattern.FULL) : Map.of();
        TablePreview p =
                dataSources.select(tenant, c.source().key(), sql, params, masked, MAX_GROUP_ROWS);
        return p.rows().stream()
                .map(row ->
                        new GroupCount(
                                row.get(0) == null ? "（空）" : text(row.get(0)), count(row.get(1))))
                .toList();
    }

    /** The most frequent values of a field (a column or a calculated field), most frequent first. */
    List<ValueCount> distinct(
            String tenant, String key, DatasetSpec draft, FieldSpec field, int limit, Scope scope) {
        if (field.calculated()) {
            return values(tenant, key, draft, field, limit, scope);
        }
        if (field.sensitivity() > scope.clearance()) {
            return List.of();
        }
        boolean onBase = field.alias().equals(draft.base().alias());
        if (onBase && (draft.base().customSql() || !draft.segments().isEmpty())) {
            return baseValues(tenant, key, draft, field, limit, scope);
        }
        DataSourceRecord source = modeling.sourceOf(tenant, key, draft);
        draft.tableOf(field.alias())
                .orElseThrow(() ->
                        new BiException(
                                ErrorCode.INVALID_REQUEST,
                                "字段所在的表已不在数据集中",
                                Map.of("field", "field")));
        return baseValues(tenant, key, draft, field, limit, scope);
    }

    /** 按查看人行权限与分段/自定义底表采集维度取值。 */
    private List<ValueCount> baseValues(
            String tenant, String key, DatasetSpec draft, FieldSpec field, int limit, Scope scope) {
        DataSourceRecord source = modeling.sourceOf(tenant, key, draft);
        String dialect = SpecCompiler.dialect(SqlDatasets.modelable(source));
        DatasetSpec spec = draft.withField(field.shown());
        modeling.requireSegments(tenant, spec, source);
        Dataset ds = SpecCompiler.dataset(spec, dialect);
        String expr = field.alias() + "." + field.column();
        List<Object> params = new ArrayList<>();
        String sql =
                "SELECT "
                        + expr
                        + " AS v, COUNT(*) AS n FROM "
                        + SpecCompiler.from(ds, expr, dialect, params)
                        + where(ds, expr + " IS NOT NULL", scope, params)
                        + " GROUP BY "
                        + expr
                        + " ORDER BY n DESC"
                        + CalcRenderer.of(dialect).limit(limit);
        TablePreview p = dataSources.select(tenant, source.key(), sql, params, Map.of(), limit);
        return p.rows().stream()
                .map(row -> new ValueCount(text(row.get(0)), count(row.get(1))))
                .toList();
    }

    private List<ValueCount> values(
            String tenant, String key, DatasetSpec draft, FieldSpec field, int limit, Scope scope) {
        Context c = context(tenant, key, draft, field);
        CalcSql.Rendered r = render(c, field);
        int sensitivity = Math.max(field.sensitivity(), r.sensitivity());
        if (sensitivity > scope.clearance()) {
            return List.of();
        }
        List<Object> params = new ArrayList<>();
        String sql =
                "SELECT "
                        + r.sql()
                        + " AS v, COUNT(*) AS n FROM "
                        + SpecCompiler.from(c.dataset(), r.sql(), c.dialect(), params)
                        + where(c.dataset(), "(" + r.sql() + ") IS NOT NULL", scope, params)
                        + " GROUP BY "
                        + r.sql()
                        + " ORDER BY n DESC"
                        + CalcRenderer.of(c.dialect()).limit(limit);
        TablePreview p = dataSources.select(tenant, c.source().key(), sql, params, Map.of(), limit);
        return p.rows().stream()
                .map(row -> new ValueCount(text(row.get(0)), count(row.get(1))))
                .toList();
    }

    private record Context(
            DataSourceRecord source,
            String dialect,
            DatasetSpec spec,
            @org.jspecify.annotations.Nullable DatasetSpec previous,
            Dataset dataset) {}

    private Context context(String tenant, String key, DatasetSpec draft, FieldSpec field) {
        if (!field.calculated()) {
            throw invalid("字段 " + field.key() + " 不是计算字段");
        }
        DataSourceRecord source = modeling.sourceOf(tenant, key, draft);
        String dialect = SpecCompiler.dialect(SqlDatasets.modelable(source));
        DatasetSpec spec = draft.withField(field);
        DatasetSpec reading = draft.withField(field.shown());
        modeling.requireSegments(tenant, reading, source);
        DatasetSpec previous =
                modeling.find(tenant, key).map(DatasetRecord::published).orElse(null);
        return new Context(source, dialect, spec, previous, SpecCompiler.dataset(reading, dialect));
    }

    private static CalcSql.Rendered render(Context c, FieldSpec field) {
        try {
            return CalcSql.render(c.spec(), field, c.dialect());
        } catch (CalcExpression.CalcError e) {
            throw invalid(field.name() + "：" + e.describe());
        }
    }

    private String where(Dataset ds, String condition, Scope scope, List<Object> params) {
        String rows = modeling.rowFilter(ds, scope, params);
        List<String> parts = new ArrayList<>();
        if (!condition.isEmpty()) {
            parts.add(condition);
        }
        if (!rows.isEmpty()) {
            parts.add(rows);
        }
        return parts.isEmpty() ? "" : " WHERE " + String.join(" AND ", parts);
    }

    private static String text(@org.jspecify.annotations.Nullable Object v) {
        return v == null ? "" : v.toString();
    }

    private static long count(@org.jspecify.annotations.Nullable Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private static BiException invalid(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message, Map.of("field", "calc"));
    }
}
