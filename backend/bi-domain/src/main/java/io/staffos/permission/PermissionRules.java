package io.staffos.permission;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.mask.MaskPattern;
import io.staffos.query.acl.DatasetPolicy;
import io.staffos.query.acl.DatasetPolicy.ColumnMask;
import io.staffos.query.acl.DatasetPolicy.RowCondition;
import io.staffos.query.acl.DatasetPolicy.RowRule;
import io.staffos.query.acl.DatasetPolicy.Targets;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dataset.DatasetField;
import io.staffos.semantic.model.Enums.SemanticType;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Checks of what an administrator submits, with the limits of the design. */
final class PermissionRules {
    static final int MAX_EXTERNAL = 50;
    static final int MAX_EXTERNAL_NAME = 256;
    static final int MAX_GROUPS = 200;
    static final int MAX_MEMBERS = 1000;
    static final int MAX_RULES = 50;
    static final int MAX_CONDITIONS = 10;
    static final int MAX_VALUES = 500;
    static final int MAX_NAME = 64;
    static final int MAX_DESCRIPTION = 200;
    static final int MAX_VALUE = 128;
    static final int MAX_ATTRIBUTES = 20;
    static final int MAX_DAYS = 365;
    private static final Pattern ATTRIBUTE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,31}");

    private PermissionRules() {}

    static BiException invalid(String field, String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }

    static String name(@Nullable String name, String field, String what) {
        String n = name == null ? "" : name.strip();
        if (n.isEmpty()) {
            throw invalid(field, "请填写" + what);
        }
        if (n.length() > MAX_NAME) {
            throw invalid(field, what + "不能超过 " + MAX_NAME + " 个字符");
        }
        return n;
    }

    static @Nullable Integer clearance(@Nullable Integer c, String field) {
        if (c != null && (c < 0 || c > PermissionDirectory.MAX_CLEARANCE)) {
            throw invalid(field, "密级只能是 0 到 " + PermissionDirectory.MAX_CLEARANCE);
        }
        return c;
    }

    static String attribute(@Nullable String name, String field) {
        String n = name == null ? "" : name.strip();
        if (!ATTRIBUTE.matcher(n).matches()) {
            throw invalid(field, "属性名只能用字母、数字和下划线，以字母或下划线开头，最多 32 个字符：" + n);
        }
        return n;
    }

    static List<String> values(@Nullable List<String> values, String field) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String v : values == null ? List.<String>of() : values) {
            String s = v == null ? "" : v.strip();
            if (s.isEmpty()) {
                continue;
            }
            if (s.length() > MAX_VALUE) {
                throw invalid(field, "取值不能超过 " + MAX_VALUE + " 个字符");
            }
            if (seen.add(s)) {
                out.add(s);
            }
        }
        if (out.size() > MAX_VALUES) {
            throw invalid(field, "取值最多 " + MAX_VALUES + " 个");
        }
        return out;
    }

    /** Granted attributes: valid names, non-empty value lists; attributes without values dropped. */
    static Map<String, List<String>> attrs(
            @Nullable Map<String, List<String>> attrs, String field) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (attrs == null) {
            return out;
        }
        for (Map.Entry<String, List<String>> e : attrs.entrySet()) {
            String name = attribute(e.getKey(), field);
            List<String> vs = values(e.getValue(), field + "." + name);
            if (!vs.isEmpty()) {
                out.put(name, vs);
            }
        }
        if (out.size() > MAX_ATTRIBUTES) {
            throw invalid(field, "最多授予 " + MAX_ATTRIBUTES + " 个属性");
        }
        return out;
    }

    /** 对应的企业用户组名称，须与身份系统给出的完全一致。 */
    static List<String> external(List<String> names) {
        Set<String> out = new LinkedHashSet<>();
        for (String n : names) {
            String s = n == null ? "" : n.strip();
            if (s.length() > MAX_EXTERNAL_NAME) {
                throw invalid("externalGroups", "企业用户组名称不能超过 " + MAX_EXTERNAL_NAME + " 个字符");
            }
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        if (out.size() > MAX_EXTERNAL) {
            throw invalid("externalGroups", "每个用户组最多对应 " + MAX_EXTERNAL + " 个企业用户组");
        }
        return List.copyOf(out);
    }

    /** Members or targeted users must be known users. */
    static List<String> users(
            @Nullable List<String> ids, Set<String> known, String field, int max) {
        List<String> out = new ArrayList<>(new LinkedHashSet<>(ids == null ? List.of() : ids));
        if (out.size() > max) {
            throw invalid(field, "最多 " + max + " 人");
        }
        List<String> unknown = out.stream().filter(u -> !known.contains(u)).toList();
        if (!unknown.isEmpty()) {
            throw invalid(field, "这些用户不存在或从未登录过：" + String.join("、", unknown));
        }
        return out;
    }

    static List<String> groups(@Nullable List<String> ids, Set<String> known, String field) {
        List<String> out = new ArrayList<>(new LinkedHashSet<>(ids == null ? List.of() : ids));
        List<String> unknown = out.stream().filter(g -> !known.contains(g)).toList();
        if (!unknown.isEmpty()) {
            throw invalid(field, "用户组不存在：" + String.join("、", unknown));
        }
        return out;
    }

    private static @Nullable Integer exportLevel(@Nullable Integer level) {
        if (level != null && (level < 0 || level > PermissionDirectory.MAX_CLEARANCE)) {
            throw invalid("exportLevel", "可导出密级只能是 0 到 " + PermissionDirectory.MAX_CLEARANCE);
        }
        return level;
    }

    static Targets targets(
            @Nullable Targets t, Set<String> users, Set<String> groups, String field) {
        if (t == null) {
            return Targets.NOBODY;
        }
        return new Targets(
                t.everyone(),
                users(t.users(), users, field + ".users", MAX_MEMBERS),
                groups(t.groups(), groups, field + ".groups"));
    }

    /**
     * Fields a row condition may use: dimensions and identifiers on a column, not measures, time or
     * calculated fields (row rules are pushed down to the physical table).
     */
    static boolean filterable(DatasetField f) {
        return !f.calculated()
                && (f.semanticType() == SemanticType.DIMENSION
                        || f.semanticType() == SemanticType.IDENTIFIER);
    }

    /**
     * The policy to store: checked against the dataset, the known users and groups, with rule ids
     * assigned and values cleaned.
     */
    static DatasetPolicy policy(
            @Nullable DatasetPolicy in, Dataset ds, Set<String> users, Set<String> groups) {
        if (in == null) {
            throw invalid("policy", "缺少权限设置");
        }
        if (in.rules().size() > MAX_RULES) {
            throw invalid("rules", "每个数据集最多 " + MAX_RULES + " 条规则");
        }
        List<RowRule> rules = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        int next = 1;
        for (int i = 0; i < in.rules().size(); i++) {
            RowRule r = in.rules().get(i);
            String field = "rules[" + i + "]";
            String name = name(r.name(), field + ".name", "规则名称");
            Targets t = targets(r.targets(), users, groups, field + ".targets");
            if (t.none()) {
                throw invalid(field + ".targets", "规则「" + name + "」没有适用对象");
            }
            if (r.conditions().isEmpty()) {
                throw invalid(field + ".conditions", "规则「" + name + "」至少要有一个条件");
            }
            if (r.conditions().size() > MAX_CONDITIONS) {
                throw invalid(field + ".conditions", "每条规则最多 " + MAX_CONDITIONS + " 个条件");
            }
            List<RowCondition> conditions = new ArrayList<>();
            for (int j = 0; j < r.conditions().size(); j++) {
                conditions.add(
                        condition(
                                r.conditions().get(j), ds, name, field + ".conditions[" + j + "]"));
            }
            String id = r.id().strip();
            while (id.isEmpty() || !ids.add(id)) {
                id = "r" + next++;
            }
            rules.add(new RowRule(id, name, t, conditions, r.mode()));
        }
        List<ColumnMask> columns = new ArrayList<>();
        Set<String> masked = new HashSet<>();
        for (ColumnMask c : in.columns()) {
            DatasetField f = field(ds, c.field(), "columns");
            if (!PermissionEngine.maskable(f)) {
                throw invalid("columns", "字段「" + label(f) + "」不是文本类维度或标识，只能禁止查看");
            }
            if (f.sensitivity() == 0) {
                throw invalid("columns", "字段「" + label(f) + "」密级为 0，所有人都能看到，无需脱敏");
            }
            MaskPattern mask = c.mask();
            if (mask == null) {
                throw invalid("columns", "字段「" + label(f) + "」缺少脱敏方式");
            }
            if (masked.add(f.key())) {
                columns.add(new ColumnMask(f.key(), mask));
            }
        }
        return new DatasetPolicy(
                in.rowsEnabled(),
                in.unmatched(),
                targets(in.exempt(), users, groups, "exempt"),
                rules,
                columns,
                exportLevel(in.exportLevel()));
    }

    private static RowCondition condition(
            @Nullable RowCondition c, Dataset ds, String rule, String field) {
        if (c == null) {
            throw invalid(field, "规则「" + rule + "」有空条件");
        }
        DatasetField f = field(ds, c.field(), field + ".field");
        if (f.calculated()) {
            throw invalid(field + ".field", "字段「" + label(f) + "」是计算字段，不能用作行权限条件");
        }
        if (!filterable(f)) {
            throw invalid(field + ".field", "字段「" + label(f) + "」是度量或时间，不能用作行权限条件");
        }
        String attr = c.attribute();
        List<String> vs = c.values();
        if ((attr == null) == (vs == null)) {
            throw invalid(field, "规则「" + rule + "」的条件要么填固定值，要么选用户属性");
        }
        if (attr != null) {
            return new RowCondition(
                    f.key(), null, attribute(attr, field + ".attribute"), c.excludes());
        }
        List<String> values = values(vs, field + ".values");
        if (values.isEmpty()) {
            throw invalid(field + ".values", "规则「" + rule + "」的条件「" + label(f) + "」没有取值");
        }
        return new RowCondition(f.key(), values, null, c.excludes());
    }

    private static DatasetField field(Dataset ds, @Nullable String key, String field) {
        return ds.field(key == null ? "" : key)
                .orElseThrow(() -> invalid(field, "数据集中没有字段 " + key));
    }

    static String label(DatasetField f) {
        return f.description().isBlank() ? f.key() : f.description();
    }
}
