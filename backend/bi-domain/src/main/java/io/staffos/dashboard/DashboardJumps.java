package io.staffos.dashboard;

import io.staffos.common.Scope;
import io.staffos.dashboard.DashboardSpec.DimensionFilter;
import io.staffos.dashboard.DashboardSpec.Widget;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Where widgets lead: which dashboards a viewer can open from another one. */
public final class DashboardJumps {
    private DashboardJumps() {}

    /**
     * A dashboard to jump to, with the filters that can take over what the viewer is looking at.
     *
     * @param title its published title
     * @param time whether it has a time filter
     * @param dimensions dimensions it can be filtered by
     */
    public record JumpTarget(String title, boolean time, List<String> dimensions) {
        public JumpTarget {
            dimensions = List.copyOf(dimensions);
        }
    }

    /** The dashboards the widgets of {@code r} lead to, by id, that the viewer can open. */
    static Map<String, JumpTarget> targets(DashboardStore store, DashboardRecord r, Scope s) {
        Map<String, JumpTarget> out = new LinkedHashMap<>();
        for (Widget w : r.visible().widgets()) {
            DashboardSpec.Jump jump = w.jump();
            if (jump == null || out.containsKey(jump.dashboard())) {
                continue;
            }
            // 打不开的看板不出现在入口中，也不透露它的名称。
            DashboardSpec target =
                    store.find(jump.dashboard())
                            .filter(t -> DashboardService.canView(t, s))
                            .map(DashboardRecord::published)
                            .orElse(null);
            if (target != null) {
                out.put(
                        jump.dashboard(),
                        new JumpTarget(
                                target.title(),
                                target.filters().time() != null,
                                target.filters().dimensions().stream()
                                        .map(DimensionFilter::dimension)
                                        .toList()));
            }
        }
        return out;
    }

    /** Why a widget cannot lead where it says, or null. */
    static @Nullable String problem(DashboardStore store, Widget w, String from, Scope s) {
        DashboardSpec.Jump jump = w.jump();
        if (jump == null) {
            return null;
        }
        if (jump.dashboard().equals(from)) {
            return "不能跳转到当前看板";
        }
        DashboardRecord target =
                store.find(jump.dashboard())
                        .filter(t -> DashboardService.canView(t, s))
                        .orElse(null);
        if (target == null) {
            return "要跳转的看板不存在或你没有查看权限";
        }
        return target.published() == null ? "要跳转的看板还没有发布" : null;
    }
}
