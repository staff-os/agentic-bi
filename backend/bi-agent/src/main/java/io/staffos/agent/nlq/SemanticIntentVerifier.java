package io.staffos.agent.nlq;

import io.staffos.agent.nlq.Extra.Streak;
import io.staffos.agent.nlq.IntentBindings.TargetDatasets;
import io.staffos.agent.nlq.IntentBindings.VerificationException;
import io.staffos.agent.nlq.IntentDerivation.LimitScope;
import io.staffos.agent.nlq.IntentOrder.OrderContext;
import io.staffos.agent.nlq.IntentTimeVerifier.ResolvedTimeIntent;
import io.staffos.agent.nlq.SemanticIntent.HavingCondition;
import io.staffos.agent.nlq.SemanticIntent.QuerySpec;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticSearch;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** 确定性语义意图证据验证与安全编译器，仅允许可完整核验和回放的查询进入执行。 */
final class SemanticIntentVerifier {
    private static final int MAX_METRICS = 5;
    private static final int SENSITIVE_LEVEL = 2;
    private static final Set<String> HAVING_OPS = Set.of("gt", "gte", "lt", "lte", "eq");

    private SemanticIntentVerifier() {}

    static void require(boolean ok, String msg) {
        if (!ok) {
            throw new VerificationException(msg);
        }
    }

    private record DerivedPlan(@Nullable String calc, @Nullable Streak streak) {}

    private record Ctx(
            String q,
            QuerySpec spec,
            @Nullable QuestionFrame prev,
            SemanticModel m,
            Scope s,
            QueryService qs) {}

    static ParseOutcome verify(
            String q,
            SemanticIntent intent,
            SemanticModel all,
            Scope s,
            Turn turn,
            QueryService qs) {
        var m = all.forTenant(s.tenant());
        if (intent.status() != SemanticIntent.Status.EXECUTABLE) {
            return new ParseOutcome.Clarify("请明确要查询的条件。", "revise", q, List.of());
        }
        var spec = intent.query();
        if (spec == null || spec.metrics().isEmpty()) {
            throw new VerificationException("status 为 EXECUTABLE 时必须提供合法 metrics");
        }
        require(spec.metrics().size() <= MAX_METRICS, "单次查询最多支持 " + MAX_METRICS + " 个指标");
        require(!spec.detail(), "当前结构化语义查询不支持 detail=true 逐条明细模式");
        var c = new Ctx(q, spec, intent.followUp() ? turn.previous() : null, m, s, qs);
        var ms = spec.metrics().stream().map(r -> resolveMetric(r, m, s)).distinct().toList();
        var keys = ms.stream().map(Metric::key).toList();
        var target = resolveDatasets(spec.dataset(), ms, m, s);
        var dims = resolveDimensions(c, target);
        var ev = IntentDerivation.read(q, m, s, c.prev());
        var cat = new LanguageCatalog(m, s, false);
        var tq = ev.streak() == null ? q : ev.plain();
        var tm = IntentTimeVerifier.verify(tq, spec.time(), turn, intent.followUp(), cat, qs);
        if (target.crossFact()) {
            verifyCrossFact(ms, target.datasets(), dims, tm.grain(), m);
        }
        var plan = inheritDerived(c, verifyDerived(spec, keys, dims, ev), keys, dims, tm);
        var calc = plan.calc();
        IntentFilterBinder.BoundFilters f;
        try {
            var ls = new LimitScope(tm.compare(), calc, ev);
            f = IntentFilterBinder.bindAll(q, c.prev(), spec, target, ms, m, s, qs, ls);
            f = IntentFilterBinder.inheritFollowUp(q, f, turn, intent.followUp(), target, m, s);
            if (target.crossFact()) {
                verifyShared(f.filters().keySet(), target.datasets());
                verifyShared(f.excluded().keySet(), target.datasets());
            }
            if (c.prev() != null) {
                IntentFilterBinder.verifyInherited(f, target, m, s, qs);
            }
        } catch (IntentFilterBinder.NoMemberEvidence missing) {
            return new ParseOutcome.Clarify(
                    "无法在全部目标数据集核实筛选取值，请确认筛选条件或缩小数据范围。", "revise", q, List.of());
        }
        require(
                spec.having().isEmpty() || !dims.isEmpty() || tm.grain() != null,
                "汇总门槛 having 需要先指定分组维度 dimensions 或时间粒度 grain");
        var sub = spec.having().stream().map(h -> bindHaving(h, ms, tm.compare(), calc)).toList();
        var th = inheritHaving(c, sub, keys, dims, tm, calc);
        var octx = new OrderContext(keys, dims, tm.grain(), tm.compare(), calc, th);
        var ord = IntentOrder.resolve(q, spec, c.prev(), octx);
        var extra =
                new Extra(
                        f.either(),
                        f.rowLimits(),
                        plan.streak(),
                        null,
                        tm.days(),
                        ord.sorted(),
                        tm.cutoffPeriod());
        var frame =
                QuestionFrame.create(keys)
                        .dimensions(dims)
                        .filters(f.filters())
                        .excluded(f.excluded())
                        .thresholds(th)
                        .period(tm.dates(), tm.relative(), tm.n())
                        .grain(tm.grain())
                        .compare(tm.compare())
                        .calc(calc)
                        .rank(ord.top(), ord.ascending(), ord.by())
                        .extra(extra)
                        .build();
        frame = ev.check(frame, sub, Day.of(qs, s));
        var fuTurn = intent.followUp() ? turn : Turn.NEW;
        boolean bad =
                q.matches("(?s).*\\p{IsHan}.*")
                        ? new RuleBasedQuestionParser(qs).unresolved(q, m, s, fuTurn, frame, ms)
                        : ev.unresolvedForeign(frame, qs);
        require(!bad, "请确认尚未识别的业务范围或计量要求");
        return compileAndWrap(c, frame, target.crossFact());
    }

    private static ParseOutcome compileAndWrap(Ctx c, QuestionFrame f, boolean crossFact) {
        var d = f.dates();
        var h = d == null ? null : d.holiday();
        var miss =
                "yoy".equals(f.compare()) && h != null && h.lastYear() == null
                        ? HolidayPhrases.check(c.q(), f, c.qs(), c.m(), c.s())
                        : null;
        if (miss != null) {
            return miss;
        }
        var query = f.toQuery();
        var unmet = QueryRequirements.problem(c.q(), query, c.m(), c.qs().today());
        require(unmet == null, Objects.toString(unmet, ""));
        if (FilterConflict.impossible(query.filters())
                || FilterConflict.impossible(query.having())) {
            return new ParseOutcome.Clarify(FilterConflict.HINT, "revise", c.q(), List.of());
        }
        try {
            require(
                    !crossFact || c.qs().compile(query, c.m(), c.s()).masks().isEmpty(),
                    "跨事实查询不支持按脱敏维度对齐");
        } catch (BiException ex) {
            if ("TIME_RANGE_REQUIRED".equals(ex.details().get("reason"))) {
                return new ParseOutcome.Clarify(ex.getMessage(), "revise", c.q(), List.of());
            }
            throw new VerificationException("语义查询编译失败：" + ex.getMessage());
        }
        var restored = QuestionFrame.fromMap(f.toMap());
        require(restored != null && restored.toQuery().equals(query), "生成的查询包含追问帧无法完整还原的条件");
        var prev = c.prev();
        var fu = prev == null ? null : FollowUps.difference(prev, f, c.m());
        var u = new ArrayList<>(FrameText.understood(f, c.m()));
        u.add(0, fu != null ? "由模型解析追问" : "由模型解析为语义查询");
        return new ParseOutcome.Understood(query, f.withUnderstood(u), "model", fu);
    }

    private static Metric resolveMetric(String raw, SemanticModel m, Scope s) {
        return m.metric(raw)
                .filter(x -> SemanticSearch.queryable(m, x, s))
                .orElseGet(() -> {
                    var by =
                            m.metrics().stream()
                                    .filter(x ->
                                            RuleBasedQuestionParser.named(x, raw)
                                                    && SemanticSearch.queryable(m, x, s))
                                    .toList();
                    require(by.size() == 1, "未在当前授权目录中找到唯一指标: " + raw);
                    return by.getFirst();
                });
    }

    private static TargetDatasets resolveDatasets(
            @Nullable String exp, List<Metric> ms, SemanticModel m, Scope s) {
        var keys = new LinkedHashSet<String>();
        for (var x : ms) {
            var src = m.datasetsOf(x.key());
            require(!src.isEmpty(), "指标缺少可用来源数据集");
            keys.addAll(src);
        }
        require(exp == null || keys.contains(exp), "指定数据集与指标来源不一致");
        var list =
                keys.stream()
                        .map(k ->
                                m.dataset(k)
                                        .filter(d -> SemanticSearch.visible(m, d.domain(), s))
                                        .orElseThrow(
                                                () -> new VerificationException("指标缺少可用来源数据集")))
                        .toList();
        return new TargetDatasets(list, list.size() > 1);
    }

    private static void verifyCrossFact(
            List<Metric> ms,
            List<Dataset> dss,
            List<String> dims,
            @Nullable String grain,
            SemanticModel m) {
        require(!dims.isEmpty() || grain != null, "跨数据集并排查询必须指定共同分组维度或时间粒度");
        var first = dss.getFirst();
        require(
                dss.stream()
                        .allMatch(d ->
                                d.dataSource().equals(first.dataSource())
                                        && d.domain().equals(first.domain())),
                "跨数据集查询仅支持同一数据源与业务域下的事实表");
        for (var x : ms) {
            var cal = IntentCatalogContext.defaultCaliber(m, x);
            var ds =
                    cal == null || cal.dataset() == null
                            ? null
                            : m.dataset(cal.dataset()).orElse(null);
            require(
                    ds != null && IntentCatalogContext.isCrossFactEligibleMetric(m, ds, x),
                    "跨数据集查询仅支持无额外内置条件的可加求和指标: " + x.key());
        }
        verifyShared(dims, dss);
    }

    private static void verifyShared(Iterable<String> dims, List<Dataset> dss) {
        for (String dim : dims) {
            String type = null;
            for (Dataset ds : dss) {
                long n = ds.fields().stream().filter(f -> dim.equals(f.dimension())).count();
                var field = ds.fieldForDimension(dim).orElse(null);
                if (n != 1 || field == null || field.sensitivity() >= SENSITIVE_LEVEL) {
                    throw new VerificationException("维度 " + dim + " 不是所有目标数据集共享的非敏感维度，无法跨表对齐");
                }
                String actual = Objects.toString(field.dataType(), "");
                require(type == null || type.equals(actual), "共享维度 " + dim + " 在不同数据集中的数据类型不一致");
                type = actual;
            }
        }
    }

    private static DerivedPlan verifyDerived(
            QuerySpec spec, List<String> keys, List<String> dims, IntentDerivation ev) {
        String calc = null;
        Streak streak = null;
        for (var d : spec.derived()) {
            String expr = d.expr().replaceAll("\\s+", "");
            if (expr.matches("(?:ratio|share|daily)\\(.+\\)")) {
                String fn = expr.substring(0, expr.indexOf('('));
                int arity = QuestionFrame.RATIO.equals(fn) ? 2 : 1;
                require(
                        keys.size() == arity
                                && expr.equals(fn + "(" + String.join(",", keys) + ")"),
                        arity == 2 ? "ratio 分子分母顺序必须与声明的两个指标一致" : "计算操作数与指标不一致");
                require(calc == null, "单次查询仅支持一个派生计算方式，不能同时使用: " + expr);
                calc = fn;
            } else if ((expr.startsWith("falls(") || expr.startsWith("rises("))
                    && expr.endsWith(")")) {
                require(streak == null, "暂不支持同时声明多个连续变化条件: " + expr);
                streak = ev.requireStreak(expr, keys, dims);
            } else {
                throw new VerificationException("当前不支持的派生计算表达式: " + d.expr());
            }
        }
        return new DerivedPlan(calc, streak);
    }

    private static List<String> resolveDimensions(Ctx c, TargetDatasets target) {
        var dims = c.spec().dimensions();
        var dss = target.datasets();
        var prev = c.prev();
        if (prev == null || !dims.isEmpty() || IntentFilterBinder.hasGroupDropCue(c.q())) {
            return dims.stream()
                    .map(r -> IntentBindings.resolveDimension(r, dss, c.m(), c.s()).key())
                    .distinct()
                    .toList();
        }
        return prev.dimensions().stream()
                .filter(d ->
                        !GroupingTerms.removed(
                                c.q(), IntentBindings.resolveDimension(d, dss, c.m(), c.s())))
                .toList();
    }

    private static DerivedPlan inheritDerived(
            Ctx c, DerivedPlan cur, List<String> keys, List<String> dims, ResolvedTimeIntent tm) {
        var p = c.prev();
        if (p == null
                || !c.spec().derived().isEmpty()
                || IntentFilterBinder.hasDerivedDropCue(c.q())) {
            return cur;
        }
        String calc =
                switch (String.valueOf(p.calc())) {
                    case QuestionFrame.RATIO -> keys.size() == 2 ? QuestionFrame.RATIO : null;
                    case QuestionFrame.SHARE ->
                            !dims.isEmpty() || tm.grain() != null ? QuestionFrame.SHARE : null;
                    case QuestionFrame.DAILY -> QuestionFrame.DAILY;
                    default -> null;
                };
        var sk = keys.size() == 1 && !dims.isEmpty() ? p.extra().streak() : null;
        return new DerivedPlan(calc, sk);
    }

    private static List<Threshold> inheritHaving(
            Ctx c,
            List<Threshold> th,
            List<String> keys,
            List<String> dims,
            ResolvedTimeIntent tm,
            @Nullable String calc) {
        var prev = c.prev();
        if (prev == null
                || prev.thresholds().isEmpty()
                || IntentFilterBinder.hasHavingDropCue(c.q())
                || dims.isEmpty() && tm.grain() == null) {
            return th;
        }
        var merged = new LinkedHashSet<>(th);
        for (var p : prev.thresholds()) {
            boolean rep =
                    th.stream()
                            .anyMatch(t ->
                                    t.metric().equals(p.metric())
                                            && Objects.equals(t.kind(), p.kind())
                                            && IntentFilterBinder.replaces(c.q(), p.op(), t.op()));
            if (p.on(keys) && p.fits(calc) && (!p.ofChange() || tm.compare() != null) && !rep) {
                merged.add(p);
            }
        }
        return List.copyOf(merged);
    }

    static void verifyCompareHaving(
            List<HavingCondition> totals,
            List<Metric> ms,
            @Nullable LimitScope ls,
            SemanticIntent.@Nullable TimeIntent tm,
            List<Threshold> parsed,
            List<Extra.RowLimit> rows,
            SemanticModel m) {
        String cmp = ls != null ? ls.compare() : tm == null ? null : tm.compare();
        String calc = ls == null ? null : ls.calc();
        for (var h : totals) {
            var t = bindHaving(h, ms, cmp, calc);
            require(
                    t.ofChange()
                            || parsed.contains(t) && !IntentDerivation.coveredByRow(t, rows, m),
                    "汇总门槛不能复用单条记录条件");
        }
    }

    private static Threshold bindHaving(
            HavingCondition h, List<Metric> ms, @Nullable String cmp, @Nullable String calc) {
        require(HAVING_OPS.contains(h.op()), "不支持的 having 操作符: " + h.op());
        if (QuestionFrame.RATIO_COLUMN.equals(h.field()) && QuestionFrame.RATIO.equals(calc)) {
            var v = normalizeDerivedUnit(h.value(), h.unit(), false);
            return new Threshold(h.field(), h.op(), v);
        }
        for (var x : ms) {
            if (x.key().equals(h.field()) || RuleBasedQuestionParser.named(x, h.field())) {
                var u = Objects.toString(x.unit(), "");
                var v = IntentFilterBinder.convertUnitIfPresent(h.value(), h.unit(), u);
                return new Threshold(x.key(), h.op(), v);
            }
        }
        require(cmp != null, "having 门槛字段未在 metrics 中声明: " + h.field());
        var keys =
                QuestionFrame.RATIO.equals(calc)
                        ? List.of(QuestionFrame.RATIO_COLUMN)
                        : ms.stream().map(Metric::key).toList();
        for (String key : keys) {
            String change = key + "_" + cmp;
            boolean pts = h.field().equals(change + "_diff");
            if (pts || h.field().equals(change)) {
                var v = normalizeDerivedUnit(h.value(), h.unit(), pts);
                return new Threshold(key, h.op(), v, pts ? Threshold.POINTS : Threshold.CHANGE);
            }
        }
        throw new VerificationException("having 门槛字段不是已声明的指标或对比列");
    }

    static BigDecimal normalizeDerivedUnit(BigDecimal val, @Nullable String unit, boolean points) {
        if (unit == null || unit.isBlank()) {
            return val;
        }
        String norm = unit.strip().toLowerCase(Locale.ROOT);
        require(
                Set.of("%", "％", "percent", "pct").contains(norm)
                        || points && Set.of("百分点", "个百分点", "pp").contains(norm),
                "派生或对比门槛不支持单位「" + unit + "」");
        return new BigDecimal(val.movePointLeft(2).stripTrailingZeros().toPlainString());
    }
}
