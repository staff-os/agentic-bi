package io.staffos.agent.nlq;

import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.semantic.model.Enums.Additivity;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.CaliberResolver;
import org.jspecify.annotations.Nullable;

/** Which calculations a metric allows, by the caliber this user would get. */
final class Additive {
    private Additive() {}

    /** Groups add up to the total, so shares and averages over groups mean something. */
    static boolean overGroups(String metric, SemanticModel model, Scope scope) {
        MetricCaliber c = caliber(metric, model, scope);
        return c == null
                || !c.isRatio() && !c.isComposite() && c.additivity() != Additivity.NON_ADDITIVE;
    }

    /** Days add up to the total, so an average per day means something. */
    static boolean overDays(String metric, SemanticModel model, Scope scope) {
        MetricCaliber c = caliber(metric, model, scope);
        return c == null
                || !c.isRatio() && !c.isComposite() && c.additivity() == Additivity.ADDITIVE;
    }

    /** Whether changes are differences in percentage points rather than percentages. */
    static boolean changesInPoints(String metric, SemanticModel model, Scope scope) {
        MetricCaliber c = caliber(metric, model, scope);
        return c != null && (c.isRatio() || c.additivity() == Additivity.NON_ADDITIVE);
    }

    /** 口径未定时由取数环节请用户选择口径，这里不下结论。 */
    private static @Nullable MetricCaliber caliber(
            String metric, SemanticModel model, Scope scope) {
        try {
            return new CaliberResolver().resolve(model, metric, null, scope.userId()).caliber();
        } catch (BiException e) {
            return null;
        }
    }
}
