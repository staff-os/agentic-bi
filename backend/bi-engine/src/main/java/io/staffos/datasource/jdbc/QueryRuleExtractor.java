package io.staffos.datasource.jdbc;

import io.staffos.common.Hashing;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.jdbc.ExtractedSqlRules.CaseRuleBranch;
import io.staffos.datasource.jdbc.ExtractedSqlRules.CaseRuleGroup;
import io.staffos.datasource.jdbc.ExtractedSqlRules.FilterRuleCandidate;
import io.staffos.datasource.jdbc.ExtractedSqlRules.JoinRuleCandidate;
import io.staffos.datasource.jdbc.ExtractedSqlRules.MetricFormulaCandidate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.calcite.avatica.util.Casing;
import org.apache.calcite.sql.SqlBasicCall;
import org.apache.calcite.sql.SqlCall;
import org.apache.calcite.sql.SqlIdentifier;
import org.apache.calcite.sql.SqlJoin;
import org.apache.calcite.sql.SqlKind;
import org.apache.calcite.sql.SqlLiteral;
import org.apache.calcite.sql.SqlNode;
import org.apache.calcite.sql.SqlNodeList;
import org.apache.calcite.sql.SqlNumericLiteral;
import org.apache.calcite.sql.SqlOrderBy;
import org.apache.calcite.sql.SqlSelect;
import org.apache.calcite.sql.SqlWith;
import org.apache.calcite.sql.SqlWithItem;
import org.apache.calcite.sql.fun.SqlCase;
import org.apache.calcite.sql.parser.SqlParseException;
import org.apache.calcite.sql.parser.SqlParser;
import org.apache.calcite.sql.validate.SqlConformanceEnum;
import org.jspecify.annotations.Nullable;

/**
 * Deterministically extracts structured business rules ({@code CASE WHEN} groups, static {@code
 * WHERE} filters, equi-{@code JOIN} conditions, and metric formulas) from a validated read-only SQL
 * query using Apache Calcite's AST.
 *
 * <p>Never executes the SQL statement against any database.
 */
public final class QueryRuleExtractor {

    private static final Set<String> PARTITION_COLUMNS =
            Set.of("ds", "dt", "pt", "stat_date", "biz_date", "p_date", "partition_date");

    private static final SqlParser.Config PARSER =
            SqlParser.config()
                    .withUnquotedCasing(Casing.UNCHANGED)
                    .withQuotedCasing(Casing.UNCHANGED)
                    .withCaseSensitive(false)
                    .withConformance(SqlConformanceEnum.LENIENT);

    private QueryRuleExtractor() {}

    /**
     * Extraction output together with the canonical AST node index for {@link RuleValidationGate}.
     *
     * @param cases the {@code CASE} of each extracted group by its alias, for {@link
     *     CaseExpressionWriter}
     * @param tables the table behind each alias of the top-level {@code FROM}; an alias of a subquery
     *     or common table expression maps to an empty name
     */
    public record ExtractionResult(
            ExtractedSqlRules rules,
            Map<String, SqlNode> nodeIndex,
            SqlNode rootNode,
            Map<String, SqlCase> cases,
            Map<String, String> tables) {}

    /** Validates {@code rawSql} against {@code syncedTables} and extracts structured rules. */
    public static ExtractionResult extract(
            String rawSql, List<TableMeta> syncedTables, @Nullable DataSourceType type) {
        if (type == null) {
            SqlDatasetInspector.validateSyntaxAndTables(rawSql, syncedTables);
        } else {
            SqlDatasetInspector.validateSyntaxAndTables(rawSql, syncedTables, type);
        }
        return extractUnchecked(rawSql);
    }

    /** Parses and extracts rules from an already-validated read-only SQL statement. */
    public static ExtractionResult extractUnchecked(String rawSql) {
        SqlNode root = parse(rawSql.strip());
        String sourceHash = fingerprint(root);
        Map<String, SqlNode> nodeIndex = new LinkedHashMap<>();
        nodeIndex.put(sourceHash, root);

        List<CaseRuleGroup> caseGroups = new ArrayList<>();
        Map<String, SqlCase> cases = new LinkedHashMap<>();
        List<FilterRuleCandidate> filters = new ArrayList<>();
        List<JoinRuleCandidate> joins = new ArrayList<>();
        List<MetricFormulaCandidate> metrics = new ArrayList<>();
        List<String> skipped = new ArrayList<>();

        SqlSelect top = topSelect(root);
        if (top == null) {
            skipped.add("顶层语句不是标准 SELECT，未抽取字段规则");
            return new ExtractionResult(
                    new ExtractedSqlRules(sourceHash, caseGroups, filters, joins, metrics, skipped),
                    Map.copyOf(nodeIndex),
                    root,
                    Map.of(),
                    Map.of());
        }

        Map<String, String> aliasToTable = new LinkedHashMap<>();
        collectAliasMap(top.getFrom(), aliasToTable);

        // 1. SELECT list: CASE WHEN groups and aggregate/ratio metric formulas.
        if (top.getSelectList() != null) {
            for (SqlNode item : top.getSelectList()) {
                extractSelectItem(item, caseGroups, cases, metrics, skipped, nodeIndex);
            }
        }

        // 2. FROM clause: equi-joins.
        extractJoins(top.getFrom(), aliasToTable, joins, skipped, nodeIndex);

        // 3. WHERE clause: static business filters (excluding date partition filters).
        if (top.getWhere() != null) {
            extractWherePredicates(top.getWhere(), filters, skipped, nodeIndex);
        }

        return new ExtractionResult(
                new ExtractedSqlRules(sourceHash, caseGroups, filters, joins, metrics, skipped),
                Map.copyOf(nodeIndex),
                root,
                Map.copyOf(cases),
                physicalTables(root, top.getFrom(), aliasToTable));
    }

    /** Canonicalizes a SQL fragment by flattening whitespace, quotes, and keyword casing. */
    public static String canonicalize(String sqlText) {
        if (sqlText == null) {
            return "";
        }
        return sqlText.replace('`', ' ')
                .replace('"', ' ')
                .replaceAll("\\s+", " ")
                .trim()
                .toUpperCase(Locale.ROOT);
    }

    /** Computes the deterministic 16-char SHA-256 fingerprint of a {@link SqlNode}. */
    public static String fingerprint(SqlNode node) {
        return fingerprintText(node.toString());
    }

    /** Computes the deterministic 16-char SHA-256 fingerprint of a SQL text fragment. */
    public static String fingerprintText(String sqlText) {
        return Hashing.sha256(canonicalize(sqlText)).substring(0, 16);
    }

    private static void extractSelectItem(
            SqlNode item,
            List<CaseRuleGroup> caseGroups,
            Map<String, SqlCase> cases,
            List<MetricFormulaCandidate> metrics,
            List<String> skipped,
            Map<String, SqlNode> nodeIndex) {
        String alias = null;
        SqlNode expr = item;
        if (item instanceof SqlBasicCall call
                && call.getKind() == SqlKind.AS
                && call.operandCount() >= 2
                && call.operand(1) instanceof SqlIdentifier id) {
            alias = id.getSimple().toLowerCase(Locale.ROOT);
            expr = call.operand(0);
        }
        if (expr instanceof SqlCase sqlCase) {
            if (alias == null || alias.isBlank()) {
                skipped.add("发现未指定别名的 CASE WHEN 表达式，已跳过");
                return;
            }
            CaseRuleGroup group = buildCaseGroup(alias, sqlCase, nodeIndex);
            if (!group.branches().isEmpty()) {
                caseGroups.add(group);
                cases.putIfAbsent(alias, sqlCase);
            }
            return;
        }
        if (expr instanceof SqlBasicCall call) {
            extractCallMetric(alias, call, metrics, nodeIndex);
        }
    }

    private static void extractCallMetric(
            @Nullable String alias,
            SqlBasicCall call,
            List<MetricFormulaCandidate> metrics,
            Map<String, SqlNode> nodeIndex) {
        if (call.getKind() == SqlKind.DIVIDE && call.operandCount() == 2) {
            String target = alias == null ? "ratio_metric" : alias;
            String fp = fingerprint(call);
            nodeIndex.put(fp, call);
            SqlNode num = call.operand(0);
            SqlNode den = unwrapNullIf(call.operand(1));
            metrics.add(
                    new MetricFormulaCandidate(
                            target, "RATIO", cleanSql(num), cleanSql(den), List.of(), fp));
            return;
        }
        String opName = call.getOperator().getName().toUpperCase(Locale.ROOT);
        if (!Set.of("SUM", "COUNT", "AVG", "MIN", "MAX").contains(opName)) {
            return;
        }
        String target = alias == null ? opName.toLowerCase(Locale.ROOT) + "_metric" : alias;
        String fp = fingerprint(call);
        nodeIndex.put(fp, call);
        SqlLiteral quantifier = call.getFunctionQuantifier();
        String agg =
                "COUNT".equals(opName)
                                && quantifier != null
                                && "DISTINCT".equalsIgnoreCase(quantifier.toString())
                        ? "COUNT_DISTINCT"
                        : opName;
        List<String> inlineFilters = new ArrayList<>();
        if (call.operandCount() >= 1 && call.operand(0) instanceof SqlCase innerCase) {
            for (SqlNode whenNode : innerCase.getWhenOperands()) {
                String wfp = fingerprint(whenNode);
                nodeIndex.put(wfp, whenNode);
                inlineFilters.add(wfp);
            }
        }
        String argSql = call.operandCount() >= 1 ? cleanSql(call.operand(0)) : "*";
        metrics.add(new MetricFormulaCandidate(target, agg, argSql, null, inlineFilters, fp));
    }

    private static CaseRuleGroup buildCaseGroup(
            String targetAlias, SqlCase sqlCase, Map<String, SqlNode> nodeIndex) {
        String groupFp = fingerprint(sqlCase);
        nodeIndex.put(groupFp, sqlCase);
        SqlNode valueOperand = sqlCase.getValueOperand();
        SqlNodeList whenList = sqlCase.getWhenOperands();
        SqlNodeList thenList = sqlCase.getThenOperands();
        List<CaseRuleBranch> branches = new ArrayList<>();
        int count = Math.min(whenList.size(), thenList.size());
        for (int i = 0; i < count; i++) {
            SqlNode whenNode = whenList.get(i);
            SqlNode thenNode = thenList.get(i);
            String condSql =
                    valueOperand == null
                            ? cleanSql(whenNode)
                            : cleanSql(valueOperand) + " = " + cleanSql(whenNode);
            String actionSql = cleanSql(thenNode);
            String branchFp = fingerprintText(condSql + " => " + actionSql);
            nodeIndex.put(branchFp, whenNode);
            branches.add(new CaseRuleBranch(i + 1, condSql, actionSql, branchFp));
        }
        SqlNode elseNode = sqlCase.getElseOperand();
        String elseSql = elseNode == null ? null : cleanSql(elseNode);
        return new CaseRuleGroup(targetAlias, branches, elseSql, groupFp);
    }

    private static void extractJoins(
            @Nullable SqlNode from,
            Map<String, String> aliasToTable,
            List<JoinRuleCandidate> joins,
            List<String> skipped,
            Map<String, SqlNode> nodeIndex) {
        if (!(from instanceof SqlJoin join)) {
            return;
        }
        extractJoins(join.getLeft(), aliasToTable, joins, skipped, nodeIndex);
        extractJoins(join.getRight(), aliasToTable, joins, skipped, nodeIndex);
        SqlNode condition = join.getCondition();
        if (condition == null) {
            return;
        }
        List<SqlNode> conjuncts = new ArrayList<>();
        flattenAnd(condition, conjuncts);
        List<String> leftCols = new ArrayList<>();
        List<String> rightCols = new ArrayList<>();
        String leftTable = null;
        String rightTable = null;
        for (SqlNode pred : conjuncts) {
            if (pred instanceof SqlBasicCall eq
                    && eq.getKind() == SqlKind.EQUALS
                    && eq.operandCount() == 2
                    && eq.operand(0) instanceof SqlIdentifier l
                    && eq.operand(1) instanceof SqlIdentifier r
                    && l.names.size() >= 2
                    && r.names.size() >= 2) {
                String lAlias = l.names.get(0).toLowerCase(Locale.ROOT);
                String rAlias = r.names.get(0).toLowerCase(Locale.ROOT);
                String lTable = aliasToTable.getOrDefault(lAlias, lAlias);
                String rTable = aliasToTable.getOrDefault(rAlias, rAlias);
                if (leftTable == null) {
                    leftTable = lTable;
                    rightTable = rTable;
                }
                leftCols.add(l.names.get(l.names.size() - 1).toLowerCase(Locale.ROOT));
                rightCols.add(r.names.get(r.names.size() - 1).toLowerCase(Locale.ROOT));
            } else {
                skipped.add("跳过非等值 JOIN 条件：" + cleanSql(pred));
            }
        }
        if (leftTable != null && rightTable != null && !leftCols.isEmpty()) {
            String fp = fingerprint(condition);
            nodeIndex.put(fp, condition);
            String jt = join.getJoinType() == null ? "INNER" : join.getJoinType().name();
            joins.add(new JoinRuleCandidate(leftTable, rightTable, leftCols, rightCols, jt, fp));
        }
    }

    private static void extractWherePredicates(
            SqlNode where,
            List<FilterRuleCandidate> filters,
            List<String> skipped,
            Map<String, SqlNode> nodeIndex) {
        List<SqlNode> conjuncts = new ArrayList<>();
        flattenAnd(where, conjuncts);
        for (SqlNode pred : conjuncts) {
            if (!(pred instanceof SqlBasicCall call)) {
                continue;
            }
            SqlKind kind = call.getKind();
            if (kind == SqlKind.IS_NULL || kind == SqlKind.IS_NOT_NULL) {
                if (call.operandCount() == 1 && call.operand(0) instanceof SqlIdentifier id) {
                    addFilter(
                            id,
                            kind == SqlKind.IS_NULL ? "is_null" : "is_not_null",
                            List.of(),
                            call,
                            filters,
                            skipped,
                            nodeIndex);
                }
                continue;
            }
            if (call.operandCount() != 2 || !(call.operand(0) instanceof SqlIdentifier id)) {
                skipped.add("跳过复杂 WHERE 谓词：" + cleanSql(pred));
                continue;
            }
            String op =
                    switch (kind) {
                        case EQUALS -> "eq";
                        case NOT_EQUALS -> "ne";
                        case IN -> "in";
                        case NOT_IN -> "not_in";
                        case GREATER_THAN -> "gt";
                        case GREATER_THAN_OR_EQUAL -> "gte";
                        case LESS_THAN -> "lt";
                        case LESS_THAN_OR_EQUAL -> "lte";
                        default -> null;
                    };
            if (op == null) {
                skipped.add("跳过不支持的 WHERE 运算符：" + kind);
                continue;
            }
            List<String> values = extractLiteralValues(call.operand(1));
            if (values.isEmpty()) {
                skipped.add("跳过非常量 WHERE 条件：" + cleanSql(pred));
                continue;
            }
            addFilter(id, op, values, call, filters, skipped, nodeIndex);
        }
    }

    private static void addFilter(
            SqlIdentifier id,
            String op,
            List<String> values,
            SqlNode node,
            List<FilterRuleCandidate> filters,
            List<String> skipped,
            Map<String, SqlNode> nodeIndex) {
        String alias = id.names.size() >= 2 ? id.names.get(0).toLowerCase(Locale.ROOT) : "";
        String col = id.names.get(id.names.size() - 1).toLowerCase(Locale.ROOT);
        if (PARTITION_COLUMNS.contains(col)) {
            skipped.add("自动跳过日期分区过滤列：" + col);
            return;
        }
        String fp = fingerprint(node);
        nodeIndex.put(fp, node);
        filters.add(new FilterRuleCandidate(alias, col, op, values, fp));
    }

    private static List<String> extractLiteralValues(SqlNode rhs) {
        List<String> out = new ArrayList<>();
        if (rhs instanceof SqlLiteral lit) {
            out.add(stripQuotes(lit.toValue()));
        } else if (negative(rhs)) {
            out.add(cleanSql(rhs).replace(" ", ""));
        } else if (rhs instanceof SqlNodeList list) {
            for (SqlNode item : list) {
                if (item instanceof SqlLiteral lit) {
                    out.add(stripQuotes(lit.toValue()));
                } else if (negative(item)) {
                    out.add(cleanSql(item).replace(" ", ""));
                } else {
                    return List.of();
                }
            }
        }
        return out;
    }

    private static boolean negative(SqlNode n) {
        return n.getKind() == SqlKind.MINUS_PREFIX
                && ((SqlCall) n).operand(0) instanceof SqlNumericLiteral;
    }

    private static String stripQuotes(@Nullable String value) {
        if (value == null) {
            return "";
        }
        return value.strip();
    }

    private static SqlNode unwrapNullIf(SqlNode node) {
        if (node instanceof SqlBasicCall call
                && "NULLIF".equalsIgnoreCase(call.getOperator().getName())
                && call.operandCount() >= 1) {
            return call.operand(0);
        }
        return node;
    }

    private static void collectAliasMap(@Nullable SqlNode from, Map<String, String> out) {
        if (from == null) {
            return;
        }
        if (from instanceof SqlJoin join) {
            collectAliasMap(join.getLeft(), out);
            collectAliasMap(join.getRight(), out);
        } else if (from instanceof SqlBasicCall call
                && call.getKind() == SqlKind.AS
                && call.operandCount() >= 2
                && call.operand(0) instanceof SqlIdentifier tableId
                && call.operand(1) instanceof SqlIdentifier aliasId) {
            out.put(
                    aliasId.getSimple().toLowerCase(Locale.ROOT),
                    String.join(".", tableId.names).toLowerCase(Locale.ROOT));
        } else if (from instanceof SqlIdentifier tableId) {
            String full = String.join(".", tableId.names).toLowerCase(Locale.ROOT);
            String simple = tableId.names.get(tableId.names.size() - 1).toLowerCase(Locale.ROOT);
            out.put(simple, full);
        }
    }

    /** 子查询和 CTE 的别名对应空名称，避免把它们的列当成同名物理表的列。 */
    private static Map<String, String> physicalTables(
            SqlNode root, @Nullable SqlNode from, Map<String, String> aliasToTable) {
        Map<String, String> out = new LinkedHashMap<>(aliasToTable);
        Set<String> derived = new HashSet<>();
        SqlNode query = root instanceof SqlOrderBy ob ? ob.query : root;
        if (query instanceof SqlWith with) {
            for (SqlNode item : with.withList) {
                derived.add(((SqlWithItem) item).name.getSimple().toLowerCase(Locale.ROOT));
            }
        }
        out.replaceAll((alias, table) -> derived.contains(table) ? "" : table);
        subqueryAliases(from, out);
        return Map.copyOf(out);
    }

    private static void subqueryAliases(@Nullable SqlNode from, Map<String, String> out) {
        if (from instanceof SqlJoin join) {
            subqueryAliases(join.getLeft(), out);
            subqueryAliases(join.getRight(), out);
        } else if (from instanceof SqlBasicCall call
                && call.getKind() == SqlKind.AS
                && !(call.operand(0) instanceof SqlIdentifier)
                && call.operand(1) instanceof SqlIdentifier alias) {
            out.put(alias.getSimple().toLowerCase(Locale.ROOT), "");
        }
    }

    private static void flattenAnd(SqlNode node, List<SqlNode> out) {
        if (node instanceof SqlBasicCall call && call.getKind() == SqlKind.AND) {
            for (SqlNode op : call.getOperandList()) {
                flattenAnd(op, out);
            }
        } else {
            out.add(node);
        }
    }

    private static String cleanSql(SqlNode node) {
        return node.toString().replace("`", "").replaceAll("\\s+", " ").trim();
    }

    private static SqlNode parse(String sql) {
        try {
            SqlNodeList list = SqlParser.create(sql, PARSER).parseStmtList();
            return list.get(0);
        } catch (SqlParseException e) {
            throw new IllegalArgumentException("无法解析 SQL：" + e.getMessage(), e);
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
}
