package io.staffos.agent.chart;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A chart suggestion the web client renders with ECharts.
 *
 * @param type kpi, line, bar or table
 * @param x column on the x axis
 * @param y metric columns
 * @param series column that splits series (line charts with one dimension)
 * @param percent y values are ratios to show as percentages
 */
public record ChartSpec(
        String type, @Nullable String x, List<String> y, @Nullable String series, boolean percent) {
    public ChartSpec {
        y = io.staffos.common.Copies.list(y);
    }
}
