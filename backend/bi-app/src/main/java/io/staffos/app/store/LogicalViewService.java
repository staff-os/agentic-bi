package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.semantic.model.LogicalView;
import io.staffos.semantic.model.LogicalView.ViewColumn;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 独立可复用逻辑视图服务：持久化至元库并原子同步至租户隔离的语义快照。 */
@Service
public class LogicalViewService {
    private static final Pattern SAFE_KEY = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,99}");
    private static final Pattern FORBIDDEN_SQL =
            Pattern.compile(
                    "\\b(INSERT|UPDATE|DELETE|DROP|ALTER|TRUNCATE|CREATE|MERGE|GRANT|REVOKE|EXEC|CALL)\\b",
                    Pattern.CASE_INSENSITIVE);

    private final SemanticRepository semantics;
    private final JdbcClient jdbc;
    private final JsonMapper json;

    public LogicalViewService(SemanticRepository semantics, JdbcClient jdbc, JsonMapper json) {
        this.semantics = semantics;
        this.jdbc = jdbc;
        this.json = json;
    }

    public record LogicalViewRequest(
            String key,
            String name,
            @Nullable String description,
            String domain,
            String dataSource,
            String sql,
            List<ViewColumn> columns,
            @Nullable Long expectedRevision) {
        public LogicalViewRequest {
            columns = columns == null ? List.of() : List.copyOf(columns);
        }
    }

    public List<LogicalView> list(Scope scope) {
        SemanticModel m = semantics.current(scope);
        boolean canSeeSql = isSteward(scope);
        return m.logicalViews().stream()
                .filter(v -> SemanticSearch.visible(m, v.domain(), scope))
                .sorted(Comparator.comparing(LogicalView::key))
                .map(v -> canSeeSql ? v : redactSql(v))
                .toList();
    }

    public LogicalView get(Scope scope, String key) {
        SemanticModel m = semantics.current(scope);
        LogicalView view =
                m.logicalView(key)
                        .filter(v -> SemanticSearch.visible(m, v.domain(), scope))
                        .orElseThrow(
                                () -> new BiException(ErrorCode.NOT_FOUND, "逻辑视图不存在或无权访问：" + key));
        return isSteward(scope) ? view : redactSql(view);
    }

    /** 原子批量导入逻辑视图：先全量校验，再在同一事务中落库并一次性刷新语义快照，避免部分生效。 */
    @Transactional
    public int applyBatch(Scope scope, List<LogicalViewRequest> requests) {
        if (requests.isEmpty()) {
            return 0;
        }
        SemanticModel tenantModel = semantics.current(scope);
        SemanticModel rawModel = semantics.current();
        List<LogicalView> toSave = new ArrayList<>();
        List<Boolean> isUpdate = new ArrayList<>();
        for (LogicalViewRequest req : requests) {
            validate(req, tenantModel);
            var existingOpt = tenantModel.logicalView(req.key());
            if (existingOpt.isPresent()) {
                LogicalView existing = existingOpt.get();
                toSave.add(
                        new LogicalView(
                                req.key(),
                                req.name().strip(),
                                req.description(),
                                req.domain(),
                                req.dataSource(),
                                normalizeSql(req.sql()),
                                req.columns(),
                                existing.owner().isBlank() ? scope.userId() : existing.owner(),
                                existing.revision() + 1));
                isUpdate.add(true);
            } else {
                if (rawModel.logicalView(req.key()).isPresent()) {
                    throw new BiException(ErrorCode.CONFLICT, "逻辑视图标识已存在或已被占用：" + req.key());
                }
                toSave.add(
                        new LogicalView(
                                req.key(),
                                req.name().strip(),
                                req.description(),
                                req.domain(),
                                req.dataSource(),
                                normalizeSql(req.sql()),
                                req.columns(),
                                scope.userId(),
                                1L));
                isUpdate.add(false);
            }
        }
        for (int i = 0; i < toSave.size(); i++) {
            LogicalView view = toSave.get(i);
            if (isUpdate.get(i)) {
                int rows =
                        jdbc.sql(
                                        """
                                        UPDATE logical_view
                                        SET name = ?, description = ?, domain = ?, data_source = ?,
                                            sql_content = ?, columns_json = ?, lock_version = ?, updated_at = CURRENT_TIMESTAMP
                                        WHERE tenant = ? AND view_key = ? AND lock_version = ?
                                        """)
                                .params(
                                        view.name(),
                                        view.description(),
                                        view.domain(),
                                        view.dataSource(),
                                        view.sql(),
                                        json.writeValueAsString(view.columns()),
                                        view.revision(),
                                        scope.tenant(),
                                        view.key(),
                                        view.revision() - 1)
                                .update();
                if (rows == 0) {
                    throw new BiException(ErrorCode.CONFLICT, "逻辑视图已被其他人修改或无权更新：" + view.key());
                }
            } else {
                jdbc.sql(
                                """
                                INSERT INTO logical_view
                                (tenant, view_key, name, description, domain, data_source, sql_content, columns_json, owner, lock_version)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                """)
                        .params(
                                scope.tenant(),
                                view.key(),
                                view.name(),
                                view.description(),
                                view.domain(),
                                view.dataSource(),
                                view.sql(),
                                json.writeValueAsString(view.columns()),
                                view.owner(),
                                view.revision())
                        .update();
            }
        }
        semantics.update(b -> {
            for (LogicalView view : toSave) {
                put(b, view, scope.tenant());
            }
            return b;
        });
        return toSave.size();
    }

    @Transactional
    public LogicalView create(Scope scope, LogicalViewRequest req) {
        SemanticModel current = semantics.current(scope);
        validate(req, current);
        if (semantics.current().logicalView(req.key()).isPresent()) {
            throw new BiException(ErrorCode.CONFLICT, "逻辑视图标识已存在或已被占用：" + req.key());
        }
        LogicalView view =
                new LogicalView(
                        req.key(),
                        req.name().strip(),
                        req.description(),
                        req.domain(),
                        req.dataSource(),
                        normalizeSql(req.sql()),
                        req.columns(),
                        scope.userId(),
                        1L);
        jdbc.sql(
                        """
                        INSERT INTO logical_view
                        (tenant, view_key, name, description, domain, data_source, sql_content, columns_json, owner, lock_version)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(
                        scope.tenant(),
                        view.key(),
                        view.name(),
                        view.description(),
                        view.domain(),
                        view.dataSource(),
                        view.sql(),
                        json.writeValueAsString(view.columns()),
                        view.owner(),
                        view.revision())
                .update();
        semantics.update(b -> put(b, view, scope.tenant()));
        return view;
    }

    @Transactional
    public LogicalView update(Scope scope, String key, LogicalViewRequest req) {
        SemanticModel current = semantics.current(scope);
        LogicalView existing =
                current.logicalView(key)
                        .orElseThrow(() -> new BiException(ErrorCode.NOT_FOUND, "逻辑视图不存在：" + key));
        Long expectedRev = req.expectedRevision();
        if (expectedRev != null && expectedRev != existing.revision()) {
            throw new BiException(ErrorCode.CONFLICT, "逻辑视图已被其他人修改，请刷新后重试");
        }
        LogicalViewRequest normalized =
                new LogicalViewRequest(
                        key,
                        req.name(),
                        req.description(),
                        req.domain(),
                        req.dataSource(),
                        req.sql(),
                        req.columns(),
                        req.expectedRevision());
        validate(normalized, current);
        long nextRev = existing.revision() + 1;
        LogicalView updated =
                new LogicalView(
                        key,
                        req.name().strip(),
                        req.description(),
                        req.domain(),
                        req.dataSource(),
                        normalizeSql(req.sql()),
                        req.columns(),
                        existing.owner().isBlank() ? scope.userId() : existing.owner(),
                        nextRev);
        int rows =
                jdbc.sql(
                                """
                                UPDATE logical_view
                                SET name = ?, description = ?, domain = ?, data_source = ?, sql_content = ?,
                                    columns_json = ?, lock_version = ?, updated_at = CURRENT_TIMESTAMP
                                WHERE tenant = ? AND view_key = ? AND lock_version = ?
                                """)
                        .params(
                                updated.name(),
                                updated.description(),
                                updated.domain(),
                                updated.dataSource(),
                                updated.sql(),
                                json.writeValueAsString(updated.columns()),
                                nextRev,
                                scope.tenant(),
                                key,
                                existing.revision())
                        .update();
        if (rows == 0) {
            throw new BiException(ErrorCode.CONFLICT, "逻辑视图版本冲突，请刷新后重试");
        }
        semantics.update(b -> put(b, updated, scope.tenant()));
        return updated;
    }

    @Transactional
    public void delete(Scope scope, String key) {
        SemanticModel current = semantics.current(scope);
        if (current.logicalView(key).isEmpty()) {
            throw new BiException(ErrorCode.NOT_FOUND, "逻辑视图不存在：" + key);
        }
        List<String> consumers =
                current.datasets().stream()
                        .filter(ds ->
                                key.equals(ds.baseTable())
                                        || ds.joins().stream().anyMatch(j -> key.equals(j.table())))
                        .map(io.staffos.semantic.model.Dataset::key)
                        .toList();
        if (!consumers.isEmpty()) {
            throw new BiException(
                    ErrorCode.CONFLICT, "逻辑视图正被数据集引用，请先解除引用后再删除：" + String.join("、", consumers));
        }
        jdbc.sql("DELETE FROM logical_view WHERE tenant = ? AND view_key = ?")
                .params(scope.tenant(), key)
                .update();
        semantics.update(b -> b.removeLogicalView(key));
    }

    /** 在快照的更新锁内再核对一次归属。前面的检查可能读到旧快照，不能据此覆盖其他租户的视图。 */
    private static SemanticModel.Builder put(
            SemanticModel.Builder b, LogicalView view, String tenant) {
        if (b.logicalViewTaken(view.key(), tenant)) {
            throw new BiException(ErrorCode.CONFLICT, "逻辑视图标识已存在或已被占用：" + view.key());
        }
        return b.putLogicalView(view).own(Owned.LOGICAL_VIEW, view.key(), tenant);
    }

    private static void validate(LogicalViewRequest req, SemanticModel current) {
        if (req.key() == null || !SAFE_KEY.matcher(req.key()).matches()) {
            throw new BiException(ErrorCode.INVALID_QUERY, "逻辑视图标识须以字母或下划线开头，仅含字母、数字与下划线");
        }
        if (req.name() == null || req.name().isBlank() || req.name().length() > 120) {
            throw new BiException(ErrorCode.INVALID_QUERY, "逻辑视图名称不能为空且不超过 120 字");
        }
        if (req.domain() == null || current.domain(req.domain()).isEmpty()) {
            throw new BiException(ErrorCode.INVALID_QUERY, "所属业务域不存在：" + req.domain());
        }
        if (req.dataSource() == null || req.dataSource().isBlank()) {
            throw new BiException(ErrorCode.INVALID_QUERY, "请选择数据源");
        }
        if (req.sql() == null || req.sql().isBlank()) {
            throw new BiException(ErrorCode.INVALID_QUERY, "SQL 内容不能为空");
        }
        String trimmed = req.sql().strip();
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if (!upper.startsWith("SELECT") && !upper.startsWith("WITH")) {
            throw new BiException(ErrorCode.INVALID_QUERY, "逻辑视图 SQL 必须以 SELECT 或 WITH 开头");
        }
        String body = trimmed.endsWith(";") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        if (body.contains(";")) {
            throw new BiException(ErrorCode.INVALID_QUERY, "逻辑视图仅允许单条只读 SELECT 语句");
        }
        if (FORBIDDEN_SQL.matcher(body).find()) {
            throw new BiException(ErrorCode.INVALID_QUERY, "逻辑视图禁止包含写操作或 DDL 语句");
        }
        if (req.columns().isEmpty()) {
            throw new BiException(ErrorCode.INVALID_QUERY, "逻辑视图至少需要声明 1 列输出字段");
        }
    }

    private static boolean isSteward(Scope scope) {
        return scope.roles().contains("admin") || scope.roles().contains("data_steward");
    }

    private static String normalizeSql(String sql) {
        String s = sql.strip();
        while (s.endsWith(";")) {
            s = s.substring(0, s.length() - 1).strip();
        }
        return s;
    }

    private static LogicalView redactSql(LogicalView v) {
        return new LogicalView(
                v.key(),
                v.name(),
                v.description(),
                v.domain(),
                v.dataSource(),
                "",
                v.columns(),
                v.owner(),
                v.revision());
    }
}
