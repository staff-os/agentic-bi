package io.staffos.modeling;

import io.staffos.datasource.TableMeta;
import io.staffos.language.Vocabulary;
import io.staffos.modeling.DatasetSpec.ValueSpec;
import java.util.List;
import java.util.Locale;

/** 等价比较只使用结构与角色。展示文案、模型给出的词义和别名均不参与判定。 */
record EntityIdentity(
        String schema,
        Evidence source,
        String column,
        String type,
        String name,
        List<ValueSpec> values) {
    private static final Vocabulary TERMS = Vocabulary.of("modeling");

    enum Basis {
        CODEBOOK("业务属性、类型与完整码表一致"),
        IDENTIFIER("明确的业务标识、字段键、类型和来源说明一致"),
        COMPANION("业务对象编号、名称字段、原始类型和说明一致"),
        FOREIGN("同一维表、完整键组、关联角色和同一属性");

        private final String reason;

        Basis(String reason) {
            this.reason = reason;
        }
    }

    record Evidence(Basis basis, String target, List<Binding> keys) {
        Evidence {
            keys = List.copyOf(keys);
        }
    }

    record Role(String stem, String description) {}

    record Binding(Role role, String destination, String type) {}

    EntityIdentity {
        // 码表的声明次序无关；编码、业务含义和成员别名仍需逐项相等。
        values = values.stream().sorted(java.util.Comparator.comparing(ValueSpec::value)).toList();
    }

    String reason() {
        return source.basis().reason;
    }

    static boolean directional(String name) {
        return IdentifierWords.of(name).any(TERMS, "role.directional");
    }

    /** 只去掉末尾的技术键词素，保留角色和业务主体。 */
    static String stem(String name) {
        var words = IdentifierWords.of(name);
        var parts = words.tokens();
        if (parts.size() > 1 && TERMS.is("key.reference", words.last())) {
            return String.join("_", parts.subList(0, parts.size() - 1));
        }
        return words.key();
    }

    static Role role(TableMeta.Column column) {
        String name = column.name().toLowerCase(Locale.ROOT);
        String declared = ColumnComment.of(column.remarks()).name();
        // 复合限定词也可能代表角色。说明相同不能抹掉来源表中不同的限定前缀。
        if (directional(column.name()) || stem(column.name()).contains("_")) {
            return new Role(stem(column.name()), declared);
        }
        // 同一声明外键的角色名完整时允许不同来源列名，通用“编号”仍保留来源标识。
        if (declared.length() >= 2
                && !declared.equalsIgnoreCase(name)
                && !TERMS.is("role.unspecified", declared)
                && !TERMS.is("entity.generic", declared)) {
            return new Role("", declared);
        }
        return new Role(stem(column.name()), declared);
    }
}
