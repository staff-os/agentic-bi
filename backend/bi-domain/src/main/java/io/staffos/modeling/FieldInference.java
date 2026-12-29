package io.staffos.modeling;

import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec.DimensionSpec;
import io.staffos.modeling.DatasetSpec.FieldSpec;
import io.staffos.modeling.DatasetSpec.KeyPair;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Enums.DimensionType;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * First guesses for a table's fields: role, display name, sensitivity and the semantic dimension a
 * field should bind to, plus join keys between two tables. Everything it suggests can be changed in
 * the editor; it only saves typing and catches personal data early.
 */
public final class FieldInference {
    /** Identifiers the compiler can use without quoting. */
    static final Pattern SAFE_TABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,127}");

    static final Pattern SAFE_COLUMN = Pattern.compile("[a-z_][a-z0-9_]{0,62}");
    private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]{0,62}");
    private static final List<String> SECRET_HINTS =
            List.of(
                    "phone",
                    "mobile",
                    "tel",
                    "email",
                    "id_card",
                    "idcard",
                    "identity",
                    "address",
                    "passport",
                    "bank",
                    "card_no",
                    "cardno");
    private static final List<String> PERSONAL_HINTS =
            List.of("real_name", "user_name", "nickname");
    private static final List<String> INTERNAL_HINTS =
            List.of("amount", "price", "cost", "revenue", "gmv", "income", "profit");
    private static final List<String> CODE_SUFFIXES = List.of("_id", "_code", "_key", "_no");
    private static final List<String> CATEGORY_HINTS =
            List.of("year", "month", "level", "status", "type");
    private static final List<String> TIME_NAMES =
            List.of("dt", "ds", "date", "stat_date", "biz_date");
    private static final List<String> TABLE_PREFIXES =
            List.of("dim", "dwd", "dws", "ads", "ods", "fct", "fact", "tbl", "t");

    /** Keywords of SQL Server that cannot be used as a name without quotes. */
    private static final Set<String> SQLSERVER_RESERVED =
            Set.of(
                    """
                    add all alter and any as asc authorization backup begin between break browse
                    bulk by cascade case check checkpoint close clustered coalesce collate column
                    commit compute constraint contains containstable continue convert create cross
                    current current_date current_time current_timestamp current_user cursor
                    database dbcc deallocate declare default delete deny desc disk distinct
                    distributed double drop dump else end errlvl escape except exec execute exists
                    exit external fetch file fillfactor for foreign freetext freetexttable from
                    full function goto grant group having holdlock identity identity_insert
                    identitycol if in index inner insert intersect into is join key kill left like
                    lineno load merge national nocheck nonclustered not null nullif of off offsets
                    on open opendatasource openquery openrowset openxml option or order outer over
                    percent pivot plan precision primary print proc procedure public raiserror
                    read readtext reconfigure references replication restore restrict return
                    revert revoke right rollback rowcount rowguidcol rule save schema
                    securityaudit select semantickeyphrasetable semanticsimilaritydetailstable
                    semanticsimilaritytable session_user set setuser shutdown some statistics
                    system_user table tablesample textsize then to top tran transaction trigger
                    truncate try_convert tsequal union unique unpivot update updatetext use user
                    values varying view waitfor when where while with within writetext
                    """
                            .split("\\s+"));

    /** Words of Oracle that cannot be used as a name without quotes. */
    private static final Set<String> ORACLE_RESERVED =
            Set.of(
                    """
                    access add all alter and any as asc audit between by char check cluster column
                    column_value comment compress connect create current date decimal default delete
                    desc distinct drop else exclusive exists file float for from grant group having
                    identified immediate in increment index initial insert integer intersect into is
                    level like lock long maxextents minus mlslabel mode modify nested_table_id noaudit
                    nocompress not nowait null number of offline on online option or order pctfree
                    prior public raw rename resource revoke row rowid rownum rows select session set
                    share size smallint start successful synonym sysdate table then to trigger uid
                    union unique update user validate values varchar varchar2 view whenever where with
                    """
                            .split("\\s+"));

    private FieldInference() {}

    /**
     * Fields and new dimensions for one table.
     *
     * @param table the synced table
     * @param alias its alias in the dataset
     * @param joinKeys lower-case columns of this table used as join keys (become hidden identifiers)
     * @param taken field keys already used in the dataset
     * @param model the current semantic layer, for reusing dimensions
     * @param newDimensions dimensions the dataset already creates (keys must stay unique)
     * @param datasetKey used to make dimension keys unique
     */
    public static Result infer(
            TableMeta table,
            DataSourceType type,
            String alias,
            Set<String> joinKeys,
            Set<String> taken,
            SemanticModel model,
            List<DimensionSpec> newDimensions,
            String datasetKey) {
        return infer(table, type, alias, joinKeys, taken, model, newDimensions, datasetKey, null);
    }

    /**
     * 作为维表关联时的命名依据。
     *
     * @param noun 维表记录的对象，例如「供应商」
     * @param role 外键的业务角色，例如「始发」；只有一种角色时为空
     * @param shared 已发布模型中来自同一张表同一列的维度，按列名索引
     * @param foreign 来自其他表的维度，名称相同也不能复用
     */
    record Lookup(
            String noun, String role, java.util.Map<String, String> shared, Set<String> foreign) {}

    static Result infer(
            TableMeta table,
            DataSourceType type,
            String alias,
            Set<String> joinKeys,
            Set<String> taken,
            SemanticModel model,
            List<DimensionSpec> newDimensions,
            String datasetKey,
            @Nullable Lookup lookup) {
        List<FieldSpec> fields = new ArrayList<>();
        List<DimensionSpec> dims = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        Set<String> keys = new HashSet<>(taken);
        Set<String> dimKeys = new HashSet<>();
        newDimensions.forEach(d -> dimKeys.add(d.key()));
        for (TableMeta.Column c : table.columns()) {
            Optional<String> column = usableColumn(c.name(), type);
            if (column.isEmpty()) {
                skipped.add(c.name());
                continue;
            }
            String col = column.get();
            String key = fieldKey(col, alias, keys);
            keys.add(key);
            boolean file = type == DataSourceType.FILE;
            // 文件列名就是用户的表头，不拆解。
            ColumnComment note =
                    file ? new ColumnComment("", "", List.of()) : ColumnComment.of(c.remarks());
            String name = note.name().isEmpty() ? displayName(c.remarks(), col) : note.name();
            if (lookup != null) {
                name = FieldNames.qualified(name, lookup.noun(), lookup.role());
            }
            int sensitivity =
                    file
                            ? fileSensitivity(name)
                            : Math.max(sensitivity(col), personal(name) ? 3 : 0);
            boolean suspected = sensitivity >= 2;
            SemanticType role = role(c, col, joinKeys.contains(col), note, lookup != null);
            if (file) {
                role = fileRole(role, name);
            }
            if (suspected && role == SemanticType.DIMENSION) {
                // Personal data is never something to group by.
                role = SemanticType.IDENTIFIER;
            }
            String dimension = null;
            if (role == SemanticType.DIMENSION) {
                // 文件列名按位置生成，不能把不同文件同一列号视为同一个业务维度。
                Optional<Dimension> shared =
                        file
                                ? Optional.empty()
                                : sharedDimension(model, col, key, name, note, lookup);
                if (shared.isPresent()) {
                    dimension = shared.get().key();
                    String remarks = c.remarks();
                    if (remarks == null || remarks.isBlank()) {
                        // A bare column name says less than the shared dimension's business name.
                        name = shared.get().name();
                    }
                } else {
                    String dimKey =
                            uniqueDimensionKey(
                                    file ? datasetKey + "_" + key : key,
                                    datasetKey,
                                    model,
                                    dimKeys);
                    dimKeys.add(dimKey);
                    dims.add(
                            new DimensionSpec(
                                    dimKey,
                                    name,
                                    file ? List.of() : FieldNames.synonyms(name),
                                    DimensionType.NORMAL,
                                    null,
                                    ValueAliases.coded(name, note.codes())));
                    dimension = dimKey;
                }
            }
            fields.add(
                    new FieldSpec(
                            key,
                            alias,
                            col,
                            c.dataType(),
                            role,
                            name,
                            note.codes().isEmpty()
                                    ? ""
                                    : java.util.Objects.toString(c.remarks(), "").strip(),
                            sensitivity,
                            role == SemanticType.IDENTIFIER && !suspected,
                            dimension,
                            suspected,
                            null));
        }
        return new Result(fields, dims, skipped);
    }

    /**
     * Fields and dimensions inferred for a table.
     *
     * @param fields new fields
     * @param dimensions new dimensions they bind to
     * @param skipped columns whose names the compiler cannot use unquoted
     */
    public record Result(
            List<FieldSpec> fields, List<DimensionSpec> dimensions, List<String> skipped) {
        public Result {
            fields = List.copyOf(fields);
            dimensions = List.copyOf(dimensions);
            skipped = List.copyOf(skipped);
        }
    }

    /** The preferred main time field: a conventional name first, then the first time field. */
    public static @Nullable String timeField(List<FieldSpec> fields) {
        for (String n : TIME_NAMES) {
            for (FieldSpec f : fields) {
                if (f.role() == SemanticType.TIME && f.column().equals(n)) {
                    return f.key();
                }
            }
        }
        return fields.stream()
                .filter(f -> f.role() == SemanticType.TIME)
                .map(FieldSpec::key)
                .findFirst()
                .orElse(null);
    }

    /**
     * Join keys between a base and a lookup table: the lookup table's primary key columns that the
     * base table also has, else same-named code columns ({@code _id}, {@code _code}, ...).
     */
    public static List<KeyPair> suggestKeys(TableMeta base, TableMeta lookup) {
        Set<String> baseCols = new HashSet<>();
        base.columns().forEach(c -> baseCols.add(c.name().toLowerCase(Locale.ROOT)));
        List<KeyPair> pk = new ArrayList<>();
        boolean pkComplete = true;
        for (TableMeta.Column c : lookup.columns()) {
            if (!c.primaryKey()) {
                continue;
            }
            String col = c.name().toLowerCase(Locale.ROOT);
            if (baseCols.contains(col)) {
                pk.add(new KeyPair(col, col));
            } else {
                pkComplete = false;
            }
        }
        if (!pk.isEmpty() && pkComplete) {
            return pk;
        }
        List<KeyPair> out = new ArrayList<>();
        for (TableMeta.Column c : lookup.columns()) {
            String col = c.name().toLowerCase(Locale.ROOT);
            if (baseCols.contains(col) && CODE_SUFFIXES.stream().anyMatch(col::endsWith)) {
                out.add(new KeyPair(col, col));
            }
        }
        if (out.isEmpty()) {
            // Last resort: the first text column both tables share (e.g. channel = channel). The
            // join
            // check runs right after, so a poor guess shows up before anything is published.
            lookup.columns().stream()
                    .filter(c -> baseCols.contains(c.name().toLowerCase(Locale.ROOT)))
                    .filter(c -> isText(c.dataType()))
                    .findFirst()
                    .ifPresent(c -> {
                        String col = c.name().toLowerCase(Locale.ROOT);
                        out.add(new KeyPair(col, col));
                    });
        }
        return out;
    }

    private static boolean isText(String dataType) {
        String t = dataType.toUpperCase(Locale.ROOT);
        return t.contains("CHAR") || t.contains("TEXT") || t.contains("STRING");
    }

    /** A short alias for a lookup table that is not in {@code taken}: dim_region → r. */
    public static String alias(String table, Set<String> taken) {
        String[] parts = table.toLowerCase(Locale.ROOT).split("_");
        String stem = "t";
        for (int i = parts.length - 1; i >= 0; i--) {
            if (!parts[i].isEmpty()
                    && Character.isLetter(parts[i].charAt(0))
                    && !TABLE_PREFIXES.contains(parts[i])
                    && !"di".equals(parts[i])
                    && !"df".equals(parts[i])) {
                stem = parts[i].substring(0, 1);
                break;
            }
        }
        if ("f".equals(stem)) {
            stem = "j";
        }
        String alias = stem;
        for (int n = 2; taken.contains(alias); n++) {
            alias = stem + n;
        }
        return alias;
    }

    /** The lower-case column name the compiler will use, if the column is usable. */
    static Optional<String> usableColumn(String name, DataSourceType type) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (!SAFE_COLUMN.matcher(lower).matches() || reserved(lower, type)) {
            return Optional.empty();
        }
        if (!type.foundUnquoted(name)) {
            return Optional.empty();
        }
        return Optional.of(lower);
    }

    /**
     * SQL Server and Oracle read these words as keywords unless they are quoted, which the compiler
     * never does.
     */
    static boolean reserved(String name, DataSourceType type) {
        Set<String> words =
                switch (type.protocol()) {
                    case SQLSERVER -> SQLSERVER_RESERVED;
                    case ORACLE -> ORACLE_RESERVED;
                    default -> Set.of();
                };
        return words.contains(name.toLowerCase(Locale.ROOT));
    }

    /** 注释写明的状态码、计量单位和编码比列名更可靠。 */
    /** 「科室编码」这类文本编码会被用户直接用来提问，不同于没有业务含义的流水键。 */
    static boolean businessCode(TableMeta.Column c) {
        return !numeric(c.dataType().toUpperCase(Locale.ROOT))
                && ColumnComment.of(c.remarks()).name().matches(".{2,}(?:编码|代码|编号)");
    }

    private static SemanticType role(
            TableMeta.Column c, String col, boolean joinKey, ColumnComment note, boolean lookup) {
        SemanticType role = role(c, col, joinKey);
        if (lookup && !joinKey && c.primaryKey() && businessCode(c)) {
            return SemanticType.DIMENSION;
        }
        if (role == SemanticType.TIME || joinKey || c.primaryKey()) {
            return role;
        }
        if (!note.codes().isEmpty()) {
            return SemanticType.DIMENSION;
        }
        boolean numeric = numeric(c.dataType().toUpperCase(Locale.ROOT));
        if (role == SemanticType.IDENTIFIER) {
            // 维表的编码列供用户按编码查找对象，关联键仍然隐藏。
            return lookup && !numeric && !col.endsWith("_id") ? SemanticType.DIMENSION : role;
        }
        if (numeric && !note.unit().isEmpty()) {
            return SemanticType.MEASURE;
        }
        if (role == SemanticType.MEASURE
                && note.name().matches("是否.*|.*(?:年份|月份|年度|季度|类型|类别|状态|级别|等级|序号|标志|标识)$")) {
            return SemanticType.DIMENSION;
        }
        return role;
    }

    static SemanticType role(TableMeta.Column c, String col, boolean joinKey) {
        String t = c.dataType().toUpperCase(Locale.ROOT);
        if (t.startsWith("DATE") || t.startsWith("TIMESTAMP") || t.equals("SMALLDATETIME")) {
            return SemanticType.TIME;
        }
        if (joinKey || c.primaryKey() || CODE_SUFFIXES.stream().anyMatch(col::endsWith)) {
            return SemanticType.IDENTIFIER;
        }
        if (col.startsWith("is_")
                || col.startsWith("has_")
                || t.startsWith("BOOL")
                || "BIT".equals(t)) {
            return SemanticType.DIMENSION;
        }
        if (numeric(t) && CATEGORY_HINTS.stream().noneMatch(col::contains)) {
            return SemanticType.MEASURE;
        }
        return SemanticType.DIMENSION;
    }

    /** 文件列号不含业务含义，数字编码也应允许作为维度筛选，不能相加。 */
    private static SemanticType fileRole(SemanticType role, String name) {
        return role == SemanticType.MEASURE
                        && (FileGrain.identifier(name)
                                || name.matches(".*(?:编码|代码|状态|类型|级别|等级|标志|类别|年份|月份|季度)$"))
                ? SemanticType.DIMENSION
                : role;
    }

    public static int fileSensitivity(String label) {
        String name = label.toLowerCase(Locale.ROOT);
        return personal(name) ? 3 : sensitivity(name);
    }

    /** 只供临时问数文件的字段确认界面使用，不改动企业模型的采纳规则。 */
    public static List<String> suggestedFileSums(TableMeta table, List<FieldSpec> fields) {
        return fields.stream()
                .filter(f -> f.role() == SemanticType.MEASURE && !f.hidden() && f.sensitivity() < 2)
                .filter(f -> numeric(f.dataType().toUpperCase(Locale.ROOT)))
                .filter(f -> MetricIdeas.suggestFileSum(f, UnitClaims.header(table, f)))
                .map(FieldSpec::key)
                .toList();
    }

    private static boolean personal(String name) {
        return List.of("手机", "电话", "证件", "身份证", "住址", "邮箱", "银行卡", "密码").stream()
                .anyMatch(name::contains);
    }

    /** 含有 tel 却与电话无关的英文词。整词去掉后再匹配，「hotel_tel」仍然是电话。 */
    private static final Pattern NOT_PHONE =
            Pattern.compile("hotel|motel|hostel|satellite|telemetry");

    static int sensitivity(String name) {
        String col = NOT_PHONE.matcher(name).replaceAll("");
        if (SECRET_HINTS.stream().anyMatch(col::contains)) {
            return 3;
        }
        if (PERSONAL_HINTS.stream().anyMatch(col::contains)) {
            return 2;
        }
        if (INTERNAL_HINTS.stream().anyMatch(col::contains)) {
            return 1;
        }
        return 0;
    }

    static boolean numeric(String t) {
        return t.contains("INT")
                || t.startsWith("DECIMAL")
                || t.startsWith("DECFLOAT")
                || t.startsWith("NUMERIC")
                || t.startsWith("NUMBER")
                || t.startsWith("DOUBLE")
                || t.startsWith("FLOAT")
                || t.startsWith("REAL")
                || t.endsWith("MONEY");
    }

    private static String displayName(@Nullable String remarks, String col) {
        if (remarks == null || remarks.isBlank()) {
            return col;
        }
        String r = remarks.strip();
        return r.length() > 32 ? r.substring(0, 32) : r;
    }

    private static String fieldKey(String col, String alias, Set<String> taken) {
        String base = KEY.matcher(col).matches() ? col : "c" + col;
        String key = base;
        if (taken.contains(key)) {
            key = alias + "_" + base;
        }
        for (int n = 2; taken.contains(key); n++) {
            key = alias + "_" + base + n;
        }
        return key.length() > 63 ? key.substring(0, 63) : key;
    }

    /** 状态码含义不同的列、来自不同维表的同名列不是同一个维度，混用会让跨表结果张冠李戴。 */
    private static Optional<Dimension> sharedDimension(
            SemanticModel model,
            String col,
            String key,
            String name,
            ColumnComment note,
            @Nullable Lookup lookup) {
        if (lookup != null) {
            String origin = lookup.shared().get(col);
            if (origin != null) {
                return model.dimension(origin);
            }
            if (!lookup.role().isEmpty()) {
                return Optional.empty();
            }
        }
        Optional<Dimension> byKey = model.dimension(key).filter(d -> sameMeaning(d, name, note));
        Optional<Dimension> found =
                byKey.isPresent()
                        ? byKey
                        : model.dimensions().stream()
                                .filter(d -> d.name().equals(name) || d.synonyms().contains(name))
                                .filter(d -> sameMeaning(d, name, note))
                                .findFirst();
        return found.filter(d -> lookup == null || !lookup.foreign().contains(d.key()));
    }

    private static boolean sameMeaning(Dimension d, String name, ColumnComment note) {
        java.util.Map<String, String> labels = d.labels();
        if (!note.codes().isEmpty() || !labels.isEmpty()) {
            return note.codes().size() == labels.size()
                    && ValueAliases.coded(name, note.codes()).stream()
                            .allMatch(v ->
                                    java.util.Objects.equals(v.label(), labels.get(v.value())));
        }
        // 列名只是 status、type 时，注释不同就是不同的业务含义。
        boolean generic =
                d.key().matches("status|state|type|kind|category|level|grade|name|code|flag");
        return !generic
                || note.name().isEmpty()
                || d.name().equals(name)
                || d.synonyms().contains(name);
    }

    private static String uniqueDimensionKey(
            String fieldKey, String datasetKey, SemanticModel model, Set<String> taken) {
        String key = fieldKey;
        if (model.unfiltered().dimension(key).isPresent() || taken.contains(key)) {
            key = datasetKey + "_" + fieldKey;
        }
        for (int n = 2; model.unfiltered().dimension(key).isPresent() || taken.contains(key); n++) {
            key = datasetKey + "_" + fieldKey + n;
        }
        return key.length() > 63 ? key.substring(0, 63) : key;
    }
}
