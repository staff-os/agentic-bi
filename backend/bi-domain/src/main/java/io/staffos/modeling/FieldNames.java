package io.staffos.modeling;

import io.staffos.datasource.TableMeta;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 从表注释和列注释推导业务名称：表记录的是什么、外键代表什么角色、字段在口语中怎么说。 */
final class FieldNames {
    /** 表注释里说明存储形式、与业务对象无关的词尾。 */
    private static final Pattern STORAGE =
            Pattern.compile(
                    "(?:基础|基本|主)?(?:信息|资料|档案|明细|流水|登记|数据|主数据|字典|台账|列表|清单|维度|维|主|事实)?(?:表|记录)?$");

    private static final Pattern MASTER =
            Pattern.compile("信息|资料|档案|主数据|字典|维表|维度|主表|配置|参数|名录|目录|关系|映射|日历");

    private static final Pattern SUMMARY = Pattern.compile("日报|周报|月报|日汇总|月汇总|汇总|统计|快照|日结|月结");

    private static final Pattern KEY_SUFFIX =
            Pattern.compile("(?:的)?(?:唯一)?(?:ID|标识|编号|编码|代码|主键|外键|号)$", Pattern.CASE_INSENSITIVE);

    /** 单独出现时说不清属于哪个对象的列名。 */
    private static final Set<String> BARE =
            Set.of("名称", "编码", "编号", "代码", "类型", "类别", "分类", "状态", "级别", "等级", "简称", "全称", "姓名");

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
        return noun.length() >= 4
                        && noun.matches(".*(?:订单|工单|运单|合同|发票|单据|账单|保单|处方|病历|挂号|记录|凭证|任务|计划)$")
                ? noun.substring(noun.length() - 2)
                : null;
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
        String own = name.replaceFirst("^所[在属]", "");
        if (!role.isEmpty()) {
            return role + (BARE.contains(own) ? noun : "") + own;
        }
        return BARE.contains(name) ? noun + name : name;
    }

    /** 口语中的其他说法：「所在城市」常说「城市」，「供应商名称」常说「供应商」。 */
    static List<String> synonyms(String name) {
        Set<String> out = new LinkedHashSet<>();
        String own = name.replaceFirst("^所[在属]", "");
        if (own.length() >= 2 && !own.equals(name)) {
            out.add(own);
        }
        String object = own.replaceFirst("(?:名称|全称|姓名|名)$", "");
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
