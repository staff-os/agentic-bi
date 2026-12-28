package io.staffos.agent.nlq;

import io.staffos.common.Scope;
import io.staffos.query.QueryService;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.SemanticModel;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 记录计数与按独立对象分摊分别检查已发布的主表标识与计量单位。 */
public final class CountRequest {
    private static final Pattern DIVIDE =
            Pattern.compile(
                    "^(.{2,32}?)(?:的)?(?:总和|合计|总额|总量)(?:除以|÷)(?:去重后?的?|独立|不同)(.{1,20}?)(?:数量|个数|数)$");
    private static final Pattern DISTINCT =
            Pattern.compile(
                    "^每(?:个|一)?(?:独立|不同|去重后的)(.{1,20}?)(?:平均分摊|平摊|分摊|均摊|对应)(?:的)?(?:多少|几)(.{2,32})$");

    private CountRequest() {}

    /** 只能引用已经批准的去重口径，既不从名称猜标识，也不取一批样本的唯一率替代授权。 */
    static ParseOutcome.@Nullable Understood allocation(String text, CatalogRequest request) {
        var divide = DIVIDE.matcher(text);
        var distinct = DISTINCT.matcher(text);
        if (!divide.matches() && !distinct.matches()) {
            return null;
        }
        var metric = request.measure(divide.matches() ? divide.group(1) : distinct.group(2));
        String noun = divide.matches() ? divide.group(2) : distinct.group(1);
        var src = request.source();
        if (metric == null
                || !src.summable(metric)
                || !src.plainSum(metric)
                || !Objects.equals(
                        src.model().caliber(metric.defaultCaliber()).orElseThrow().timeField(),
                        src.ds().timeField())) {
            return null;
        }
        var choices = src.metrics().stream().filter(m -> binding(m, noun, src)).toList();
        if (choices.size() != 1) {
            return null;
        }
        var plan = src.division(metric, choices.getFirst(), null);
        return plan == null ? null : src.query(plan, request.dates(), List.of(), false, false);
    }

    private static boolean binding(Metric candidate, String noun, SpokenCalculations src) {
        var caliber = src.model().caliber(candidate.defaultCaliber()).orElseThrow();
        var agg = caliber.aggregation();
        if (agg == null
                || agg.fn() != AggFunction.COUNT_DISTINCT
                || !caliber.filters().isEmpty()
                || candidate.unit().isBlank()
                || !Objects.equals(caliber.timeField(), src.ds().timeField())
                || !src.ds().key().equals(caliber.dataset())) {
            return false;
        }
        var field = src.ds().field(agg.field()).orElse(null);
        if (field == null
                || field.calculated()
                || field.sensitivity() > src.scope().clearance()
                || !field.expr().startsWith(src.ds().baseAlias() + ".")
                || field.semanticType() != SemanticType.DIMENSION
                        && field.semanticType() != SemanticType.IDENTIFIER) {
            return false;
        }
        var name =
                candidate
                        .name()
                        .replaceFirst("^(?:独立|不同|去重后的|去重)", "")
                        .replaceFirst("(?:去重)?(?:数量|个数|数)$", "");
        return noun.equals(name);
    }

    /** 只接受整句已核实的计数对象与分组。禁止把筛选列补成计数对象。 */
    public static ParseOutcome groupedCount(
            String message,
            SemanticModel model,
            Scope scope,
            String key,
            QueryService queries,
            ParseOutcome otherwise) {
        var ds = model.dataset(key).orElse(null);
        if (ds == null || !message.matches(".*(?:几|多少).{1,7}[？?。]?$")) {
            return otherwise;
        }
        var exact = SpokenQuery.constrained(message, model, ds, scope, queries);
        if (exact == null
                || exact.query().dimensions().isEmpty()
                || exact.query().metrics().size() != 1
                || exact.query().filters() != null
                || exact.query().having() != null
                || !exact.query().derived().isEmpty()) {
            return otherwise;
        }
        var ref = exact.query().metrics().getFirst();
        var count = model.metric(ref.metric()).orElseThrow();
        return ref.projection() == null
                        && message.contains(count.name())
                        && !count.unit().isBlank()
                        && message.matches(".*(?:几|多少)" + Pattern.quote(count.unit()) + "[？?。]?$")
                        && new SpokenRowLimits(ds, scope, model, List.of(count)).recordKey(count)
                ? exact
                : otherwise;
    }
}
