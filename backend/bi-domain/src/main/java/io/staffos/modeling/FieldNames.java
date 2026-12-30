package io.staffos.modeling;

import io.staffos.datasource.TableMeta;
import io.staffos.language.Vocabulary;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 从表注释和列注释推导业务名称：表记录的是什么、外键代表什么角色、字段在口语中怎么说。 */
final class FieldNames {

    private static final Vocabulary TERMS = Vocabulary.of("modeling");
    private static final Pattern STORAGE =
            Pattern.compile(
                    TERMS.rx("storage.prefix")
                            + "?"
                            + TERMS.rx("storage.kind")
                            + "?"
                            + TERMS.rx("storage.suffix")
                            + "?$");
    private static final Pattern MASTER = TERMS.pattern("table.master");
    private static final Pattern SUMMARY = TERMS.pattern("table.summary");
    private static final Pattern KEY_SUFFIX =
            Pattern.compile(
                    TERMS.rx("key.possessive")
                            + "?"
                            + TERMS.rx("key.unique")
                            + "?"
                            + TERMS.rx("key.suffix")
                            + "$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern OWNER = Pattern.compile("^" + TERMS.rx("field.ownership"));
    private static final Pattern NAME = Pattern.compile(TERMS.rx("field.name") + "$");
    private static final Pattern HEAD = Pattern.compile(TERMS.rx("noun.head") + "$");

    private FieldNames() {}

    /** 表记录的业务对象，例如「充电订单表」为「充电订单」。没有中文注释时为空。 */
    static String noun(@Nullable String remarks) {
        if (remarks == null) {
            return "";
        }
        String text = remarks.strip().split("[\\s（(，,。；;：:]")[0];
        String noun = STORAGE.matcher(text).replaceFirst("");
        return noun.matches("[\\p{IsHan}A-Za-z0-9]{2,12}") && noun.matches(".*\\p{IsHan}.*")
                ? noun
                : "";
    }

    /** 基础资料一行是一个对象，不能当作业务发生次数来计数。 */
    static boolean master(@Nullable String remarks) {
        return remarks != null && MASTER.matcher(remarks).find();
    }

    /** 汇总表一行是一组记录的合计，行数和行均值都没有业务含义。 */
    static boolean summary(@Nullable String remarks) {
        return remarks != null && SUMMARY.matcher(remarks).find();
    }

    /** 「订单」对应「充电订单」：四字以上的名称常被省略限定词。 */
    static @Nullable String head(String noun) {
        var head = HEAD.matcher(noun);
        return head.find() && head.start() >= 2 ? head.group() : null;
    }

    /** 去掉「ID」「编号」一类后缀，得到键指向的对象。 */
    static String entity(String keyName) {
        return KEY_SUFFIX.matcher(keyName.strip()).replaceFirst("").strip();
    }

    /** 外键的业务角色：「始发站ID」指向「站点」时为「始发」。同名或没有注释时为空。 */
    static String role(String baseKey, String lookupKey, String noun) {
        String from = entity(baseKey);
        String to = entity(lookupKey);
        if (!from.matches(".*\\p{IsHan}.*") || from.equals(to) || from.equals(noun)) {
            return "";
        }
        for (String tail : List.of(noun, to)) {
            for (int cut = 0; cut < tail.length(); cut++) {
                String word = tail.substring(cut);
                if (from.length() > word.length() && from.endsWith(word)) {
                    return from.substring(0, from.length() - word.length());
                }
            }
        }
        return from;
    }

    /** 维表字段在事实表里的名称。 */
    static String qualified(String name, String noun, String role) {
        String own = OWNER.matcher(name).replaceFirst("");
        if (!role.isEmpty()) {
            return role + (TERMS.is("key.bare", own) ? noun : "") + own;
        }
        return TERMS.is("key.bare", name) ? noun + name : name;
    }

    /** 口语中的其他说法：「所在城市」常说「城市」，「供应商名称」常说「供应商」。 */
    static List<String> synonyms(String name) {
        Set<String> out = new LinkedHashSet<>();
        String own = OWNER.matcher(name).replaceFirst("");
        if (own.length() >= 2 && !own.equals(name)) {
            out.add(own);
        }
        String object = NAME.matcher(own).replaceFirst("");
        if (object.length() >= 2 && !object.equals(own)) {
            out.add(object);
        }
        return List.copyOf(out);
    }

    static String remarks(TableMeta table, String column) {
        return table.columns().stream()
                .filter(c -> c.name().equalsIgnoreCase(column))
                .map(c -> ColumnComment.of(c.remarks()).name())
                .findFirst()
                .orElse("");
    }
}
