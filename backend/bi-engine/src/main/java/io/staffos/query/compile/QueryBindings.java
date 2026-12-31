package io.staffos.query.compile;

import io.staffos.common.Hashing;
import io.staffos.query.compile.SemanticCompiler.BoundDim;
import io.staffos.query.compile.SemanticCompiler.Branch;
import io.staffos.query.result.QualityLookup;
import io.staffos.query.time.ResolvedTime;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 固定本次查询实际读取的分支、关联版本和检查范围。 */
record QueryBindings(
        List<String> datasets, List<QualityLookup.Target> targets, String fingerprint) {
    static QueryBindings of(
            Map<String, Dataset> datasets,
            List<Branch> branches,
            SemanticModel model,
            ResolvedTime time,
            String fingerprint) {
        var datasetsForResult = new java.util.LinkedHashSet<>(datasets.keySet());
        List<QualityLookup.Target> targets = new ArrayList<>();
        for (Dataset ds : datasets.values()) {
            List<Branch> used =
                    branches.stream().filter(b -> b.dataset().key().equals(ds.key())).toList();
            boolean primary =
                    !used.isEmpty()
                            && used.stream().allMatch(b -> b.timeField().equals(ds.timeField()));
            var bindings =
                    ds.joins().stream()
                            .map(Dataset.Join::binding)
                            .filter(java.util.Objects::nonNull)
                            .toList();
            if (!bindings.isEmpty()) {
                fingerprint = Hashing.shortSha256(fingerprint + "|" + bindings);
                for (var binding : bindings) {
                    var target = model.dataset(binding.targetDataset()).orElseThrow();
                    datasetsForResult.add(target.key());
                    targets.add(
                            new QualityLookup.Target(
                                    target.key(),
                                    target.dataSource(),
                                    binding.targetBinding(),
                                    false,
                                    time.timezone(),
                                    used.stream().map(Branch::period).distinct().toList()));
                }
            }
            targets.add(
                    new QualityLookup.Target(
                            ds.key(),
                            ds.dataSource(),
                            bindings.isEmpty()
                                    ? QualityLookup.binding(ds)
                                    : bindings.getFirst().sourceBinding(),
                            primary,
                            time.timezone(),
                            used.stream().map(Branch::period).distinct().toList()));
        }
        return new QueryBindings(List.copyOf(datasetsForResult), List.copyOf(targets), fingerprint);
    }

    /** 脱敏列不附带名称，否则名称会暴露原值。 */
    static Map<String, Map<String, String>> labels(List<BoundDim> dims, Set<String> masked) {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        for (BoundDim d : dims) {
            Map<String, String> labels = d.dim().labels();
            if (!labels.isEmpty() && !masked.contains(d.column())) {
                out.put(d.column(), labels);
            }
        }
        return out;
    }
}
