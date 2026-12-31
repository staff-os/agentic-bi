package io.staffos.datasource;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.mask.MaskPattern;
import io.staffos.datasource.DataSourceRecord.Status;
import io.staffos.datasource.crypto.SecretCipher;
import io.staffos.datasource.jdbc.ConnectionPools;
import io.staffos.datasource.jdbc.ConnectionTester;
import io.staffos.datasource.jdbc.ErrorClassifier;
import io.staffos.datasource.jdbc.JdbcUrls;
import io.staffos.datasource.jdbc.JoinAudit;
import io.staffos.datasource.jdbc.KeyMetadata;
import io.staffos.datasource.jdbc.MetadataReader;
import io.staffos.datasource.jdbc.PreviewReader;
import io.staffos.datasource.jdbc.SqlDatasetInspector;
import io.staffos.datasource.jdbc.TableProfiler;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;

/**
 * Creates, changes, tests and removes data sources, keeps their connection pools in step, and syncs
 * their tables. A source is only saved after its connection test passes, and passwords never leave
 * this class unencrypted except toward the driver.
 */
public final class DataSourceService implements AutoCloseable {
    private static final int JOIN_SAMPLE_ROWS = 100_000;
    private static final Duration PROFILE_TIMEOUT = Duration.ofSeconds(30);
    private static final Pattern KEY = Pattern.compile("^[a-z][a-z0-9_]{1,39}$");
    private static final int MAX_NAME = 64;
    private static final int MAX_DESCRIPTION = 500;
    private static final System.Logger LOG = System.getLogger(DataSourceService.class.getName());

    /**
     * Deployment options.
     *
     * @param allowEmbedded offer the H2 in-memory type (development and tests only)
     * @param maxTables most tables a sync reads
     * @param previewRows rows a preview shows
     * @param previewTimeout how long a preview may run
     */
    public record Options(
            boolean allowEmbedded, int maxTables, int previewRows, Duration previewTimeout) {
        public static Options defaults() {
            return new Options(false, 5_000, 50, Duration.ofSeconds(15));
        }
    }

    /**
     * A source configured by the deployment, with its own pool.
     *
     * @param key data source key
     * @param name display name
     * @param description description
     * @param type connector type, from the JDBC URL
     * @param pool the configured pool
     */
    public record BuiltIn(
            String key, String name, String description, DataSourceType type, DataSource pool) {}

    /** Who reads from a data source; provided by the semantic layer. */
    @FunctionalInterface
    public interface UsageLookup {
        List<Usage> of(String key);

        /** The users a tenant may know of: shared ones and its own. */
        default List<Usage> of(String key, String tenant) {
            return of(key);
        }
    }

    private final DataSourceStore store;
    private final SecretCipher cipher;
    private final ConnectionTester tester;
    private final ConnectionPools pools;
    private final UsageLookup usage;
    private final Options options;
    private final Clock clock;
    private java.util.function.Function<String, DataSource> filePool;

    public void filePool(java.util.function.Function<String, DataSource> loader) {
        this.filePool = loader;
    }

    public void registerFile(
            String tenant, String user, String key, String displayName, String token) {
        registerFile(tenant, user, key, displayName, token, "上传文件快照");
    }

    public void registerFile(
            String tenant,
            String user,
            String key,
            String displayName,
            String token,
            String description) {
        if (!KEY.matcher(key).matches()) {
            throw invalid("key", "请用小写字母开头，标识限 2–40 个小写字母、数字或下划线");
        }
        if (store.find(key).isPresent()) {
            throw new BiException(ErrorCode.CONFLICT, "数据源标识已使用");
        }
        Instant now = clock.instant();
        store.insert(
                new DataSourceRecord(
                        key,
                        tenant,
                        name(displayName),
                        description,
                        DataSourceType.FILE,
                        new ConnectionSettings(
                                null, null, token, null, null, null, null, null, Map.of()),
                        null,
                        false,
                        Status.OK,
                        null,
                        null,
                        user,
                        now,
                        user,
                        now,
                        1));
    }

    private final Map<String, BuiltIn> builtIns = new HashMap<>();

    public DataSourceService(
            DataSourceStore store,
            SecretCipher cipher,
            ConnectionTester tester,
            ConnectionPools pools,
            UsageLookup usage,
            Options options,
            Clock clock) {
        this.store = store;
        this.cipher = cipher;
        this.tester = tester;
        this.pools = pools;
        this.usage = usage;
        this.options = options;
        this.clock = clock;
    }

    /** Types offered on the type picker, available or not. */
    public List<DataSourceType> types() {
        return Arrays.stream(DataSourceType.values())
                .filter(t -> t != DataSourceType.H2 || options.allowEmbedded())
                .toList();
    }

    /** Whether the platform can connect to the type now, given the drivers it has. */
    public boolean connects(DataSourceType type) {
        return tester.supports(type);
    }

    /** Registers a deployment-configured source, creating its record on first start. */
    public synchronized void registerBuiltIn(BuiltIn b) {
        builtIns.put(b.key(), b);
        if (store.find(b.key()).isEmpty()) {
            Instant now = clock.instant();
            store.insert(
                    new DataSourceRecord(
                            b.key(),
                            DataSourceRecord.ALL_TENANTS,
                            b.name(),
                            b.description(),
                            b.type(),
                            new ConnectionSettings(
                                    null, null, null, null, null, null, null, null, Map.of()),
                            null,
                            true,
                            Status.UNTESTED,
                            null,
                            null,
                            "system",
                            now,
                            "system",
                            now,
                            1));
        }
    }

    public List<DataSourceRecord> list(String tenant) {
        return store.list(tenant);
    }

    public DataSourceRecord get(String tenant, String key) {
        return store.find(key)
                .filter(r -> visible(r, tenant))
                .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "数据源 " + key + " 不存在"));
    }

    public List<Usage> usage(String tenant, String key) {
        get(tenant, key);
        return usage.of(key, tenant);
    }

    /**
     * Tests settings before they are saved. On an edit form the password may be left empty: the
     * stored one of {@code existingKey} is used then, unless the form points to another server or
     * account.
     */
    public TestResult testDraft(String tenant, DataSourceDraft d, String existingKey) {
        DataSourceType type = requireType(d.type());
        ConnectionSettings s = settings(type, d.settings());
        String given = d.password();
        String password = given == null ? "" : given;
        if (password.isEmpty() && existingKey != null) {
            password = storedPassword(get(tenant, existingKey), s);
        }
        return tester.test(type, s, password);
    }

    /** Creates a source; its connection must test successfully. Its tables are synced right away. */
    public DataSourceRecord create(String tenant, String user, DataSourceDraft d) {
        String rawKey = d.key();
        String key = rawKey == null ? "" : rawKey.strip();
        if (!KEY.matcher(key).matches()) {
            throw invalid("key", "标识需以小写字母开头，只含小写字母、数字和下划线，2 到 40 位");
        }
        if (store.find(key).isPresent() || builtIns.containsKey(key)) {
            throw new BiException(
                    ErrorCode.CONFLICT, "标识 " + key + " 已被使用", Map.of("field", "key"));
        }
        DataSourceType type = requireType(d.type());
        ConnectionSettings s = settings(type, d.settings());
        String given = d.password();
        String password = given == null ? "" : given;
        TestResult test = requirePassing(tester.test(type, s, password));
        Instant now = clock.instant();
        DataSourceRecord r =
                new DataSourceRecord(
                        key,
                        tenant,
                        name(d.name()),
                        description(d.description()),
                        type,
                        s,
                        cipher.encrypt(password),
                        false,
                        Status.OK,
                        test,
                        null,
                        user,
                        now,
                        user,
                        now,
                        1);
        store.insert(r);
        syncQuietly(r);
        return get(tenant, key);
    }

    /**
     * Changes a source. Connection changes are tested before they are saved, and when the source now
     * points somewhere else its tables are synced again.
     */
    public DataSourceRecord update(
            String tenant, String user, String key, DataSourceDraft d, long expectedVersion) {
        DataSourceRecord old = get(tenant, key);
        requireEditable(old);
        if (old.type() == DataSourceType.FILE) {
            throw invalid("type", "文件快照不可修改，请重新导入");
        }
        if (d.type() != null && d.type() != old.type()) {
            throw invalid("type", "数据源类型创建后不能修改；请新建一个数据源");
        }
        ConnectionSettings s = settings(old.type(), d.settings());
        String given = d.password();
        boolean newPassword = given != null && !given.isEmpty();
        String password = newPassword ? given : storedPassword(old, s);
        boolean connectionChanged = newPassword || !s.equals(old.settings());
        TestResult test = old.lastTest();
        Status status = old.status();
        if (connectionChanged) {
            test = requirePassing(tester.test(old.type(), s, password));
            status = Status.OK;
        }
        DataSourceRecord r =
                new DataSourceRecord(
                        key,
                        old.tenant(),
                        name(d.name()),
                        description(d.description()),
                        old.type(),
                        s,
                        newPassword ? cipher.encrypt(password) : old.secret(),
                        false,
                        status,
                        test,
                        old.lastSync(),
                        old.createdBy(),
                        old.createdAt(),
                        user,
                        clock.instant(),
                        expectedVersion + 1);
        if (!store.update(r, expectedVersion)) {
            throw new BiException(
                    ErrorCode.CONFLICT,
                    "数据源已被他人修改，请刷新后重试",
                    Map.of("currentVersion", get(tenant, key).version()));
        }
        if (connectionChanged) {
            pool(key);
            if (!s.sameTarget(old.settings())) {
                syncQuietly(r);
            }
        }
        return get(tenant, key);
    }

    /** Removes a source nothing reads from. */
    public void delete(String tenant, String key) {
        DataSourceRecord r = get(tenant, key);
        if (r.builtIn()) {
            throw new BiException(ErrorCode.CONFLICT, "内置数据源由部署配置管理，不能在界面删除");
        }
        List<Usage> users = usage.of(key);
        if (!users.isEmpty()) {
            throw new BiException(
                    ErrorCode.CONFLICT,
                    "仍有 " + users.size() + " 个数据集在使用该数据源，请先解除引用",
                    Map.of("usages", usage.of(key, tenant).stream().map(Usage::name).toList()));
        }
        store.delete(key);
        pools.remove(key);
    }

    /** Tests a saved source and records the outcome. */
    public TestResult test(String tenant, String key) {
        DataSourceRecord r = get(tenant, key);
        TestResult result;
        if (r.builtIn()) {
            result = tester.test(builtIn(key).pool(), Duration.ofSeconds(15));
        } else if (r.type() == DataSourceType.FILE) {
            result = tester.test(pool(key).orElseThrow(), Duration.ofSeconds(15));
        } else {
            result = tester.test(r.type(), r.settings(), secret(r));
        }
        store.saveTest(key, result);
        return result;
    }

    /** Reads the source's tables and columns again, and reports what changed. */
    public SyncSummary sync(String tenant, String key) {
        return sync(get(tenant, key));
    }

    public List<TableMeta> tables(String tenant, String key) {
        get(tenant, key);
        return store.tables(key);
    }

    public TableMeta table(String tenant, String key, String schema, String name) {
        get(tenant, key);
        return store.table(key, schema, name)
                .orElseThrow(
                        () -> new BiException(ErrorCode.NOT_FOUND, "表 " + name + " 不存在，请先同步元数据"));
    }

    /**
     * The first rows of a synced table.
     *
     * @param masked lower-case column names whose values the user may not read
     */
    public TablePreview preview(
            String tenant, String key, String schema, String name, Set<String> masked) {
        TableMeta t = table(tenant, key, schema, name);
        try (Connection c = connection(get(tenant, key))) {
            return PreviewReader.read(
                    c, t, options.previewRows(), options.previewTimeout(), masked);
        } catch (SQLException e) {
            throw new BiException(
                    ErrorCode.INVALID_QUERY,
                    "预览失败：" + ErrorClassifier.classify(e).label() + "（" + e.getMessage() + "）",
                    e);
        }
    }

    /**
     * Checks whether joining {@code lookup} to {@code base} on the given column pairs can repeat or
     * drop base rows. Both tables must be synced. A probe that fails or times out gives an incomplete
     * result instead of an error.
     */
    public JoinCheck checkJoin(
            String tenant,
            String key,
            String base,
            String lookup,
            List<String> baseColumns,
            List<String> lookupColumns) {
        if (baseColumns.isEmpty() || baseColumns.size() != lookupColumns.size()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "关联键需要成对给出");
        }
        requireColumns(tenant, key, base, baseColumns);
        requireColumns(tenant, key, lookup, lookupColumns);
        try (Connection c = connection(get(tenant, key))) {
            return TableProfiler.checkJoin(
                    c, base, lookup, baseColumns, lookupColumns, JOIN_SAMPLE_ROWS, PROFILE_TIMEOUT);
        } catch (SQLException e) {
            return new JoinCheck(
                    false,
                    false,
                    List.of(),
                    0,
                    0,
                    ErrorClassifier.classify(e).label()
                            + "："
                            + Objects.toString(e.getMessage(), ""));
        }
    }

    /** 只能读取该租户已同步的表。拿不到实时元数据时禁止标记为可采用。 */
    public KeyMetadata keys(String tenant, String key, TableMeta t) {
        var source = get(tenant, key);
        if (!table(tenant, key, t.schema(), t.name()).equals(t)) {
            return KeyMetadata.unknown();
        }
        try (Connection c = connection(source)) {
            return KeyMetadata.read(c, source.type(), t);
        } catch (SQLException | UnsupportedOperationException e) {
            return KeyMetadata.unknown();
        }
    }

    /** 限定键数、样本和单条语句耗时，失败时不返回底层数据库报错。 */
    public JoinCheck inspectJoin(
            String tenant,
            String key,
            String base,
            String lookup,
            List<String> left,
            List<String> right) {
        return inspectJoin(tenant, key, base, lookup, left, right, false);
    }

    /** 只在复核已采用的自动关联时要求覆盖整表。 */
    public JoinCheck inspectJoin(
            String tenant,
            String key,
            String base,
            String lookup,
            List<String> left,
            List<String> right,
            boolean requireComplete) {
        if (left.isEmpty() || left.size() > 8 || left.size() != right.size()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "候选关联需要 1–8 对键");
        }
        requireColumns(tenant, key, base, left);
        requireColumns(tenant, key, lookup, right);
        try (Connection c = connection(get(tenant, key))) {
            return TableProfiler.inspect(c, base, lookup, left, right, requireComplete);
        } catch (SQLException e) {
            return new JoinCheck(false, false, List.of(), 0, 0, "检查未完成");
        }
    }

    /** 仅由受权复核入口传入已同步的键与度量。失败时不暴露驱动消息。 */
    public Optional<JoinAudit> auditJoin(
            String tenant,
            DataSourceRecord expected,
            String base,
            String lookup,
            List<String> left,
            List<String> right,
            List<String> primary,
            List<String> measures) {
        String key = expected.key();
        if (!get(tenant, key).equals(expected)
                || left.isEmpty()
                || left.size() > 8
                || left.size() != right.size()) {
            return Optional.empty();
        }
        requireColumns(tenant, key, base, left);
        requireColumns(tenant, key, base, primary);
        requireColumns(tenant, key, base, measures);
        requireColumns(tenant, key, lookup, right);
        try (Connection c = connection(expected)) {
            var result =
                    JoinAudit.read(
                            c, base, lookup, left, right, primary, measures, PROFILE_TIMEOUT);
            return get(tenant, key).equals(expected) ? Optional.of(result) : Optional.empty();
        } catch (SQLException | ArithmeticException e) {
            return Optional.empty();
        }
    }

    /** Checks a join from a validated SQL dataset base query to a synced lookup table. */
    public JoinCheck checkJoinSql(
            String tenant,
            String key,
            String baseSql,
            String lookup,
            List<String> baseColumns,
            List<String> lookupColumns) {
        if (baseColumns.isEmpty() || baseColumns.size() != lookupColumns.size()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "关联键需要成对给出");
        }
        DataSourceRecord source = get(tenant, key);
        SqlDatasetInspector.validateSyntaxAndTables(
                baseSql, store.tables(source.key()), source.type());
        requireColumns(tenant, key, lookup, lookupColumns);
        try (Connection c = connection(source)) {
            Set<String> validBaseCols = SqlDatasetInspector.columns(c, baseSql);
            for (String col : baseColumns) {
                if (col == null
                        || !validBaseCols.contains(col.toLowerCase(java.util.Locale.ROOT))) {
                    throw new BiException(
                            ErrorCode.INVALID_REQUEST, "关联键字段「" + col + "」不在 SQL 结果列中");
                }
            }
            return TableProfiler.checkJoinSql(
                    c,
                    baseSql.strip(),
                    lookup,
                    baseColumns,
                    lookupColumns,
                    JOIN_SAMPLE_ROWS,
                    PROFILE_TIMEOUT);
        } catch (SQLException e) {
            return new JoinCheck(
                    false,
                    false,
                    List.of(),
                    0,
                    0,
                    ErrorClassifier.classify(e).label()
                            + "："
                            + Objects.toString(e.getMessage(), ""));
        }
    }

    /**
     * Validates a custom SQL dataset query against the data source's synced tables and probes up to
     * 20 rows on a read-only connection to inspect result columns and sample values.
     */
    public SqlDatasetCheck checkSql(String tenant, String key, String sql) {
        DataSourceRecord source = get(tenant, key);
        List<TableMeta> synced = store.tables(source.key());
        try (Connection c = connection(source)) {
            return SqlDatasetInspector.inspect(c, sql, synced, source.type());
        } catch (SQLException e) {
            throw new BiException(
                    ErrorCode.INVALID_REQUEST,
                    "SQL 执行检查失败："
                            + ErrorClassifier.classify(e).label()
                            + "（"
                            + e.getMessage()
                            + "）",
                    Map.of("field", "sql"));
        }
    }

    /**
     * What a published SQL dataset's query gives now, without reading rows.
     *
     * @param columns lower-case result column names; empty when unknown
     * @param problem why the query no longer runs; null when it does, or when that could not be
     *     decided because the source did not answer
     */
    public record SqlShape(Set<String> columns, @Nullable String problem) {}

    /** Checks a published SQL dataset's query against the synced tables and the source itself. */
    public SqlShape sqlShape(String tenant, String key, String sql) {
        DataSourceRecord source = get(tenant, key);
        try {
            SqlDatasetInspector.validateSyntaxAndTables(
                    sql, store.tables(source.key()), source.type());
        } catch (BiException e) {
            // With the table list cut short, a table that is not listed may still exist.
            SyncSummary last = source.lastSync();
            return new SqlShape(Set.of(), last != null && last.truncated() ? null : e.getMessage());
        }
        try (Connection c = connection(source)) {
            return new SqlShape(SqlDatasetInspector.columns(c, sql), null);
        } catch (SQLException e) {
            return new SqlShape(
                    Set.of(),
                    ErrorClassifier.brokenStatement(e) ? "SQL 无法执行，引用的列可能已删除或改名，或账号失去了权限" : null);
        }
    }

    /** The most frequent values of a synced column, at most {@code limit}. */
    public List<ValueCount> distinctValues(
            String tenant, String key, String table, String column, int limit) {
        requireColumns(tenant, key, table, List.of(column));
        try (Connection c = connection(get(tenant, key))) {
            return TableProfiler.distinctValues(c, table, column, limit, PROFILE_TIMEOUT);
        } catch (SQLException e) {
            throw new BiException(
                    ErrorCode.INVALID_QUERY,
                    "采集取值失败：" + ErrorClassifier.classify(e).label() + "（" + e.getMessage() + "）",
                    e);
        }
    }

    /**
     * Runs a select that platform code built from synced identifiers (never user-typed SQL) on a
     * read-only connection, returning at most the preview row limit.
     *
     * @param masked lower-case column labels whose values the user may see only masked, with how
     */
    public TablePreview select(
            String tenant,
            String key,
            String sql,
            List<Object> params,
            Map<String, MaskPattern> masked) {
        return select(tenant, key, sql, params, masked, options.previewRows());
    }

    /** {@link #select(String, String, String, List, Map)} reading at most {@code maxRows} rows. */
    public TablePreview select(
            String tenant,
            String key,
            String sql,
            List<Object> params,
            Map<String, MaskPattern> masked,
            int maxRows) {
        try (Connection c = connection(get(tenant, key))) {
            return PreviewReader.query(c, sql, params, maxRows, options.previewTimeout(), masked);
        } catch (SQLException e) {
            throw new BiException(
                    ErrorCode.INVALID_QUERY,
                    "预览失败：" + ErrorClassifier.classify(e).label() + "（" + e.getMessage() + "）",
                    e);
        }
    }

    private void requireColumns(String tenant, String key, String table, List<String> columns) {
        TableMeta t =
                store.tables(get(tenant, key).key()).stream()
                        .filter(x -> x.name().equalsIgnoreCase(table))
                        .findFirst()
                        .orElseThrow(() ->
                                new BiException(
                                        ErrorCode.NOT_FOUND, "表 " + table + " 不存在，请先同步元数据"));
        for (String col : columns) {
            if (t.columns().stream().noneMatch(x -> x.name().equalsIgnoreCase(col))) {
                throw new BiException(ErrorCode.NOT_FOUND, "表 " + table + " 没有列 " + col);
            }
        }
    }

    /**
     * The pool queries use for a source, if it has one. The saved record is read every time, so a
     * connection changed or removed on another node takes effect with the next query here.
     */
    public Optional<DataSource> pool(String key) {
        if (key.startsWith("upload:") && filePool != null) {
            return Optional.of(filePool.apply(key));
        }
        BuiltIn b = builtIns.get(key);
        if (b != null) {
            return Optional.of(b.pool());
        }
        Optional<DataSourceRecord> r = store.find(key);
        if (r.isEmpty() || r.get().builtIn()) {
            pools.remove(key);
            return Optional.empty();
        }
        DataSourceRecord rec = r.get();
        if (rec.type() == DataSourceType.FILE) {
            return Optional.of(filePool.apply(rec.settings().database()));
        }
        var target = new ConnectionPools.Target(rec.type(), rec.settings(), rec.secret());
        return Optional.of(pools.get(key, target, () -> secret(rec)));
    }

    @Override
    public void close() {
        pools.close();
        tester.close();
    }

    private SyncSummary sync(DataSourceRecord r) {
        long start = System.nanoTime();
        MetadataReader.Snapshot snap;
        try (Connection c = connection(r)) {
            snap = MetadataReader.read(c, r.type(), r.settings(), options.maxTables());
        } catch (SQLException e) {
            ErrorKind kind = ErrorClassifier.classify(e);
            throw new BiException(
                    ErrorCode.INVALID_QUERY,
                    "同步失败：" + kind.label() + "。" + kind.hint(),
                    Map.of("kind", kind.name(), "detail", String.valueOf(e.getMessage())));
        }
        List<TableMeta> before = store.tables(r.key());
        List<TableChange> changes = TableChange.between(before, snap.tables());
        SyncSummary last = r.lastSync();
        Instant now = clock.instant();
        // The first sync is the baseline: everything is new, which is not worth listing.
        boolean differs = last != null && !before.isEmpty() && !changes.isEmpty();
        SyncSummary s =
                new SyncSummary(
                        now,
                        snap.tables().size(),
                        snap.tables().stream().mapToInt(t -> t.columns().size()).sum(),
                        count(changes, TableChange.Kind.ADDED),
                        count(changes, TableChange.Kind.REMOVED),
                        count(changes, TableChange.Kind.CHANGED),
                        snap.truncated(),
                        (System.nanoTime() - start) / 1_000_000,
                        differs ? now : last == null ? null : last.changedAt(),
                        differs ? changes : last == null ? List.of() : last.changes());
        store.replaceTables(r.key(), new ArrayList<>(snap.tables()), s);
        return s;
    }

    private static int count(List<TableChange> changes, TableChange.Kind kind) {
        return (int) changes.stream().filter(c -> c.kind() == kind).count();
    }

    private void syncQuietly(DataSourceRecord r) {
        try {
            sync(r);
        } catch (BiException e) {
            // The source is saved; its detail page shows that no tables are synced and offers a
            // retry.
            LOG.log(
                    System.Logger.Level.WARNING,
                    "Metadata sync of {0} failed: {1}",
                    r.key(),
                    e.getMessage());
        }
    }

    private Connection connection(DataSourceRecord r) throws SQLException {
        DataSource ds =
                pool(r.key())
                        .orElseThrow(() ->
                                new BiException(ErrorCode.NOT_FOUND, "数据源 " + r.key() + " 没有可用连接"));
        Connection c = ds.getConnection();
        try {
            c.setReadOnly(true);
            return c;
        } catch (SQLException | RuntimeException e) {
            try {
                c.close();
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    /**
     * The stored password for settings sent without one. It is only ever sent to the server and
     * account it was saved for, so nobody can read it by pointing the source at a server of theirs.
     */
    private String storedPassword(DataSourceRecord r, ConnectionSettings s) {
        String stored = secret(r);
        if (!stored.isEmpty() && !s.sameAccount(r.settings())) {
            throw invalid("password", "主机、端口或用户名已修改，请重新输入密码");
        }
        return stored;
    }

    private String secret(DataSourceRecord r) {
        String stored = r.secret();
        return stored == null ? "" : cipher.decrypt(stored);
    }

    private BuiltIn builtIn(String key) {
        BuiltIn b = builtIns.get(key);
        if (b == null) {
            throw new BiException(ErrorCode.NOT_FOUND, "内置数据源 " + key + " 未在本部署中配置");
        }
        return b;
    }

    private DataSourceType requireType(DataSourceType type) {
        if (type == null) {
            throw invalid("type", "请选择数据源类型");
        }
        if (type == DataSourceType.FILE) {
            throw invalid("type", "请上传文件");
        }
        if (type.needsDriver() && !connects(type)) {
            throw invalid("type", type.label() + " 驱动尚未安装，请联系平台管理员");
        }
        if (!type.available() || (type == DataSourceType.H2 && !options.allowEmbedded())) {
            throw invalid("type", type.label() + " 暂不支持，敬请期待");
        }
        return type;
    }

    private static ConnectionSettings settings(DataSourceType type, ConnectionSettings s) {
        if (s == null) {
            throw invalid("settings", "请填写连接信息");
        }
        ConnectionSettings full = s.withDefaults(type);
        JdbcUrls.validate(type, full);
        return full;
    }

    private static TestResult requirePassing(TestResult t) {
        if (!t.ok()) {
            Map<String, Object> details = new HashMap<>();
            details.put("kind", Objects.requireNonNull(t.kind()).name());
            details.put("title", t.title());
            details.put("hint", t.hint());
            details.put("detail", t.detail());
            throw new BiException(
                    ErrorCode.INVALID_REQUEST, "连接测试未通过：" + t.title() + "。" + t.hint(), details);
        }
        return t;
    }

    private static void requireEditable(DataSourceRecord r) {
        if (r.builtIn()) {
            throw new BiException(ErrorCode.CONFLICT, "内置数据源由部署配置管理，不能在界面修改");
        }
    }

    private static String name(String name) {
        String n = name == null ? "" : name.strip();
        if (n.isEmpty() || n.length() > MAX_NAME) {
            throw invalid("name", "请填写名称（最长 64 个字符）");
        }
        return n;
    }

    private static String description(String d) {
        if (d == null || d.isBlank()) {
            return null;
        }
        String t = d.strip();
        if (t.length() > MAX_DESCRIPTION) {
            throw invalid("description", "描述最长 500 个字符");
        }
        return t;
    }

    private static boolean visible(DataSourceRecord r, String tenant) {
        return r.tenant().equals(tenant) || DataSourceRecord.ALL_TENANTS.equals(r.tenant());
    }

    private static BiException invalid(String field, String message) {
        return new BiException(ErrorCode.INVALID_REQUEST, message, Map.of("field", field));
    }
}
