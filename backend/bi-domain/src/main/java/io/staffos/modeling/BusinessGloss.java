package io.staffos.modeling;

import io.staffos.datasource.TableMeta;
import io.staffos.language.Vocabulary;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 只识别结构完整的别名声明或双语标签。保留原注释用于密级、量纲和可加性检查。 */
record BusinessGloss(String primary, List<String> aliases) {
    private static final Pattern DECLARATION =
            Pattern.compile(
                    "(?iu)^(.{2,56}?)[;；|｜]\\s*"
                            + Vocabulary.of("gloss").rx("declaration")
                            + "\\s*[:：=]\\s*(.{2,110})$");
    private static final Pattern PAIR =
            Pattern.compile("^(.{2,48}?)\\s*(?:[（(](.{2,48})[）)]|[/|｜]\\s*(.{2,48}))$");
    private static final Pattern UNIT = Pattern.compile("\\s*[（(\\[【][^()（）\\[\\]【】]+[)）\\]】]$");

    BusinessGloss {
        aliases = List.copyOf(aliases);
    }

    static BusinessGloss read(@Nullable String raw) {
        String text = raw == null ? "" : raw.strip();
        var unchanged = new BusinessGloss(text, List.of());
        if (text.length() > 168
                || text.chars().anyMatch(Character::isISOControl)
                || FieldInference.fileSensitivity(text) >= 2) {
            return unchanged;
        }
        var labels = new LinkedHashSet<String>();
        var declared = DECLARATION.matcher(text);
        String main = text;
        if (declared.matches()) {
            main = declared.group(1).strip();
            for (String item : declared.group(2).split("[,，、|｜]", -1)) {
                String label = item.strip();
                if (!AliasPolicy.safe(label) || labels.size() >= 5) {
                    return unchanged;
                }
                labels.add(label);
            }
        }
        var note = ColumnComment.of(main);
        if (!note.codes().isEmpty()) {
            return unchanged;
        }
        String stem = note.unit().isBlank() ? main : UNIT.matcher(main).replaceFirst("").strip();
        var pair = PAIR.matcher(stem);
        if (pair.matches()) {
            String other = pair.group(2) == null ? pair.group(3) : pair.group(2);
            if (!AliasPolicy.translation(pair.group(1), other)) {
                return unchanged;
            }
            labels.add(other);
            main = pair.group(1) + main.substring(stem.length());
            stem = pair.group(1);
        }
        if (labels.isEmpty() || !AliasPolicy.label(stem) || !UnitClaims.agree(note.unit(), text)) {
            return unchanged;
        }
        return new BusinessGloss(main, List.copyOf(labels));
    }

    static TableMeta labeled(TableMeta table) {
        var columns = new ArrayList<TableMeta.Column>();
        for (var c : table.columns()) {
            var gloss = read(c.remarks());
            columns.add(
                    gloss.aliases().isEmpty()
                            ? c
                            : new TableMeta.Column(
                                    c.name(),
                                    c.dataType(),
                                    c.nullable(),
                                    c.primaryKey(),
                                    gloss.primary()));
        }
        return new TableMeta(table.schema(), table.name(), table.type(), table.remarks(), columns);
    }

    static List<String> words(String column, String title, boolean measure) {
        return FieldPhrases.suggest(column, title, measure);
    }
}
