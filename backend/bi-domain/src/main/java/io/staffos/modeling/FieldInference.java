package io.staffos.modeling;

import io.staffos.common.IdentifierSensitivity;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.language.Vocabulary;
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

    private static final Vocabulary TERMS = Vocabulary.of("modeling");
    private static final List<String> CODE_SUFFIXES =
            TERMS.terms("key.reference").stream().map(word -> "_" + word).toList();

    private static final List<String> TIME_NAMES = TERMS.terms("field.time");
    private static final List<String> TABLE_PREFIXES = TERMS.terms("table.prefix");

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

    /** 只有来源和业务域可核实的部署目录可以在字段推断时直接引用。 */
    record Lookup(String noun, String role, String source, String domain, boolean dimension) {}

    private static String qualified(String name, @Nullable Lookup lookup) {
        return lookup != null && lookup.dimension()
                ? FieldNames.qualified(name, lookup.noun(), lookup.role())
                : name;
    }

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
            name = qualified(name, lookup);
            int sensitivity = file ? fileSensitivity(name) : ColumnEvidence.sensitivity(c);
            boolean suspected = sensitivity >= 2;
            SemanticType role =
                    role(
                            c,
                            col,
                            joinKeys.contains(col),
                            note,
                            lookup != null && lookup.dimension());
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
                                : sharedDimension(model, table, c, key, name, note, lookup);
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
                && ColumnComment.of(c.remarks()).name().matches(".{2,}" + TERMS.rx("label.code"));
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
                && note.name()
                        .matches(
                                TERMS.rx("label.flag")
                                        + ".*|.*"
                                        + TERMS.rx("label.category")
                                        + "$")) {
            return SemanticType.DIMENSION;
        }
        return role;
    }

    static SemanticType role(TableMeta.Column c, String col, boolean joinKey) {
        String t = c.dataType().toUpperCase(Locale.ROOT);
        if (t.startsWith("DATE") || t.startsWith("TIMESTAMP") || t.equals("SMALLDATETIME")) {
            return SemanticType.TIME;
        }
        var words = IdentifierWords.of(c.name());
        if (joinKey
                || c.primaryKey()
                || CODE_SUFFIXES.stream().anyMatch(col::endsWith)
                || TERMS.is("key.reference", words.last())) {
            return SemanticType.IDENTIFIER;
        }
        if (words.prefix(TERMS, "field.flag") || t.startsWith("BOOL") || "BIT".equals(t)) {
            return SemanticType.DIMENSION;
        }
        if (numeric(t) && !words.any(TERMS, "field.category")) {
            return SemanticType.MEASURE;
        }
        return SemanticType.DIMENSION;
    }

    /** 文件列号不含业务含义，数字编码也应允许作为维度筛选，不能相加。 */
    private static SemanticType fileRole(SemanticType role, String name) {
        return role == SemanticType.MEASURE
                        && (FileGrain.identifier(name)
                                || name.matches(".*" + TERMS.rx("label.file") + "$"))
                ? SemanticType.DIMENSION
                : role;
    }

    public static int fileSensitivity(String label) {
        return IdentifierSensitivity.level(label);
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

    static int sensitivity(String name) {
        return IdentifierSensitivity.level(name);
    }

    /** 只接受已知数值类型的完整名称，避免将区间、地理点等误判为整数。 */
    private static final Pattern INTEGER_TYPE =
            Pattern.compile("(?:TINY|SMALL|MEDIUM|BIG|LARGE)?U?INT(?:EGER|[0-9]+)?");

    private static final Set<String> DECIMAL_TYPE =
            Set.of(
                    "DEC",
                    "DECIMAL",
                    "DECFLOAT",
                    "NUMERIC",
                    "NUMBER",
                    "DOUBLE",
                    "FLOAT",
                    "REAL",
                    "MONEY",
                    "SMALLMONEY",
                    "SERIAL",
                    "BIGSERIAL");

    static boolean numeric(String type) {
        String name =
                type.strip()
                        .toUpperCase(Locale.ROOT)
                        .replaceFirst("^(?:SIGNED|UNSIGNED) +", "")
                        .split("[ (]", 2)[0];
        return INTEGER_TYPE.matcher(name).matches()
                || DECIMAL_TYPE.contains(name)
                || name.matches("(?:DECIMAL|FLOAT|NUMBER)[0-9]+");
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

    /** 禁止按同名猜测已发布的用户维度，模型间的高证据对齐统一由发布校验负责。 */
    private static Optional<Dimension> sharedDimension(
            SemanticModel model,
            TableMeta table,
            TableMeta.Column column,
            String key,
            String name,
            ColumnComment note,
            @Nullable Lookup lookup) {
        if (lookup == null
                || !lookup.role().isEmpty()
                || ModelConcepts.sensitive(column)
                || RelationFinder.temporal(table)
                || ModelConcepts.bridge(table)) {
            return Optional.empty();
        }
        var found =
                model.dimensions().stream()
                        .filter(d -> model.owner(SemanticModel.Owned.DIMENSION, d.key()).isEmpty())
                        .filter(d -> d.domain().equals(lookup.domain()))
                        .filter(d ->
                                (d.key().equals(key)
                                                || d.name().equals(name)
                                                || d.synonyms().contains(name))
                                        && sameMeaning(d, name, note))
                        .filter(d ->
                                SharedDimensions.catalogReference(model, lookup, table, column, d))
                        .toList();
        return found.size() == 1 ? Optional.of(found.getFirst()) : Optional.empty();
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
        boolean generic = TERMS.is("field.generic", d.key());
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
