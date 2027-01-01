package io.staffos.app.eval.unfamiliar;

import io.staffos.app.eval.unfamiliar.NumberAudit.Order;
import io.staffos.app.eval.unfamiliar.NumberAudit.Reference;
import io.staffos.app.eval.unfamiliar.NumberAudit.Verdict;
import io.staffos.common.Hashing;
import io.staffos.query.result.QueryResult;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/** 经验回放前封存分组与独立参考。输出只含摘要和分类计数，不导出问题或业务行。 */
final class ExperienceBaseline {
    enum Split {
        DEVELOPMENT,
        CALIBRATION,
        ACCEPTANCE
    }

    record Context(
            String revision,
            String model,
            String clock,
            String snapshot,
            String access,
            long semanticVersion) {
        Context {
            requireKeys(revision, model, clock, snapshot, access);
        }
    }

    /** 来源由参考方分配。同一任务族、根任务或源批次的改写不得进入其他集合。 */
    record Sample(
            String id,
            Split split,
            String family,
            String root,
            String sourceBatch,
            @Nullable Truth truth) {
        Sample {
            requireKeys(id, family, root, sourceBatch);
            Objects.requireNonNull(split);
        }
    }

    /** 条件指纹来自事先标注的独立请求，参考行来自独立账本。无单位的维度用空串占位。 */
    record Truth(
            Reference ledger,
            String conditions,
            String sqlHash,
            List<String> units,
            List<String> sortKeys) {
        Truth {
            requireKeys(conditions, sqlHash);
            units = List.copyOf(units);
            sortKeys = List.copyOf(sortKeys);
            if (ledger.columns().size() != units.size()
                    || units.stream().allMatch(String::isBlank)
                    || !ledger.columns().containsAll(sortKeys)
                    || (ledger.order() == Order.ORDERED) == sortKeys.isEmpty()) {
                throw new IllegalArgumentException("参考单位或排序字段与账本不符");
            }
        }
    }

    record Observation(@Nullable QueryResult result, List<Map<String, Object>> rows) {}

    /** denominator 和 counts 保留逐轮口径，任务数按根去重且要求每轮都有独立验证。 */
    record Report(
            String digest,
            int denominator,
            Map<Verdict, Integer> counts,
            int taskCount,
            long verifiedTasks) {}

    private final Context context;
    private final List<Sample> acceptance;
    private final String digest;

    ExperienceBaseline(Context context, List<Sample> samples) {
        this.context = Objects.requireNonNull(context);
        var ids = new HashSet<String>();
        var splits = new HashMap<List<String>, Split>();
        for (var sample : samples) {
            if (!ids.add(sample.id())) {
                throw new IllegalArgumentException("重复的样本编号");
            }
            isolate(splits, "family", sample.family(), sample.split());
            isolate(splits, "root", sample.root(), sample.split());
            isolate(splits, "batch", sample.sourceBatch(), sample.split());
        }
        var sorted = samples.stream().sorted(Comparator.comparing(Sample::id)).toList();
        acceptance = sorted.stream().filter(s -> s.split() == Split.ACCEPTANCE).toList();
        if (acceptance.isEmpty()) {
            throw new IllegalArgumentException("独立验收集为空");
        }
        digest =
                Hashing.sha256(
                        JsonMapper.builder().build().writeValueAsString(List.of(context, sorted)));
    }

    String digest() {
        return digest;
    }

    private static void isolate(
            Map<List<String>, Split> splits, String kind, String key, Split split) {
        var prior = splits.putIfAbsent(List.of(kind, key), split);
        if (prior != null && prior != split) {
            throw new IllegalArgumentException("开发、校准和独立验收的样本来源重叠");
        }
    }

    private static void requireKeys(String... keys) {
        for (String key : keys) {
            if (key.isBlank() || !key.equals(key.strip())) {
                throw new IllegalArgumentException("封存字段缺失或含首尾空白");
            }
        }
    }

    /** 基线和候选共用同一份封存清单。漏答留在分母中，不能用提交的结果数替代题数。 */
    Report score(Context actual, Map<String, Observation> results) {
        if (!context.equals(actual)) {
            throw new IllegalArgumentException("回放上下文与封存版本不一致");
        }
        var remaining = new HashMap<>(results);
        var counts = new EnumMap<Verdict, Integer>(Verdict.class);
        var tasks = new HashMap<String, Boolean>();
        for (var sample : acceptance) {
            var verdict = check(sample.truth(), remaining.remove(sample.id()));
            counts.merge(verdict, 1, Integer::sum);
            tasks.merge(sample.root(), verdict == Verdict.VERIFIED, Boolean::logicalAnd);
        }
        if (!remaining.isEmpty()) {
            throw new IllegalArgumentException("结果包含非验收样本");
        }
        return new Report(
                digest,
                acceptance.size(),
                Map.copyOf(counts),
                tasks.size(),
                tasks.values().stream().filter(Boolean.TRUE::equals).count());
    }

    private Verdict check(@Nullable Truth truth, @Nullable Observation observation) {
        if (truth == null) {
            return Verdict.NO_REFERENCE;
        }
        if (observation == null) {
            return Verdict.NO_RESULT;
        }
        var ledger = truth.ledger();
        var result = observation.result();
        if (result == null || !"ok".equals(result.status())) {
            return Verdict.NO_RESULT;
        }
        // 快照或权限变化会连带影响行值，先识别不可比较的回放。
        var lineage = result.lineage();
        if (!lineage.unverified()
                && (!context.access().equals(lineage.aclFingerprint())
                        || !context.snapshot().equals(lineage.dataAsOf())
                        || context.semanticVersion() != lineage.modelVersion())) {
            return Verdict.STALE_CONTEXT;
        }
        var rows = observation.rows();
        // 先按完整行集检查漏行、重复次数及明细抵销，再只比较显式排序键的位置。
        var bag =
                new Reference(
                        ledger.columns(),
                        ledger.datasets(),
                        ledger.calibers(),
                        Order.MULTISET,
                        ledger.rows());
        var verdict = NumberAudit.check(bag, result, rows);
        if (verdict != Verdict.VERIFIED) {
            return verdict;
        }
        // 空值填充等选项会改变实际表达式，却不在语义指纹中。
        if (!truth.conditions().equals(lineage.queryFingerprint())
                || !truth.sqlHash().equals(lineage.sqlHash())) {
            return Verdict.WRONG_CONDITIONS;
        }
        var units = result.columns().stream().map(c -> Objects.toString(c.unit(), "")).toList();
        if (!truth.units().equals(units)) {
            return Verdict.WRONG_UNIT;
        }
        for (var key : truth.sortKeys()) {
            int column = ledger.columns().indexOf(key);
            for (int i = 0; i < rows.size(); i++) {
                var expected = BindingAudit.normalize(ledger.rows().get(i).get(column));
                if (!Objects.equals(expected, BindingAudit.normalize(rows.get(i).get(key)))) {
                    return Verdict.WRONG_ORDER;
                }
            }
        }
        return Verdict.VERIFIED;
    }
}
