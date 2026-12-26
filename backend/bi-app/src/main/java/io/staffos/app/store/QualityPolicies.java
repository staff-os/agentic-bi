package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.quality.QualityPolicy;
import io.staffos.quality.QualityPolicy.Mode;
import io.staffos.quality.QualityPolicy.Severity;
import io.staffos.quality.QualityService;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 质量策略与检查项共享租户范围，修改策略不修改检查结果。 */
@Service
public class QualityPolicies {
    public record PolicyChange(Long expectedRev, Mode mode, Map<String, Severity> severityByRule) {}

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final QualityService quality;
    private final SemanticRepository semantics;

    public QualityPolicies(
            JdbcClient jdbc,
            JsonMapper json,
            QualityService quality,
            SemanticRepository semantics) {
        this.jdbc = jdbc;
        this.json = json;
        this.quality = quality;
        this.semantics = semantics;
    }

    private void require(Scope scope, String dataset) {
        var model = semantics.current(scope);
        if ((!scope.isAdmin() && !scope.hasRole(Scope.DATA_STEWARD))
                || model.dataset(dataset)
                        .filter(d -> SemanticSearch.visible(model, d.domain(), scope))
                        .isEmpty()) {
            throw new BiException(ErrorCode.NOT_FOUND, "数据集不可用");
        }
    }

    public void requireRuleEditor(Scope scope, String dataset) {
        require(scope, dataset);
        if (!scope.isAdmin() && find(scope.tenant(), dataset).mode() != Mode.NOTICE) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "已启用严格策略，请由租户管理员修改检查项");
        }
    }

    public QualityPolicy policy(Scope scope, String dataset) {
        require(scope, dataset);
        var rule = quality.get(scope, dataset);
        var saved = find(scope.tenant(), dataset);
        var allowed = QualityPolicy.ids(rule.rule());
        var mapping = new java.util.LinkedHashMap<String, Severity>();
        for (String id : allowed) {
            if (!id.startsWith("null:")
                    || rule.fields().stream().anyMatch(f -> id.equals("null:" + f.key()))) {
                mapping.put(id, saved.severityByRule().getOrDefault(id, Severity.WARNING));
            }
        }
        return new QualityPolicy(saved.rev(), saved.mode(), mapping);
    }

    private QualityPolicy find(String tenant, String dataset) {
        return jdbc.sql(
                        "SELECT rev,mode,severity_json FROM quality_policy WHERE tenant=? AND"
                                + " dataset=?")
                .params(tenant, dataset)
                .query((rs, n) -> decode(rs, json))
                .optional()
                .orElse(QualityPolicy.DEFAULT);
    }

    static QualityPolicy decode(ResultSet rs, JsonMapper json) throws SQLException {
        String mode = rs.getString("mode");
        if (mode == null) {
            return QualityPolicy.DEFAULT;
        }
        Map<String, Severity> rules =
                json.readValue(
                        rs.getString("severity_json"),
                        json.getTypeFactory()
                                .constructMapType(Map.class, String.class, Severity.class));
        return new QualityPolicy(rs.getLong("rev"), Mode.valueOf(mode), rules);
    }

    @Transactional
    public QualityPolicy update(Scope scope, String dataset, PolicyChange request) {
        require(scope, dataset);
        if (request.expectedRev() == null
                || request.mode() == null
                || request.severityByRule() == null
                || request.severityByRule().values().stream().anyMatch(java.util.Objects::isNull)) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请提供原版本、策略和检查项严重度");
        }
        if (jdbc.sql("SELECT rule_rev FROM dataset_quality WHERE tenant=? AND dataset=? FOR UPDATE")
                .params(scope.tenant(), dataset)
                .query(Long.class)
                .optional()
                .isEmpty()) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "请先保存检查项");
        }
        var original = find(scope.tenant(), dataset);
        if (original.rev() != request.expectedRev()) {
            throw new BiException(ErrorCode.CONFLICT, "策略已更新，请刷新后重试");
        }
        if (!scope.isAdmin() && (original.mode() != Mode.NOTICE || request.mode() != Mode.NOTICE)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "暂停自动结论的策略须由租户管理员确认");
        }
        var mappings = policy(scope, dataset).severityByRule();
        if (!mappings.keySet().containsAll(request.severityByRule().keySet())) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "检查项目已变化，请刷新后重试");
        }
        var merged = new java.util.LinkedHashMap<>(original.severityByRule());
        merged.putAll(request.severityByRule());
        String value = json.writeValueAsString(merged);
        if (original.rev() == 0) {
            jdbc.sql(
                            "INSERT INTO quality_policy"
                                    + " (tenant,dataset,rev,mode,severity_json,updated_by) VALUES"
                                    + " (?,?,1,?,?,?)")
                    .params(scope.tenant(), dataset, request.mode().name(), value, scope.userId())
                    .update();
        } else {
            jdbc.sql(
                            "UPDATE quality_policy SET"
                                + " rev=rev+1,mode=?,severity_json=?,updated_by=?,updated_at=CURRENT_TIMESTAMP"
                                + " WHERE tenant=? AND dataset=? AND rev=?")
                    .params(
                            request.mode().name(),
                            value,
                            scope.userId(),
                            scope.tenant(),
                            dataset,
                            original.rev())
                    .update();
        }
        return policy(scope, dataset);
    }
}
