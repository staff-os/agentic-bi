package io.staffos.semantic.service;

import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.Enums.Cardinality;
import io.staffos.semantic.model.Enums.MetricType;
import io.staffos.semantic.model.FieldFilter;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.MetricExpression;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.TableFamily;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Checks the rules from the data model design: every object belongs to a domain, calibers point at
 * existing fields, default calibers are active, joins cannot fan out, derived metrics have no
 * cycles, and keys are safe SQL identifiers.
 */
public final class SemanticModelValidator {
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]{0,62}");
    private static final Pattern TABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,127}");
    private static final Pattern COLUMN = Pattern.compile("[a-z_][a-z0-9_]{0,62}");
    private static final Pattern FIELD_EXPR = Pattern.compile("[a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*");
    private static final Pattern JOIN_ON =
            Pattern.compile(
                    "[a-z][a-z0-9_]*\\.[a-z][a-z0-9_]* = [a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*( AND"
                            + " [a-z][a-z0-9_]*\\.[a-z][a-z0-9_]* ="
                            + " [a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*)*");
    private static final Set<String> OPS =
            Set.of(
                    "eq", "ne", "in", "not_in", "gt", "gte", "lt", "lte", "between", "like",
                    "is_null");

    /** Throws {@link SemanticModelException} listing all problems, or returns normally. */
    public void validate(SemanticModel model) {
        List<String> problems = new ArrayList<>();
        for (var d : model.domains()) {
            key(problems, "domain", d.key());
            if (d.parent() != null && model.domain(d.parent()).isEmpty()) {
                problems.add("domain " + d.key() + ": parent " + d.parent() + " does not exist");
            }
        }
        for (var ds : model.datasets()) {
            checkDataset(model, ds, problems);
        }
        for (var dim : model.dimensions()) {
            key(problems, "dimension", dim.key());
            domain(model, problems, "dimension " + dim.key(), dim.domain());
            if (dim.parent() != null && model.dimension(dim.parent()).isEmpty()) {
                problems.add(
                        "dimension " + dim.key() + ": parent " + dim.parent() + " does not exist");
            }
        }
        for (var c : model.calibers()) {
            checkCaliber(model, c, problems);
        }
        for (var m : model.metrics()) {
            checkMetric(model, m, problems);
        }
        checkDerivedCycles(model, problems);
        for (var p : model.rowPolicies()) {
            if (model.dimension(p.dimension()).isEmpty()) {
                problems.add("row policy: dimension " + p.dimension() + " does not exist");
            }
        }
        if (!problems.isEmpty()) {
            throw new SemanticModelException(problems);
        }
        OntologyValidator.validateSnapshot(model);
    }

    private static void key(List<String> problems, String kind, String key) {
        if (!KEY.matcher(key).matches()) {
            problems.add(kind + " key '" + key + "' must match " + KEY.pattern());
        }
    }

    private static void domain(SemanticModel m, List<String> problems, String what, String domain) {
        if (m.domain(domain).isEmpty()) {
            problems.add(what + ": domain " + domain + " does not exist");
        }
    }

    private static void checkDataset(SemanticModel model, Dataset ds, List<String> problems) {
        String what = "dataset " + ds.key();
        key(problems, "dataset", ds.key());
        domain(model, problems, what, ds.domain());
        if (model.dataSource(ds.dataSource()).isEmpty()) {
            problems.add(what + ": data source " + ds.dataSource() + " does not exist");
        }
        checkBaseSql(ds, what, problems);
        Set<String> aliases = new HashSet<>();
        aliases.add(ds.baseAlias());
        for (var j : ds.joins()) {
            aliases.add(j.alias());
            if (j.cardinality() == Cardinality.ONE_TO_MANY) {
                problems.add(
                        what
                                + ": join to "
                                + j.table()
                                + " is one-to-many and would repeat base rows; model it as its own"
                                + " dataset");
            }
            if (!JOIN_ON.matcher(j.on()).matches()) {
                problems.add(
                        what + ": join condition '" + j.on() + "' must be alias.col = alias.col");
            }
        }
        Set<String> seen = new HashSet<>();
        for (DatasetField f : ds.fields()) {
            key(problems, what + " field", f.key());
            if (!seen.add(f.key())) {
                problems.add(what + ": duplicate field " + f.key());
            }
            if (f.calculated()) {
                if (f.uses().isEmpty()
                        || !aliases.containsAll(f.uses())
                        || f.expr().contains(";")
                        || f.expr().contains("--")
                        || f.expr().contains("/*")) {
                    problems.add(what + ": calculated field " + f.key() + " expression is invalid");
                }
            } else if (!FIELD_EXPR.matcher(f.expr()).matches() || !aliases.contains(f.alias())) {
                problems.add(
                        what + ": field " + f.key() + " expression '" + f.expr() + "' is invalid");
            }
            if (f.dimension() != null && model.dimension(f.dimension()).isEmpty()) {
                problems.add(
                        what + ": field " + f.key() + " binds unknown dimension " + f.dimension());
            }
        }
        if (ds.field(ds.timeField()).isEmpty()) {
            problems.add(what + ": time field " + ds.timeField() + " is not a field");
        }
        checkFamily(ds, what, problems);
    }

    /** 分段底表只接受安全标识符，日期不重叠、不留空，且按主时间字段所在的底表列切换。 */
    private static void checkFamily(Dataset ds, String what, List<String> problems) {
        var family = ds.family();
        if (family == null) {
            return;
        }
        TableFamily.problems(family.segments()).forEach(p -> problems.add(what + ": " + p));
        if (ds.customSql()) {
            problems.add(what + ": 自定义 SQL 不能配置分段底表");
        }
        family.tables().stream()
                .filter(t -> !TABLE.matcher(t).matches())
                .forEach(t -> problems.add(what + ": 分段底表名 '" + t + "' 不合法"));
        family.columns().stream()
                .filter(c -> !COLUMN.matcher(c).matches())
                .forEach(c -> problems.add(what + ": 分段底表的列名 '" + c + "' 不合法"));
        if (!family.tables().isEmpty() && !ds.readsBase(ds.baseTable())) {
            problems.add(what + ": 主表 " + ds.baseTable() + " 不在分段底表中");
        }
        ds.field(ds.timeField())
                .filter(f ->
                        f.calculated()
                                || !f.alias().equals(ds.baseAlias())
                                || !family.reads(f.expr().substring(f.expr().indexOf('.') + 1)))
                .ifPresent(f -> problems.add(what + ": 分段底表须按底表上的主时间字段切换"));
    }

    private static void checkBaseSql(Dataset ds, String what, List<String> problems) {
        if (!ds.customSql()) {
            return;
        }
        String sql = ds.baseSql();
        if (sql != null && (sql.length() > 20_000 || sql.contains(";"))) {
            problems.add(what + ": baseSql is invalid");
        }
    }

    private static void checkCaliber(SemanticModel model, MetricCaliber c, List<String> problems) {
        String what = "caliber " + c.id();
        if (!c.id().equals(c.metric() + "@v" + c.version())) {
            problems.add(what + ": id must be metric@vVERSION");
        }
        if (model.metric(c.metric()).isEmpty()) {
            problems.add(what + ": metric " + c.metric() + " does not exist");
        }
        String expression = c.expression();
        if (expression != null) {
            checkComposite(model, c, expression, problems);
            return;
        }
        var conversion = c.conversion();
        if (conversion != null) {
            if (c.metric().equals(conversion.baseMetric())
                    || c.metric().equals(conversion.conversionMetric())) {
                problems.add(what + ": conversion metric cannot reference itself");
            }
            if (model.metric(conversion.baseMetric()).isEmpty()) {
                problems.add(what + ": base metric " + conversion.baseMetric() + " does not exist");
            }
            if (model.metric(conversion.conversionMetric()).isEmpty()) {
                problems.add(
                        what
                                + ": conversion metric "
                                + conversion.conversionMetric()
                                + " does not exist");
            }
            return;
        }
        var ds = model.dataset(c.dataset());
        if (ds.isEmpty()) {
            problems.add(what + ": dataset " + c.dataset() + " does not exist");
            return;
        }
        boolean single = c.aggregation() != null;
        boolean ratio = c.numerator() != null && c.denominator() != null;
        if (single == ratio) {
            problems.add(what + ": set either aggregation or numerator and denominator");
        }
        for (var agg : java.util.Arrays.asList(c.aggregation(), c.numerator(), c.denominator())) {
            if (agg != null && ds.get().field(agg.field()).isEmpty()) {
                problems.add(what + ": field " + agg.field() + " is not in dataset " + c.dataset());
            }
        }
        for (FieldFilter f : c.filters()) {
            if (ds.get().field(f.field()).isEmpty()) {
                problems.add(
                        what + ": filter field " + f.field() + " is not in dataset " + c.dataset());
            }
            if (!OPS.contains(f.op())) {
                problems.add(what + ": filter operator " + f.op() + " is not supported");
            }
        }
        if (ds.get().field(c.timeField()).isEmpty()) {
            problems.add(
                    what + ": time field " + c.timeField() + " is not in dataset " + c.dataset());
        }
    }

    private static void checkComposite(
            SemanticModel model, MetricCaliber c, String expression, List<String> problems) {
        String what = "caliber " + c.id();
        if (c.aggregation() != null || c.numerator() != null || c.denominator() != null) {
            problems.add(what + ": a composite caliber has an expression only");
        }
        List<String> used;
        try {
            used = MetricExpression.metrics(expression);
        } catch (IllegalArgumentException e) {
            problems.add(what + ": " + e.getMessage());
            return;
        }
        if (used.size() > MetricExpression.MAX_METRICS) {
            problems.add(what + ": uses more than " + MetricExpression.MAX_METRICS + " metrics");
        }
        var owner = model.metric(c.metric());
        for (String k : used) {
            var dep = model.metric(k);
            if (dep.isEmpty() || dep.get().type() != MetricType.ATOMIC) {
                problems.add(what + ": " + k + " is not an atomic metric");
            } else {
                String defCal = dep.get().defaultCaliber();
                if (defCal != null
                        && model.caliber(defCal).map(MetricCaliber::isConversion).orElse(false)) {
                    problems.add(
                            what + ": " + k + " is a conversion metric and cannot be composed");
                }
                if (owner.isPresent() && !owner.get().dependsOn().contains(k)) {
                    problems.add(what + ": " + k + " is not listed in depends_on of " + c.metric());
                }
            }
        }
    }

    private static void checkMetric(SemanticModel model, Metric m, List<String> problems) {
        String what = "metric " + m.key();
        key(problems, "metric", m.key());
        domain(model, problems, what, m.domain());
        if (m.type() == MetricType.ATOMIC || m.type() == MetricType.COMPOSITE) {
            if (m.defaultCaliber() == null) {
                problems.add(what + ": atomic metric needs a default caliber");
            } else {
                var c = model.caliber(m.defaultCaliber());
                if (c.isEmpty() || !c.get().metric().equals(m.key())) {
                    problems.add(
                            what
                                    + ": default caliber "
                                    + m.defaultCaliber()
                                    + " is not its caliber");
                } else if (c.get().status() != CaliberStatus.ACTIVE) {
                    problems.add(
                            what + ": default caliber " + m.defaultCaliber() + " is not active");
                }
            }
        }
        for (String dep : m.dependsOn()) {
            if (model.metric(dep).isEmpty()) {
                problems.add(what + ": depends on unknown metric " + dep);
            }
        }
    }

    private static void checkDerivedCycles(SemanticModel model, List<String> problems) {
        Map<String, List<String>> deps = new HashMap<>();
        model.metrics().forEach(m -> deps.put(m.key(), m.dependsOn()));
        Map<String, Integer> state = new HashMap<>();
        for (String k : deps.keySet()) {
            if (visit(k, deps, state)) {
                problems.add("metric " + k + ": dependency cycle");
                return;
            }
        }
    }

    private static boolean visit(
            String k, Map<String, List<String>> deps, Map<String, Integer> st) {
        Integer s = st.get(k);
        if (s != null) {
            return s == 1;
        }
        st.put(k, 1);
        for (String d : deps.getOrDefault(k, List.of())) {
            if (visit(d, deps, st)) {
                return true;
            }
        }
        st.put(k, 2);
        return false;
    }
}
