package io.staffos.query.gateway;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Ids;
import io.staffos.common.Scope;
import io.staffos.query.QueryLimits;
import io.staffos.query.acl.PermissionEngine;
import io.staffos.query.exec.QueryExecutor;
import io.staffos.query.exec.RowSet;
import io.staffos.query.result.Lineage;
import io.staffos.query.result.ResultStore;
import io.staffos.semantic.model.PhysicalTable;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
import org.apache.calcite.sql.fun.SqlStdOperatorTable;
import org.apache.calcite.sql.parser.SqlParseException;
import org.apache.calcite.sql.parser.SqlParser;
import org.apache.calcite.sql.parser.SqlParserPos;
import org.apache.calcite.sql.util.SqlBasicVisitor;
import org.apache.calcite.sql.util.SqlShuttle;
import org.apache.calcite.sql.validate.SqlConformanceEnum;
import org.jspecify.annotations.Nullable;

/**
 * Runs exploratory SQL that the semantic layer cannot express, under the same permissions.
 *
 * <p>Steps: parse (one statement, read-only query) → allow-listed functions only → every table must
 * be registered and in a visible domain → columns above the user's clearance are rejected → every
 * table is replaced by a view with only permitted columns and the user's row predicates → row and
 * time limits → execute. Results are labeled unverified.
 */
public final class SqlGateway {
    static final Set<String> FUNCTIONS =
            Set.of(
                    "COUNT",
                    "SUM",
                    "AVG",
                    "MIN",
                    "MAX",
                    "ROUND",
                    "ABS",
                    "FLOOR",
                    "CEIL",
                    "CEILING",
                    "POWER",
                    "SQRT",
                    "MOD",
                    "COALESCE",
                    "NULLIF",
                    "UPPER",
                    "LOWER",
                    "TRIM",
                    "SUBSTRING",
                    "SUBSTR",
                    "CHAR_LENGTH",
                    "LENGTH",
                    "CONCAT",
                    "REPLACE",
                    "DATE_TRUNC",
                    "EXTRACT",
                    "CURRENT_DATE",
                    "YEAR",
                    "MONTH",
                    "DAY",
                    "ROW_NUMBER",
                    "RANK",
                    "DENSE_RANK",
                    "LAG",
                    "LEAD",
                    "STDDEV",
                    "VARIANCE",
                    "STDDEV_SAMP",
                    "VAR_SAMP",
                    "GREATEST",
                    "LEAST",
                    "CAST");

    private static final SqlParser.Config PARSER =
            SqlParser.config()
                    .withUnquotedCasing(Casing.UNCHANGED)
                    .withQuotedCasing(Casing.UNCHANGED)
                    .withCaseSensitive(false)
                    .withConformance(SqlConformanceEnum.LENIENT);

    private final SemanticRepository semantics;
    private final PermissionEngine permissions;
    private final QueryExecutor executor;
    private final ResultStore store;
    private final QueryLimits limits;

    public SqlGateway(
            SemanticRepository semantics,
            PermissionEngine permissions,
            QueryExecutor executor,
            ResultStore store,
            QueryLimits limits) {
        this.semantics = semantics;
        this.permissions = permissions;
        this.executor = executor;
        this.store = store;
        this.limits = limits;
    }

    /**
     * Result of a gateway query.
     *
     * @param columns column names
     * @param rows preview rows
     * @param rowCount rows fetched
     * @param truncated the row cap was reached
     * @param resultId stored full result
     * @param lineage provenance, marked unverified
     * @param warnings notes for the user
     * @param sql the rewritten SQL that ran
     */
    public record GatewayResult(
            List<String> columns,
            List<Map<String, Object>> rows,
            int rowCount,
            boolean truncated,
            String resultId,
            Lineage lineage,
            List<String> warnings,
            String sql) {}

    /** Rewrites SQL for the user without running it. */
    public String rewrite(String sql, String dataSource, Scope scope) {
        SemanticModel model = semantics.current(scope);
        String dialectName =
                model.dataSource(dataSource)
                        .orElseThrow(() ->
                                new BiException(
                                        ErrorCode.NOT_FOUND, "Unknown data source " + dataSource))
                        .dialect();
        SqlNode root = parseSingleQuery(sql);
        checkFunctions(root);
        Map<String, PhysicalTable> tables = new java.util.LinkedHashMap<>();
        new TableRewriter(model, dataSource, scope, tables).query(root, Set.of());
        checkColumns(root, tables.values(), scope);
        return GatewayDialects.write(root, dialectName);
    }

    /** Rewrites and runs SQL for the user. */
    public GatewayResult execute(String sql, String dataSource, Scope scope) {
        String rewritten = rewrite(sql, dataSource, scope);
        RowSet rs =
                executor.scoped(
                        scope.tenant(),
                        io.staffos.query.exec.QueryScheduler.Kind.SQL,
                        dataSource,
                        rewritten,
                        List.of(),
                        limits.timeout(),
                        limits.defaultLimit(),
                        false);
        SemanticModel model = semantics.current(scope);
        Lineage lineage =
                new Lineage(
                        Hashing.shortSha256(sql),
                        Hashing.shortSha256(rewritten),
                        List.of(),
                        List.of(),
                        null,
                        executor.dataVersion(dataSource),
                        permissions.fingerprint(model, scope),
                        model.version(),
                        true);
        String id = Ids.newId("res");
        store.put(id, new ResultStore.Stored(scope.userId(), scope.tenant(), rs.rows(), lineage));
        List<Map<String, Object>> preview =
                rs.rows().subList(0, Math.min(limits.previewRows(), rs.rows().size()));
        return new GatewayResult(
                rs.columns(),
                preview,
                rs.rows().size(),
                rs.rows().size() >= limits.defaultLimit(),
                id,
                lineage,
                List.of("未经语义校验：该结果来自探索式 SQL，未使用语义层口径"),
                rewritten);
    }

    private static SqlNode parseSingleQuery(String sql) {
        SqlNodeList statements;
        try {
            statements = SqlParser.create(sql, PARSER).parseStmtList();
        } catch (SqlParseException e) {
            throw new BiException(
                    ErrorCode.UNSAFE_SQL, "SQL does not parse: " + firstLine(e.getMessage()));
        }
        if (statements.size() != 1) {
            throw new BiException(ErrorCode.UNSAFE_SQL, "Submit exactly one statement");
        }
        SqlNode root = statements.get(0);
        if (!root.getKind().belongsTo(SqlKind.QUERY)) {
            throw new BiException(
                    ErrorCode.UNSAFE_SQL,
                    "Only SELECT / WITH queries are allowed, got " + root.getKind());
        }
        return root;
    }

    private static String firstLine(@Nullable String s) {
        if (s == null) {
            return "";
        }
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl);
    }

    private static void checkFunctions(SqlNode root) {
        root.accept(
                new SqlBasicVisitor<Void>() {
                    @Override
                    public Void visit(SqlCall call) {
                        if (call.getOperator() instanceof SqlFunction f) {
                            String name = f.getName().toUpperCase(Locale.ROOT);
                            if (!FUNCTIONS.contains(name)) {
                                throw new BiException(
                                        ErrorCode.UNSAFE_SQL,
                                        "Function " + name + " is not allowed in the SQL gateway");
                            }
                        }
                        return super.visit(call);
                    }
                });
    }

    private static void checkColumns(
            SqlNode root, java.util.Collection<PhysicalTable> tables, Scope scope) {
        Set<String> denied = new HashSet<>();
        for (PhysicalTable t : tables) {
            for (PhysicalTable.Column c : t.columns()) {
                if (c.sensitivity() > scope.clearance()) {
                    denied.add(c.name().toLowerCase(Locale.ROOT));
                }
            }
        }
        if (denied.isEmpty()) {
            return;
        }
        root.accept(
                new SqlBasicVisitor<Void>() {
                    @Override
                    public Void visit(SqlIdentifier id) {
                        String last = id.names.get(id.names.size() - 1).toLowerCase(Locale.ROOT);
                        if (denied.contains(last)) {
                            throw new BiException(
                                    ErrorCode.PERMISSION_DENIED,
                                    "No access to column " + last,
                                    Map.of("column", last));
                        }
                        return null;
                    }
                });
    }

    /** Replaces every table in FROM clauses with a permission-filtered view. */
    private final class TableRewriter {
        private final SemanticModel model;
        private final String dataSource;
        private final Scope scope;
        private final Map<String, PhysicalTable> used;

        TableRewriter(
                SemanticModel model,
                String dataSource,
                Scope scope,
                Map<String, PhysicalTable> used) {
            this.model = model;
            this.dataSource = dataSource;
            this.scope = scope;
            this.used = used;
        }

        void query(@Nullable SqlNode node, Set<String> cteNames) {
            if (node == null) {
                return;
            }
            if (node instanceof SqlSelect select) {
                select.setFrom(from(select.getFrom(), cteNames));
                expressions(select.getSelectList(), cteNames);
                expressions(select.getWhere(), cteNames);
                expressions(select.getGroup(), cteNames);
                expressions(select.getHaving(), cteNames);
                expressions(select.getWindowList(), cteNames);
                expressions(select.getOrderList(), cteNames);
                expressions(select.getQualify(), cteNames);
            } else if (node instanceof SqlOrderBy orderBy) {
                query(orderBy.query, cteNames);
                expressions(orderBy.orderList, cteNames);
                expressions(orderBy.offset, cteNames);
                expressions(orderBy.fetch, cteNames);
            } else if (node instanceof SqlWith with) {
                Set<String> localCtes = new HashSet<>(cteNames);
                for (SqlNode item : with.withList) {
                    SqlWithItem wi = (SqlWithItem) item;
                    query(wi.query, Set.copyOf(localCtes));
                    localCtes.add(wi.name.getSimple().toLowerCase(Locale.ROOT));
                }
                query(with.body, Set.copyOf(localCtes));
            } else if (node instanceof SqlBasicCall call) {
                for (SqlNode operand : call.getOperandList()) {
                    query(operand, cteNames);
                }
            }
        }

        /** Rewrites subqueries nested in expressions (IN, EXISTS, scalar subqueries). */
        private void expressions(@Nullable SqlNode node, Set<String> cteNames) {
            if (node == null) {
                return;
            }
            node.accept(
                    new SqlShuttle() {
                        @Override
                        public @Nullable SqlNode visit(SqlCall call) {
                            if (call instanceof SqlSelect
                                    || call instanceof SqlOrderBy
                                    || call instanceof SqlWith) {
                                query(call, cteNames);
                                return call;
                            }
                            return super.visit(call);
                        }
                    });
        }

        private @Nullable SqlNode from(@Nullable SqlNode from, Set<String> cteNames) {
            if (from == null) {
                return null;
            }
            if (from instanceof SqlIdentifier id) {
                return view(id, id.names.get(id.names.size() - 1), cteNames);
            }
            if (from instanceof SqlJoin join) {
                join.setLeft(java.util.Objects.requireNonNull(from(join.getLeft(), cteNames)));
                join.setRight(java.util.Objects.requireNonNull(from(join.getRight(), cteNames)));
                expressions(join.getCondition(), cteNames);
                return join;
            }
            if (from instanceof SqlBasicCall call && call.getKind() == SqlKind.AS) {
                SqlNode inner = call.operand(0);
                if (inner instanceof SqlIdentifier id) {
                    SqlNode view = view(id, null, cteNames);
                    if (view != id) {
                        call.setOperand(0, ((SqlBasicCall) view).operand(0));
                    }
                } else {
                    query(inner, cteNames);
                }
                return call;
            }
            query(from, cteNames);
            return from;
        }

        /** A view over a registered table, or the identifier unchanged for CTE references. */
        private SqlNode view(SqlIdentifier id, @Nullable String alias, Set<String> cteNames) {
            String name = id.names.get(id.names.size() - 1);
            if (id.names.size() == 1 && cteNames.contains(name.toLowerCase(Locale.ROOT))) {
                return id;
            }
            PhysicalTable table =
                    model.table(dataSource, name)
                            .orElseThrow(() ->
                                    new BiException(
                                            ErrorCode.PERMISSION_DENIED,
                                            "Table " + name + " is not registered for SQL access",
                                            Map.of("table", name)));
            requireVisible(table);
            used.put(table.name(), table);
            List<String> columns = new ArrayList<>();
            for (PhysicalTable.Column c : table.columns()) {
                if (c.sensitivity() <= scope.clearance()) {
                    columns.add(c.name());
                }
            }
            if (columns.isEmpty()) {
                throw new BiException(
                        ErrorCode.PERMISSION_DENIED, "No readable columns in " + name);
            }
            List<String> predicates = permissions.tablePredicates(model, table, scope);
            String text =
                    "SELECT "
                            + String.join(", ", columns)
                            + " FROM "
                            + table.name()
                            + (predicates.isEmpty()
                                    ? ""
                                    : " WHERE " + String.join(" AND ", predicates));
            SqlNode sub;
            try {
                sub = SqlParser.create(text, PARSER).parseQuery();
            } catch (SqlParseException e) {
                throw new BiException(ErrorCode.INTERNAL, "Invalid row policy on " + name, e);
            }
            String as = alias == null ? table.name() : alias;
            return SqlStdOperatorTable.AS.createCall(
                    SqlParserPos.ZERO, sub, new SqlIdentifier(as, SqlParserPos.ZERO));
        }

        private void requireVisible(PhysicalTable table) {
            boolean visible =
                    model.datasets().stream()
                            .filter(d -> d.dataSource().equals(dataSource))
                            .filter(d ->
                                    d.readsBase(table.name())
                                            || d.joins().stream()
                                                    .anyMatch(j ->
                                                            j.table()
                                                                    .equalsIgnoreCase(
                                                                            table.name())))
                            .anyMatch(d ->
                                    io.staffos.semantic.service.SemanticSearch.visible(
                                            model, d.domain(), scope));
            if (!visible) {
                throw new BiException(
                        ErrorCode.PERMISSION_DENIED,
                        "No access to table " + table.name(),
                        Map.of("table", table.name()));
            }
        }
    }
}
