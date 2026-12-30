package io.staffos.modeling;

import io.staffos.language.Vocabulary;
import io.staffos.modeling.DatasetSpec.ValueSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 状态码的取值和口语说法。文本取值不在建模时采集，提问时由问数按用户权限查找。 */
final class ValueAliases {
    private static final Vocabulary LEXICON = Vocabulary.of("naming");

    private ValueAliases() {}

    /** 状态码的取值：保存原码，名称与口语说法作为别名。 */
    static List<ValueSpec> coded(String name, List<ColumnComment.Code> codes) {
        Map<String, Set<String>> aliases = new LinkedHashMap<>();
        String flag = name.startsWith("是否") ? name.substring(2).strip() : "";
        for (var code : codes) {
            Set<String> words = new LinkedHashSet<>();
            if (!flag.isEmpty() && code.label().matches(LEXICON.alternatives("value.binary"))) {
                boolean yes = code.label().matches("[是有Y]");
                words.addAll(
                        yes
                                ? List.of(flag, "已" + flag)
                                : List.of("未" + flag, "没" + flag, "没有" + flag));
            } else {
                words.add(code.label());
            }
            aliases.put(code.value(), words);
        }
        List<ValueSpec> out = new ArrayList<>();
        for (var code : codes) {
            String label =
                    flag.isEmpty() || !code.label().matches(LEXICON.alternatives("value.binary"))
                            ? code.label()
                            : aliases.get(code.value()).iterator().next();
            out.add(new ValueSpec(code.value(), List.copyOf(aliases.get(code.value())), label));
        }
        return out;
    }
}
