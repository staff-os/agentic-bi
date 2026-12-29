package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.datasource.TableMeta;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.FieldInference;
import io.staffos.semantic.model.Enums.AggFunction;
import io.staffos.semantic.model.Enums.SemanticType;
import io.staffos.semantic.model.SemanticModel;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

/** 仅问数派发期间按本人身份绑定一份私有模型，企业目录和普通问数都不加载文件。 */
@Component
public class QuestionFiles {
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final FileSources sources;
    private static final ThreadLocal<Binding> CURRENT = new ThreadLocal<>();

    public QuestionFiles(JdbcClient jdbc, JsonMapper json, FileSources sources) {
        this.jdbc = jdbc;
        this.json = json;
        this.sources = sources;
    }

    public record FileField(String key, String name) {}

    /** 只列出该版本仍保有数据的字段。时间列和汇总均从实际口径还原。 */
    public record QuestionFileSettings(
            String sheet,
            int columns,
            int excluded,
            List<FileField> times,
            List<FileField> measures,
            String timeField,
            List<String> selections) {
        boolean same(String time, List<String> requested) {
            return timeField.equals(time)
                    && selections.size() == requested.size()
                    && new HashSet<>(selections).equals(new HashSet<>(requested));
        }
    }

    public record FileInspection(
            List<FileParser.SheetOption> sheets,
            String sheet,
            int rows,
            List<String> dimensions,
            List<FileField> times,
            List<FileField> measures,
            int excluded,
            List<String> suggestedSums) {}

    public record QuestionFileView(
            String key,
            String name,
            int rows,
            List<String> metrics,
            List<String> dimensions,
            Instant expiresAt,
            QuestionFileSettings settings) {}

    private record Definition(
            DatasetSpec spec,
            TableMeta table,
            int rows,
            Instant expiresAt,
            @Nullable String sheet,
            @Nullable Integer columns,
            @Nullable Integer excluded) {
        private List<FileField> kept(SemanticType role) {
            return spec.fields().stream()
                    .filter(f -> f.role() == role && !f.hidden())
                    .map(f -> new FileField(f.key(), f.name()))
                    .toList();
        }

        QuestionFileSettings settings() {
            // 旧版定义未记录原始列数和表名，只展示能从定义中核实的信息。
            return new QuestionFileSettings(
                    Objects.requireNonNullElse(sheet, ""),
                    Objects.requireNonNullElse(columns, table.columns().size()),
                    Objects.requireNonNullElse(excluded, 0),
                    kept(SemanticType.TIME),
                    kept(SemanticType.MEASURE),
                    Objects.requireNonNullElse(spec.timeField(), ""),
                    spec.metrics().stream()
                            .map(DatasetSpec.MetricSpec::aggregation)
                            .filter(Objects::nonNull)
                            .filter(a -> a.function() != AggFunction.COUNT)
                            .map(a -> a.field() + ":" + a.function())
                            .toList());
        }

        QuestionFileView view() {
            return new QuestionFileView(
                    spec.key(),
                    spec.name(),
                    rows,
                    spec.metrics().stream().map(DatasetSpec.MetricSpec::name).toList(),
                    spec.dimensions().stream().map(DatasetSpec.DimensionSpec::name).toList(),
                    expiresAt,
                    settings());
        }
    }

    public FileInspection inspect(Scope scope, MultipartFile file, String sheet) {
        var sheets = FileParser.sheets(file);
        if (sheets.size() > 1 && sheet.isEmpty()) {
            return new FileInspection(sheets, "", 0, List.of(), List.of(), List.of(), 0, List.of());
        }
        String tab = QuestionSheet.select(file, sheet, sheets);
        var parsed = QuestionSheet.read(scope, file, tab, "preview");
        return new FileInspection(
                sheets,
                tab,
                parsed.data().rows().size(),
                parsed.inferred().dimensions().stream()
                        .map(DatasetSpec.DimensionSpec::name)
                        .toList(),
                fields(parsed, SemanticType.TIME),
                fields(parsed, SemanticType.MEASURE),
                parsed.data().labels().size() - parsed.inferred().fields().size(),
                FieldInference.suggestedFileSums(parsed.table(), parsed.inferred().fields()));
    }

    private static List<FileField> fields(QuestionSheet parsed, SemanticType role) {
        return parsed.fields(role).stream().map(f -> new FileField(f.key(), f.name())).toList();
    }

    public QuestionFileView upload(
            Scope scope,
            MultipartFile file,
            String sheet,
            String timeField,
            List<String> measures) {
        String tab = QuestionSheet.select(file, sheet, FileParser.sheets(file));
        String key = newKey();
        var parsed = QuestionSheet.read(scope, file, tab, key);
        var spec = parsed.spec(key, timeField, measures);
        int excluded = parsed.data().labels().size() - parsed.table().columns().size();
        return save(scope, parsed, spec, tab, excluded, Instant.now().plus(Duration.ofDays(1)));
    }

    /** 不覆盖历史文件。改动后的口径拥有独立缓存、维度和指标，不能延长原来的有效期。 */
    public QuestionFileView adjust(
            Scope scope, String key, String timeField, List<String> measures) {
        var before = find(scope, key);
        var settings = before.settings();
        if (settings.same(timeField, measures)) {
            return before.view();
        }
        String next = newKey();
        var parsed = QuestionSheet.from(scope, before.spec().name(), payload(scope, key), next);
        var spec = parsed.spec(next, timeField, measures);
        return save(scope, parsed, spec, settings.sheet(), settings.excluded(), before.expiresAt());
    }

    private static String newKey() {
        return "chatfile_" + UUID.randomUUID().toString().replace("-", "");
    }

    private QuestionFileView save(
            Scope scope,
            QuestionSheet parsed,
            DatasetSpec spec,
            String sheet,
            int excluded,
            Instant expiresAt) {
        var now = Instant.now();
        if (!expiresAt.isAfter(now)) {
            throw unavailable();
        }
        var definition =
                new Definition(
                        spec,
                        parsed.table(),
                        parsed.data().rows().size(),
                        expiresAt,
                        sheet,
                        parsed.data().labels().size(),
                        excluded);
        int count =
                jdbc.sql(
                                "SELECT COUNT(*) FROM question_file WHERE tenant=? AND workspace=?"
                                        + " AND user_id=? AND expires_at>?")
                        .params(
                                scope.tenant(),
                                scope.workspace(),
                                scope.userId(),
                                Timestamp.from(now))
                        .query(Integer.class)
                        .single();
        if (count >= 20) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "已达到 20 份临时文件上限，请删除旧文件或等待过期");
        }
        jdbc.sql(
                        "INSERT INTO"
                            + " question_file(file_key,tenant,workspace,user_id,definition,payload,expires_at)"
                            + " VALUES(?,?,?,?,?,?,?)")
                .params(
                        spec.key(),
                        scope.tenant(),
                        scope.workspace(),
                        scope.userId(),
                        json.writeValueAsString(definition),
                        json.writeValueAsString(parsed.retained(spec)),
                        Timestamp.from(definition.expiresAt()))
                .update();
        return definition.view();
    }

    public QuestionFileView view(Scope scope, String key) {
        return find(scope, key).view();
    }

    /** 重新选择已取消限定的文件，仅加载本人仍然可用的结构。 */
    public List<QuestionFileView> list(Scope scope) {
        return jdbc
                .sql(
                        "SELECT definition FROM question_file WHERE tenant=? AND workspace=? AND"
                                + " user_id=? AND expires_at>? ORDER BY expires_at DESC")
                .params(
                        scope.tenant(),
                        scope.workspace(),
                        scope.userId(),
                        Timestamp.from(Instant.now()))
                .query(String.class)
                .list()
                .stream()
                .map(data -> json.readValue(data, Definition.class))
                .filter(d -> allowed(d, scope))
                .map(Definition::view)
                .toList();
    }

    private static boolean allowed(Definition definition, Scope scope) {
        return definition.spec().fields().stream()
                .allMatch(f -> f.sensitivity() <= scope.clearance());
    }

    private Definition find(Scope scope, String key) {
        var data =
                jdbc.sql(
                                "SELECT definition FROM question_file WHERE file_key=? AND tenant=?"
                                        + " AND workspace=? AND user_id=? AND expires_at>?")
                        .params(
                                key,
                                scope.tenant(),
                                scope.workspace(),
                                scope.userId(),
                                Timestamp.from(Instant.now()))
                        .query(String.class)
                        .optional()
                        .orElseThrow(QuestionFiles::unavailable);
        var definition = json.readValue(data, Definition.class);
        if (!allowed(definition, scope)) {
            throw unavailable();
        }
        return definition;
    }

    public void delete(Scope scope, String key) {
        if (jdbc.sql(
                                "DELETE FROM question_file WHERE file_key=? AND tenant=? AND"
                                        + " workspace=? AND user_id=?")
                        .params(key, scope.tenant(), scope.workspace(), scope.userId())
                        .update()
                == 0) {
            throw unavailable();
        }
        sources.evict("upload:" + key);
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT10M")
    public void cleanup() {
        var now = Timestamp.from(Instant.now());
        var expired =
                jdbc.sql("SELECT file_key FROM question_file WHERE expires_at<=?")
                        .param(now)
                        .query(String.class)
                        .list();
        if (!expired.isEmpty()) {
            jdbc.sql("DELETE FROM question_file WHERE expires_at<=?").param(now).update();
            expired.forEach(key -> sources.evict("upload:" + key));
        }
    }

    private static BiException unavailable() {
        return new BiException(ErrorCode.NOT_FOUND, "文件已过期、已删除或不可用，请重新上传");
    }

    /** 校验在请求返回前完成。异步线程显式安装同一份只读绑定，退出时必定清除。 */
    public @Nullable Binding resolve(Scope scope, List<String> keys) {
        if (keys.stream().noneMatch(io.staffos.semantic.model.Dataset::questionFileKey)) {
            return null;
        }
        if (keys.size() != 1) {
            throw new BiException(ErrorCode.INVALID_REQUEST, "临时文件只能单独提问");
        }
        var d = find(scope, keys.getFirst());
        var date = LocalDate.ofInstant(d.expiresAt(), ZoneOffset.UTC).minusDays(1);
        var model = QuestionSheet.model(scope, d.spec(), d.table(), date);
        return new Binding(
                scope, d.spec().dataSource(), model, () -> payload(scope, d.spec().key()));
    }

    private FileSources.Sheet payload(Scope scope, String key) {
        String data =
                jdbc.sql(
                                "SELECT payload FROM question_file WHERE file_key=? AND tenant=?"
                                        + " AND workspace=? AND user_id=? AND expires_at>?")
                        .params(
                                key,
                                scope.tenant(),
                                scope.workspace(),
                                scope.userId(),
                                Timestamp.from(Instant.now()))
                        .query(String.class)
                        .optional()
                        .orElseThrow(QuestionFiles::unavailable);
        return json.readValue(data, FileSources.Sheet.class);
    }

    public record Binding(
            Scope scope,
            String source,
            SemanticModel model,
            java.util.function.Supplier<FileSources.Sheet> load) {
        public void run(Runnable task) {
            CURRENT.set(this);
            try {
                task.run();
            } finally {
                CURRENT.remove();
            }
        }
    }

    static @Nullable SemanticModel active(Scope scope) {
        var binding = CURRENT.get();
        if (binding == null) {
            return null;
        }
        if (!scope.equals(binding.scope())) {
            throw unavailable();
        }
        return binding.model();
    }

    static java.util.function.Supplier<FileSources.Sheet> authorizedSheet(String source) {
        var binding = CURRENT.get();
        if (binding == null || !source.equals(binding.source())) {
            throw unavailable();
        }
        return binding.load();
    }
}
