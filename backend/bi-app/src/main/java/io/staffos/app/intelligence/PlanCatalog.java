package io.staffos.app.intelligence;

import static io.staffos.app.intelligence.ModelingPlan.conflict;
import static io.staffos.app.intelligence.ModelingPlan.invalid;
import static io.staffos.app.intelligence.ModelingPlan.missing;

import io.staffos.app.intelligence.ModelingPlan.ModelingCatalog;
import io.staffos.app.intelligence.ModelingPlan.PlanDomain;
import io.staffos.app.intelligence.ModelingPlan.PlanReference;
import io.staffos.app.intelligence.ModelingPlan.StartPlan;
import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.TableMeta;
import io.staffos.semantic.model.Enums.CaliberStatus;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.service.SemanticRepository;
import io.staffos.semantic.service.SemanticSearch;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 先固定本租户已同步目录。目录读取与显式探测分开，表名始终从服务端目录还原。 */
@Component
record PlanCatalog(DataSourceService sources, SemanticRepository semantics, JsonMapper json) {
    static final int LIMIT = 256;
    static final int PROBE_LIMIT = 32;
    private static final int MAX_COLUMNS = 24000;

    record Input(ModelingCatalog catalog, List<TableMeta> tables) {
        List<String> goals(StartPlan request) {
            return Stream.concat(
                            request.goals().stream(),
                            catalog.references().stream()
                                    .filter(r -> request.references().contains(r.key()))
                                    .map(PlanReference::name))
                    .distinct()
                    .toList();
        }

        List<TableMeta> select(StartPlan request) {
            if (!catalog.revision().equals(request.revision())) {
                throw conflict("目录或已发布模型有变化，请重新分析。");
            }
            if (catalog.domains().stream().noneMatch(d -> d.key().equals(request.domain()))) {
                throw missing();
            }
            var allowed =
                    catalog.references().stream()
                            .filter(r -> r.domain().equals(request.domain()))
                            .map(PlanReference::key)
                            .toList();
            if (!allowed.containsAll(request.references())) {
                throw invalid("仅可参考本业务域下当前可查询的已发布口径。");
            }
            if (request.tables().isEmpty() && catalog.truncated()) {
                throw invalid("同步目录不完整，请先缩小表范围或重新同步。");
            }
            var selected =
                    request.tables().isEmpty()
                            ? tables
                            : tables.stream()
                                    .filter(t -> request.tables().contains(t.qualifiedName()))
                                    .toList();
            if (selected.isEmpty()
                    || !request.tables().isEmpty() && selected.size() != request.tables().size()) {
                throw invalid("所选表不存在或不唯一，请检查同步目录。");
            }
            if (selected.size() > (request.probe() ? PROBE_LIMIT : LIMIT)
                    || selected.stream().mapToLong(t -> t.columns().size()).sum() > MAX_COLUMNS) {
                throw invalid("已超过单次表数或列数预算，请分批分析。");
            }
            return selected;
        }
    }

    Input load(Scope scope, String key) {
        var source = sources.get(scope.tenant(), key);
        requireUsable(source);
        var model = semantics.current(scope);
        var tables =
                sources.tables(scope.tenant(), key).stream()
                        .sorted(Comparator.comparing(TableMeta::qualifiedName))
                        .toList();
        if (!stamp(source).equals(stamp(sources.get(scope.tenant(), key)))) {
            throw conflict("目录正在变化，请刷新后重试。");
        }
        var names = tables.stream().map(TableMeta::qualifiedName).toList();
        if (names.stream().distinct().count() != names.size()) {
            throw conflict("同步目录存在同名路径，请核对模式和表名。");
        }
        var revision =
                Hashing.sha256(
                        json.writeValueAsString(
                                List.of(
                                        scope.tenant(),
                                        scope.permissionFingerprint(),
                                        stamp(source),
                                        model.version(),
                                        tables)));
        var domains =
                model.domains().stream()
                        .filter(d -> SemanticSearch.visible(model, d.key(), scope))
                        .map(d -> new PlanDomain(d.key(), d.name()))
                        .sorted(Comparator.comparing(PlanDomain::key))
                        .toList();
        var sync = source.lastSync();
        var catalog =
                new ModelingCatalog(
                        revision,
                        sync != null && sync.truncated(),
                        names,
                        domains,
                        references(model, scope, key),
                        LIMIT,
                        PROBE_LIMIT);
        return new Input(catalog, tables);
    }

    private List<PlanReference> references(SemanticModel model, Scope scope, String source) {
        return model.metrics().stream()
                .filter(m ->
                        m.defaultCaliber() != null && SemanticSearch.queryable(model, m, scope))
                .filter(m ->
                        model.caliber(m.defaultCaliber())
                                .filter(c -> c.status() == CaliberStatus.ACTIVE)
                                .isPresent())
                .filter(m -> {
                    var uses = model.datasetsOf(m.key());
                    return !uses.isEmpty()
                            && uses.stream()
                                    .allMatch(k ->
                                            model.dataset(k)
                                                    .filter(ds ->
                                                            ds.dataSource().equals(source)
                                                                    && ds.domain()
                                                                            .equals(m.domain()))
                                                    .isPresent());
                })
                .map(m -> new PlanReference(m.key(), m.name(), m.domain()))
                .sorted(Comparator.comparing(PlanReference::key))
                .toList();
    }

    static void requireAccess(Scope scope) {
        if (!scope.isAdmin() && !scope.hasRole(Scope.DATA_STEWARD)) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "只有数据管理员可以执行整库建模。");
        }
    }

    private static void requireUsable(DataSourceRecord source) {
        if (source.status() != DataSourceRecord.Status.OK) {
            throw conflict("数据源尚未通过连接测试，请先确认连接。");
        }
    }

    /** 只使用非敏感版本信息，不序列化连接或凭据。 */
    static List<Object> stamp(DataSourceRecord source) {
        return List.of(
                source.key(),
                source.createdAt(),
                source.version(),
                source.status(),
                Objects.toString(source.lastSync(), ""));
    }
}
