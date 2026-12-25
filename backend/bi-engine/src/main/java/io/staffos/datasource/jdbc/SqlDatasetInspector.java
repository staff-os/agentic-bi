package io.staffos.datasource.jdbc;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.SqlDatasetCheck;
import io.staffos.datasource.TableMeta;
import io.staffos.dialect.DialectId;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.calcite.avatica.util.Casing;
import org.apache.calcite.sql.SqlBasicCall;
import org.apache.calcite.sql.SqlCall;
import org.apache.calcite.sql.SqlFunction;
import org.apache.calcite.sql.SqlIdentifier;
import org.apache.calcite.sql.SqlJoin;
import org.apache.calcite.sql.SqlKind;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.SqlNodeList;
import org.apache.calcite.sql.SqlOrderBy;
import org.apache.calcite.sql.SqlSelect;
import org.apache.calcite.sql.SqlWith;
import org.apache.calcite.sql.SqlWithItem;
import org.apache.calcite.sql.parser.SqlParseException;
import org.apache.calcite.sql.parser.SqlParser;
import org.apache.calcite.sql.util.SqlBasicVisitor;
import org.apache.calcite.sql.validate.SqlConformanceEnum;
import org.jspecify.annotations.Nullable;

/**
 * Validates and inspects a user-authored read-only SQL query for a custom SQL dataset.
 *
 * <p>Uses Apache Calcite's parser (never keyword matching) to enforce: a single read-only query
 * ({@code SELECT} / {@code WITH} / set operations), no semicolons or DML/DDL, and every referenced
 * physical table must exist in the data source's synced metadata. Then probes the query on a
 * read-only connection as {@code SELECT * FROM (<sql>) bi_sql_q} to capture up to 20 sample rows
 * and validate result column names.
 */
public final class SqlDatasetInspector {
    /** Maximum character length of a dataset SQL query. */
    public static final int MAX_SQL_LENGTH = 20_000;

    /** Maximum result columns allowed on a SQL dataset. */
    public static final int MAX_COLUMNS = 300;

    /** Maximum sample rows returned by a check. */
    public static final int SAMPLE_ROWS = 20;

    /** Timeout for probing a SQL dataset query. */
    public static final Duration CHECK_TIMEOUT = Duration.ofSeconds(30);

    private static final Pattern SAFE_COLUMN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern FOR_UPDATE =
            Pattern.compile("(?i)\\bFOR\\s+(UPDATE|SHARE|NO\\s+KEY\\s+UPDATE|KEY\\s+SHARE)\\b");
    private static final Pattern SELECT_INTO =
            Pattern.compile("(?i)\\bSELECT\\b[\\s\\S]*?\\bINTO\\b");

    private static final SqlParser.Config PARSER =
            SqlParser.config()
                    .withUnquotedCasing(Casing.UNCHANGED)
                    .withQuotedCasing(Casing.UNCHANGED)
                    .withCaseSensitive(false)
                    .withConformance(SqlConformanceEnum.LENIENT);

    private SqlDatasetInspector() {}

    /**
     * As {@link #validateSyntaxAndTables(String, List)}, plus the limits of the source's own dialect.
     */
    public static List<String> validateSyntaxAndTables(
            String rawSql, List<TableMeta> syncedTables, DataSourceType type) {
        return validateQuery(rawSql, syncedTables, DatasetSqlRules.forDialect(type.dialectId()));
    }

    /** 无数据源上下文时仅做通用语法和已同步表范围校验。 */
    public static List<String> validateSyntaxAndTables(
            String rawSql, List<TableMeta> syncedTables) {
        return validateQuery(rawSql, syncedTables, DatasetSqlRules.COMMON);
    }

    private static List<String> validateQuery(
            String rawSql, List<TableMeta> syncedTables, DatasetSqlRules rules) {
        if (rawSql == null || rawSql.isBlank()) {
            throw sqlError("请填写 SQL 查询语句");
        }
        String sql = rawSql.strip();
        if (sql.length() > MAX_SQL_LENGTH) {
            throw sqlError("SQL 长度不能超过 " + MAX_SQL_LENGTH + " 个字符");
        }
        String strippedLiterals = stripStringLiteralsAndComments(sql);
        if (strippedLiterals.contains(";")) {
            throw sqlError("SQL 只能是一条 SELECT 语句，不能包含分号「;」");
        }
        if (FOR_UPDATE.matcher(strippedLiterals).find()) {
            throw sqlError("SQL 不能包含 FOR UPDATE / FOR SHARE 锁语句");
        }
        if (SELECT_INTO.matcher(strippedLiterals).find()) {
            throw sqlError("SQL 不能包含 SELECT ... INTO 写表语句");
        }

        SqlNode root = parseSingleQuery(sql);
        checkTopSelectAliases(root);
        Set<String> refs = new LinkedHashSet<>();
        collectTables(root, Set.of(), refs);
        if (refs.isEmpty()) {
            throw sqlError("SQL 至少需要引用一张已同步的数据表");
        }

        Set<String> allowedNames = new HashSet<>();
        for (TableMeta t : syncedTables) {
            allowedNames.add(t.name().toLowerCase(Locale.ROOT));
            if (!t.schema().isEmpty()) {
                allowedNames.add(t.qualifiedName().toLowerCase(Locale.ROOT));
            }
        }
        List<String> matched = new ArrayList<>();
        for (String ref : refs) {
            String lower = ref.toLowerCase(Locale.ROOT);
            if (!allowedNames.contains(lower)) {
                throw sqlError("表「" + ref + "」不在该数据源已同步的元数据中，请先同步或检查表名");
            }
            matched.add(ref);
        }
        rules.validate(root);
        return matched;
    }

    /** Validates {@code rawSql} and runs a 20-row read-only probe over {@code connection}. */
    public static SqlDatasetCheck inspect(
            Connection connection, String rawSql, List<TableMeta> syncedTables, DataSourceType type)
            throws SQLException {
        String sql = rawSql == null ? "" : rawSql.strip();
        List<String> refs = validateSyntaxAndTables(sql, syncedTables, type);
        String wrapped = "SELECT * FROM (" + sql + ") bi_sql_q";
        try (PreparedStatement ps = connection.prepareStatement(wrapped)) {
            ps.setMaxRows(SAMPLE_ROWS);
            ps.setFetchSize(SAMPLE_ROWS);
            ps.setQueryTimeout((int) Math.max(1, CHECK_TIMEOUT.toSeconds()));
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData md = rs.getMetaData();
                int count = md.getColumnCount();
                if (count == 0) {
                    throw sqlError("SQL 查询未返回任何列");
                }
                if (count > MAX_COLUMNS) {
                    throw sqlError("SQL 结果最多支持 " + MAX_COLUMNS + " 列，当前返回 " + count + " 列");
                }
                JdbcCatalog catalog = JdbcAdapter.of(type).catalog();
                List<TableMeta.Column> columns = new ArrayList<>(count);
                Set<String> seen = new HashSet<>();
                for (int i = 1; i <= count; i++) {
                    String label = md.getColumnLabel(i);
                    if (label == null || !SAFE_COLUMN.matcher(label).matches()) {
                        throw sqlError(
                                "第 "
                                        + i
                                        + " 列的列名「"
                                        + label
                                        + "」不合法；表达式列请使用 AS 指定英文/数字/下划线别名（以字母开头）");
                    }
                    if (type.dialectId() == DialectId.ORACLE && !type.foundUnquoted(label)) {
                        throw sqlError("第 " + i + " 列的列名「" + label + "」不合法；Oracle 的别名请不要加双引号");
                    }
                    String lower = label.toLowerCase(Locale.ROOT);
                    if (!seen.add(lower)) {
                        throw sqlError("结果中存在重复列名「" + label + "」，请使用 AS 指定唯一别名");
                    }
                    String raw = md.getColumnTypeName(i);
                    String typeName = raw == null ? null : catalog.typeName(raw);
                    boolean nullable = md.isNullable(i) != ResultSetMetaData.columnNoNulls;
                    columns.add(
                            new TableMeta.Column(
                                    lower,
                                    typeName == null || typeName.isBlank() ? "VARCHAR" : typeName,
                                    nullable,
                                    false,
                                    null));
                }
                List<List<Object>> rows = new ArrayList<>();
                while (rs.next() && rows.size() < SAMPLE_ROWS) {
                    List<Object> row = new ArrayList<>(count);
                    for (int i = 1; i <= count; i++) {
                        row.add(PreviewReader.formatValue(PreviewReader.readable(rs.getObject(i))));
                    }
                    rows.add(row);
                }
                return new SqlDatasetCheck(sql, columns, rows, refs);
            }
        }
    }

    /** The lower-case result columns of an already validated query, asking for no rows. */
    public static Set<String> columns(Connection connection, String sql) throws SQLException {
        String wrapped = "SELECT * FROM (" + sql.strip() + ") bi_sql_q WHERE 1 = 0";
        try (PreparedStatement ps = connection.prepareStatement(wrapped)) {
            ps.setQueryTimeout((int) Math.max(1, CHECK_TIMEOUT.toSeconds()));
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData md = rs.getMetaData();
                Set<String> out = new LinkedHashSet<>();
                for (int i = 1; i <= md.getColumnCount(); i++) {
                    out.add(md.getColumnLabel(i).toLowerCase(Locale.ROOT));
                }
                return out;
            }
        }
    }

    private static SqlNode parseSingleQuery(String sql) {
        SqlNodeList list;
        try {
            list = SqlParser.create(sql, PARSER).parseStmtList();
        } catch (SqlParseException e) {
            throw sqlError("SQL 语法有误：" + firstLine(e.getMessage()));
        }
        if (list.size() != 1) {
            throw sqlError("只能输入一条 SELECT 语句");
        }
        SqlNode root = list.get(0);
        if (!isReadOnlyQuery(root)) {
            throw sqlError("只允许只读 SELECT 查询（可使用 WITH / UNION），不支持写操作或 DDL");
        }
        return root;
    }

    private static boolean isReadOnlyQuery(SqlNode node) {
        if (node == null) {
            return false;
        }
        if (node instanceof SqlSelect) {
            return true;
        }
        if (node instanceof SqlOrderBy orderBy) {
            return isReadOnlyQuery(orderBy.query);
        }
        if (node instanceof SqlWith with) {
            for (SqlNode item : with.withList) {
                if (item instanceof SqlWithItem wi && !isReadOnlyQuery(wi.query)) {
                    return false;
                }
            }
            return isReadOnlyQuery(with.body);
        }
        SqlKind kind = node.getKind();
        if ((kind == SqlKind.UNION || kind == SqlKind.INTERSECT || kind == SqlKind.EXCEPT)
                && node instanceof SqlCall call) {
            for (SqlNode op : call.getOperandList()) {
                if (!isReadOnlyQuery(op)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private static void checkTopSelectAliases(SqlNode node) {
        SqlSelect select = topSelect(node);
        if (select == null) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (SqlNode item : select.getSelectList()) {
            String alias = explicitOrColumnAlias(item);
            if (alias != null && !seen.add(alias.toLowerCase(Locale.ROOT))) {
                throw sqlError("结果中存在重复列名「" + alias + "」，请使用 AS 指定唯一别名");
            }
        }
    }

    private static @Nullable SqlSelect topSelect(SqlNode node) {
        if (node instanceof SqlSelect s) {
            return s;
        }
        if (node instanceof SqlOrderBy ob) {
            return topSelect(ob.query);
        }
        if (node instanceof SqlWith w) {
            return topSelect(w.body);
        }
        if (node instanceof SqlCall c
                && (c.getKind() == SqlKind.UNION
                        || c.getKind() == SqlKind.INTERSECT
                        || c.getKind() == SqlKind.EXCEPT)
                && !c.getOperandList().isEmpty()) {
            return topSelect(c.operand(0));
        }
        return null;
    }

    private static @Nullable String explicitOrColumnAlias(SqlNode item) {
        if (item instanceof SqlBasicCall call
                && call.getKind() == SqlKind.AS
                && call.operandCount() >= 2
                && call.operand(1) instanceof SqlIdentifier id) {
            return id.getSimple();
        }
        if (item instanceof SqlIdentifier id && !id.isStar()) {
            return id.names.get(id.names.size() - 1);
        }
        return null;
    }

    private static void collectTables(SqlNode node, Set<String> cteNames, Set<String> out) {
        if (node == null) {
            return;
        }
        if (node instanceof SqlSelect select) {
            collectFrom(select.getFrom(), cteNames, out);
            scanSubqueries(select.getSelectList(), cteNames, out);
            scanSubqueries(select.getWhere(), cteNames, out);
            scanSubqueries(select.getGroup(), cteNames, out);
            scanSubqueries(select.getHaving(), cteNames, out);
            scanSubqueries(select.getWindowList(), cteNames, out);
            scanSubqueries(select.getOrderList(), cteNames, out);
            scanSubqueries(select.getQualify(), cteNames, out);
            return;
        }
        if (node instanceof SqlWith with) {
            Set<String> localCtes = new HashSet<>(cteNames);
            for (SqlNode item : with.withList) {
                if (item instanceof SqlWithItem wi) {
                    collectTables(wi.query, Set.copyOf(localCtes), out);
                    localCtes.add(wi.name.getSimple().toLowerCase(Locale.ROOT));
                }
            }
            collectTables(with.body, Set.copyOf(localCtes), out);
            return;
        }
        if (node instanceof SqlOrderBy ob) {
            collectTables(ob.query, cteNames, out);
            scanSubqueries(ob.orderList, cteNames, out);
            scanSubqueries(ob.offset, cteNames, out);
            scanSubqueries(ob.fetch, cteNames, out);
            return;
        }
        if (node instanceof SqlCall call) {
            for (SqlNode op : call.getOperandList()) {
                collectTables(op, cteNames, out);
            }
        }
    }

    private static void collectFrom(SqlNode from, Set<String> cteNames, Set<String> out) {
        if (from == null) {
            return;
        }
        if (from instanceof SqlIdentifier id) {
            String full = String.join(".", id.names);
            if (id.names.size() > 1 || !cteNames.contains(full.toLowerCase(Locale.ROOT))) {
                out.add(full);
            }
            return;
        }
        if (from instanceof SqlJoin join) {
            collectFrom(join.getLeft(), cteNames, out);
            collectFrom(join.getRight(), cteNames, out);
            scanSubqueries(join.getCondition(), cteNames, out);
            return;
        }
        if (from instanceof SqlBasicCall call && call.getKind() == SqlKind.AS) {
            collectFrom(call.operand(0), cteNames, out);
            return;
        }
        collectTables(from, cteNames, out);
    }

    private static void scanSubqueries(SqlNode node, Set<String> cteNames, Set<String> out) {
        if (node == null) {
            return;
        }
        if (node instanceof SqlSelect || node instanceof SqlWith || node instanceof SqlOrderBy) {
            collectTables(node, cteNames, out);
            return;
        }
        if (node instanceof SqlNodeList list) {
            for (SqlNode item : list) {
                scanSubqueries(item, cteNames, out);
            }
            return;
        }
        if (node instanceof SqlCall call) {
            for (SqlNode op : call.getOperandList()) {
                scanSubqueries(op, cteNames, out);
            }
        }
    }

    /** Removes single-quoted string literals and SQL comments before lightweight lexical guards. */
    static String stripStringLiteralsAndComments(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '\'') {
                out.append(' ');
                i++;
                while (i < n) {
                    if (sql.charAt(i) == '\'') {
                        if (i + 1 < n && sql.charAt(i + 1) == '\'') {
                            i += 2;
                        } else {
                            i++;
                            break;
                        }
                    } else {
                        i++;
                    }
                }
            } else if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                i += 2;
                while (i < n && sql.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) {
                    i++;
                }
                i = Math.min(n, i + 2);
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static String firstLine(String msg) {
        if (msg == null || msg.isBlank()) {
            return "无法解析该 SQL";
        }
        int nl = msg.indexOf('\n');
        return nl < 0 ? msg : msg.substring(0, nl);
    }

    /** 自定义 SQL 作为子查询执行，使用独立于网关分页的限制。 */
    private interface DatasetSqlRules {
        DatasetSqlRules COMMON = root -> root.accept(new RestrictedCalls());
        DatasetSqlRules CLICKHOUSE = root -> root.accept(new RestrictedCalls());
        DatasetSqlRules ORACLE = root -> root.accept(new OracleCalls());
        DatasetSqlRules SQLSERVER =
                root -> {
                    if (root instanceof SqlOrderBy o && o.fetch == null && o.offset == null) {
                        throw sqlError("SQL Server 不允许子查询只带 ORDER BY，请去掉最外层的 ORDER BY");
                    }
                    root.accept(
                            new RestrictedCalls() {
                                @Override
                                public Void visit(SqlCall call) {
                                    if (call instanceof SqlWith) {
                                        throw sqlError(
                                                "SQL Server 不允许在子查询中使用 WITH，请把它改写为 FROM 中的子查询");
                                    }
                                    return super.visit(call);
                                }
                            });
                };

        void validate(SqlNode root);

        static DatasetSqlRules forDialect(DialectId id) {
            return switch (id) {
                case SQLSERVER -> SQLSERVER;
                case ORACLE -> ORACLE;
                case CLICKHOUSE -> CLICKHOUSE;
                case H2, MYSQL, POSTGRES, STARROCKS -> COMMON;
            };
        }
    }

    // 程序包（如 DBMS_XMLGEN）会自行执行 SQL，URI 类型会访问外部地址。
    private static final class OracleCalls extends RestrictedCalls {
        private static final Set<String> URI_TYPES =
                Set.of(
                        "DBURITYPE",
                        "HTTPURITYPE",
                        "XDBURITYPE",
                        "URIFACTORY",
                        "SYS_DBURIGEN",
                        "XMLQUERY");

        @Override
        public Void visit(SqlCall call) {
            if (call.getOperator() instanceof SqlFunction f) {
                SqlIdentifier id = f.getSqlIdentifier();
                if (id != null && id.names.size() > 1
                        || URI_TYPES.contains(f.getName().toUpperCase(Locale.ROOT))) {
                    throw sqlError("SQL 不能调用程序包或读取外部地址的函数 " + f.getName());
                }
            }
            return super.visit(call);
        }
    }

    private static class RestrictedCalls extends SqlBasicVisitor<Void> {
        private static final Set<String> BLOCKED_FUNCTIONS =
                Set.of(
                        "FILE",
                        "PG_READ_FILE",
                        "PG_READ_BINARY_FILE",
                        "PG_LS_DIR",
                        "PG_STAT_FILE",
                        "PG_LS_LOGDIR",
                        "PG_LS_WALDIR",
                        "PG_LS_TMPDIR",
                        "LO_IMPORT",
                        "LO_EXPORT",
                        "LO_GET",
                        "DBLINK",
                        "DBLINK_CONNECT",
                        "DBLINK_CONNECT_U",
                        "DBLINK_EXEC",
                        "DBLINK_OPEN",
                        "LOAD_FILE",
                        "FILE_READ",
                        "FILE_WRITE",
                        "CSVREAD",
                        "CSVWRITE",
                        "LINK_SCHEMA",
                        "OPENROWSET",
                        "OPENDATASOURCE",
                        "OPENQUERY",
                        "URL",
                        "REMOTE",
                        "REMOTE_SECURE",
                        "S3",
                        "HDFS",
                        "JDBC",
                        "ODBC",
                        "EXECUTABLE");

        @Override
        public Void visit(SqlCall call) {
            if (call.getKind() == SqlKind.COLLECTION_TABLE) {
                throw sqlError("SQL 只能读取已同步的数据表，不能使用表函数");
            }
            String name = call.getOperator().getName();
            if (name != null && BLOCKED_FUNCTIONS.contains(name.toUpperCase(Locale.ROOT))) {
                throw sqlError("SQL 不能使用读取文件或访问外部地址的函数 " + name + "()");
            }
            return super.visit(call);
        }
    }

    private static BiException sqlError(String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message, Map.of("field", "sql"));
    }
}
