package io.staffos.modeling;

import io.staffos.datasource.JoinCheck;
import io.staffos.datasource.jdbc.JoinAudit;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** 一条自动左关联的全量汇总。未核实的身份计数及无非空输入的求和保留空值。 */
public record RelationAudit(
        String alias,
        String status,
        long beforeRows,
        long afterRows,
        @Nullable Long beforeIdentities,
        @Nullable Long afterIdentities,
        long unmatchedRows,
        long multipleRows,
        long nullRows,
        long duplicateGroups,
        String reason,
        List<Total> totals) {
    /** 合计按十进制文本传递，防止客户端把高精度金额读成浮点数。 */
    public record Total(String metric, @Nullable String before, @Nullable String after) {}

    private static @Nullable String decimal(@Nullable BigDecimal amount) {
        return amount == null ? null : amount.toPlainString();
    }

    public RelationAudit {
        totals = List.copyOf(totals);
    }

    static RelationAudit unknown(String alias, String reason) {
        return new RelationAudit(alias, "UNKNOWN", 0, 0, null, null, 0, 0, 0, 0, reason, List.of());
    }

    static RelationAudit summarize(String alias, JoinAudit result, List<String> metrics) {
        var sums = new ArrayList<Total>();
        boolean changed = false;
        boolean missing = false;
        var identities = result.beforeIdentities();
        for (int i = 0; i < metrics.size(); i++) {
            var sum = result.sums().get(i);
            var before = sum.before();
            var after = sum.after();
            sums.add(new Total(metrics.get(i), decimal(before), decimal(after)));
            if (before == null || after == null) {
                missing = true;
                changed |= before != null || after != null;
            } else {
                changed |= before.compareTo(after) != 0;
            }
        }
        String status;
        String reason;
        if (result.beforeRows() == 0) {
            status = "UNKNOWN";
            reason = "主表没有记录，无法证明关联有效";
        } else if (result.duplicateGroups() > 0
                || result.multipleRows() > 0
                || result.beforeRows() != result.afterRows()) {
            status = "FAILED";
            reason = "目标键重复或左关联改变了行数";
        } else if (result.nullRows() > 0 || result.unmatchedRows() > 0) {
            status = "FAILED";
            reason = "主表存在空键或未匹配记录";
        } else if (identities != null
                && (result.beforeRows() != identities
                        || !identities.equals(result.afterIdentities()))) {
            status = "FAILED";
            reason = "主键身份数量不符";
        } else if (changed) {
            status = "FAILED";
            reason = "关联前后可加指标的合计不一致";
        } else if (missing) {
            status = "UNKNOWN";
            reason = "可加指标无有效值，无法复核合计";
        } else {
            status = "PASSED";
            reason = result.beforeIdentities() == null ? "关联行数已核对，无可用主键，未验证身份数" : "已核对关联行数及主键身份数";
        }
        return new RelationAudit(
                alias,
                status,
                result.beforeRows(),
                result.afterRows(),
                result.beforeIdentities(),
                result.afterIdentities(),
                result.unmatchedRows(),
                result.multipleRows(),
                result.nullRows(),
                result.duplicateGroups(),
                reason,
                sums);
    }

    JoinCheck check() {
        boolean known = !"UNKNOWN".equals(status);
        return new JoinCheck(
                known,
                known && duplicateGroups == 0 && multipleRows == 0,
                List.of(),
                beforeRows,
                beforeRows - unmatchedRows,
                "PASSED".equals(status) ? null : reason,
                nullRows);
    }
}
