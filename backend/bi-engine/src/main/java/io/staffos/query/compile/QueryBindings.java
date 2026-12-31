package io.staffos.query.compile;

import io.staffos.common.Hashing;
import io.staffos.query.compile.ConversionCompiler.CompiledConversion;
import io.staffos.query.compile.SemanticCompiler.BoundDim;
import io.staffos.query.compile.SemanticCompiler.Branch;
import io.staffos.query.result.QualityLookup;
import io.staffos.query.time.ResolvedTime;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/** 固定本次查询实际读取的分支、关联版本和检查范围。 */
record QueryBindings(
        List<String> datasets, List<QualityLookup.Target> targets, String fingerprint) {
    static QueryBindings of(
            Map<String, Dataset> datasets,
            List<Branch> branches,
            @Nullable CompiledConversion conv,
            SemanticModel model,
            ResolvedTime time,
            String fingerprint) {
        if (conv != null) {
            return ofConversion(conv, model, time, fingerprint);
        }
        Collector collector = new Collector(model, time.timezone(), datasets.keySet(), fingerprint);
        for (Dataset ds : datasets.values()) {
            List<Branch> used =
                    branches.stream().filter(b -> b.dataset().key().equals(ds.key())).toList();
            boolean primary =
                    !used.isEmpty()
                            && used.stream().allMatch(b -> b.timeField().equals(ds.timeField()));
            collector.add(ds, primary, used.stream().map(Branch::period).distinct().toList());
        }
        return collector.build();
    }

    private static QueryBindings ofConversion(
            CompiledConversion conv, SemanticModel model, ResolvedTime time, String fingerprint) {
        Dataset baseDs = model.dataset(conv.base().dataset()).orElseThrow();
        Dataset convDs = model.dataset(conv.conversion().dataset()).orElseThrow();
        Collector collector =
                new Collector(
                        model, time.timezone(), List.of(baseDs.key(), convDs.key()), fingerprint);
        if (baseDs.key().equals(convDs.key())) {
            boolean primary =
                    conv.base().timeField().equals(baseDs.timeField())
                            && conv.conversion().timeField().equals(baseDs.timeField());
            List<ResolvedTime.Period> periods =
                    Stream.of(conv.base().period(), conv.conversion().period()).distinct().toList();
            collector.add(baseDs, primary, periods);
        } else {
            collector.add(
                    baseDs,
                    conv.base().timeField().equals(baseDs.timeField()),
                    List.of(conv.base().period()));
            collector.add(
                    convDs,
                    conv.conversion().timeField().equals(convDs.timeField()),
                    List.of(conv.conversion().period()));
        }
        return collector.build();
    }

    private static final class Collector {
        private final SemanticModel model;
        private final String zone;
        private final Set<String> datasets;
        private final List<QualityLookup.Target> targets = new ArrayList<>();
        private String fingerprint;

        private Collector(
                SemanticModel model,
                String zone,
                java.util.Collection<String> initialDatasets,
                String fingerprint) {
            this.model = model;
            this.zone = zone;
            this.datasets = new LinkedHashSet<>(initialDatasets);
            this.fingerprint = fingerprint;
        }

        private void add(Dataset ds, boolean primary, List<ResolvedTime.Period> periods) {
            var bindings =
                    ds.joins().stream()
                            .map(Dataset.Join::binding)
                            .filter(java.util.Objects::nonNull)
                            .toList();
            if (!bindings.isEmpty()) {
                fingerprint = Hashing.shortSha256(fingerprint + "|" + bindings);
                for (var binding : bindings) {
                    var target = model.dataset(binding.targetDataset()).orElseThrow();
                    datasets.add(target.key());
                    targets.add(
                            new QualityLookup.Target(
                                    target.key(),
                                    target.dataSource(),
                                    binding.targetBinding(),
                                    false,
                                    zone,
                                    periods));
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
                            zone,
                            periods));
        }

        private QueryBindings build() {
            return new QueryBindings(List.copyOf(datasets), List.copyOf(targets), fingerprint);
        }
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
