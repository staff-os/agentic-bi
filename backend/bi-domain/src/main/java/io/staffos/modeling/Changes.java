package io.staffos.modeling;

import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.JoinSpec;
import io.staffos.modeling.DatasetSpec.MetricSpec;
import io.staffos.semantic.model.TableFamily;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** What a draft changes compared with the published version, in words for the publish dialog. */
final class Changes {
    private static final String[] SENSITIVITY = {"公开", "内部", "敏感", "机密"};

    private Changes() {}

    static List<String> between(@Nullable DatasetSpec before, DatasetSpec after) {
        List<String> out = new ArrayList<>();
        if (before == null) {
            out.add("首次发布：" + visible(after) + " 个字段、" + after.metrics().size() + " 个指标");
            return out;
        }
        if (!before.name().equals(after.name())) {
            out.add("~ 名称：" + before.name() + " → " + after.name());
        }
        if (!Objects.equals(before.timeField(), after.timeField())) {
            out.add("~ 主时间字段：" + before.timeField() + " → " + after.timeField());
        }
        if (!new TableFamily(before.segments(), List.of())
                .equals(new TableFamily(after.segments(), List.of()))) {
            out.add(
                    after.segments().isEmpty()
                            ? "- 按日期切换底表，改为只读取 " + after.base().table()
                            : (before.segments().isEmpty() ? "+" : "~")
                                    + " 按日期切换底表："
                                    + TableFamily.describe(
                                            new TableFamily(after.segments(), List.of())
                                                    .segments()));
        }
        for (JoinSpec j : after.joins()) {
            Optional<JoinSpec> old =
                    before.joins().stream().filter(x -> x.alias().equals(j.alias())).findFirst();
            if (old.isEmpty()) {
                out.add("+ 关联表 " + j.table());
            } else if (!old.get().equals(j)) {
                out.add("~ 关联表 " + j.table() + " 的关联方式或关联键");
            }
        }
        for (JoinSpec j : before.joins()) {
            if (after.joins().stream().noneMatch(x -> x.alias().equals(j.alias()))) {
                out.add("- 关联表 " + j.table());
            }
        }
        fields(before, after, out);
        metrics(before, after, out);
        if (!before.dimensions().equals(after.dimensions())) {
            out.add("~ 维度定义（名称、同义词、取值或层级）");
        }
        if (out.isEmpty()) {
            out.add("与已发布版本相同");
        }
        return out;
    }

    private static void fields(DatasetSpec before, DatasetSpec after, List<String> out) {
        for (FieldSpec f : after.fields()) {
            Optional<FieldSpec> old = before.field(f.key());
            if (old.isEmpty()) {
                if (!f.hidden()) {
                    out.add("+ 字段 " + f.name());
                }
                continue;
            }
            FieldSpec o = old.get();
            if (o.hidden() != f.hidden()) {
                out.add((f.hidden() ? "- 隐藏字段 " : "+ 显示字段 ") + f.name());
            }
            if (!o.name().equals(f.name())) {
                out.add("~ 字段 " + f.key() + " 显示名：" + o.name() + " → " + f.name());
            }
            if (o.role() != f.role()) {
                out.add("~ 字段 " + f.name() + " 角色：" + o.role() + " → " + f.role());
            }
            if (o.sensitivity() != f.sensitivity()) {
                out.add(
                        "~ 字段 "
                                + f.name()
                                + " 敏感级别："
                                + SENSITIVITY[clamp(o.sensitivity())]
                                + " → "
                                + SENSITIVITY[clamp(f.sensitivity())]);
            }
        }
        for (FieldSpec f : before.fields()) {
            if (after.field(f.key()).isEmpty() && !f.hidden()) {
                out.add("- 字段 " + f.name());
            }
        }
    }

    private static void metrics(DatasetSpec before, DatasetSpec after, List<String> out) {
        for (MetricSpec m : after.metrics()) {
            Optional<MetricSpec> old = before.metric(m.key());
            if (old.isEmpty()) {
                out.add("+ 指标 " + m.name());
            } else if (!old.get().equals(m)) {
                out.add("~ 指标 " + m.name() + " 的名称、同义词或展示设置");
            }
        }
        for (MetricSpec m : before.metrics()) {
            if (after.metric(m.key()).isEmpty()) {
                out.add("- 指标 " + m.name());
            }
        }
    }

    private static long visible(DatasetSpec spec) {
        return spec.fields().stream().filter(f -> !f.hidden()).count();
    }

    private static int clamp(int s) {
        return Math.max(0, Math.min(3, s));
    }
}
