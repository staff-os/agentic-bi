package io.staffos.app.web;

import io.staffos.app.store.FileParser;
import io.staffos.app.store.FileSources;
import io.staffos.app.store.JdbcAuditSink;
import io.staffos.common.BiException;
import io.staffos.common.Scope;
import io.staffos.datasource.ConnectionSettings;
import io.staffos.datasource.DataSourceDraft;
import io.staffos.datasource.DataSourceRecord;
import io.staffos.datasource.DataSourceService;
import io.staffos.datasource.DataSourceType;
import io.staffos.datasource.SyncSummary;
import io.staffos.datasource.TableMeta;
import io.staffos.datasource.TablePreview;
import io.staffos.datasource.TestResult;
import io.staffos.datasource.Usage;
import io.staffos.freshness.SyncService;
import io.staffos.freshness.SyncService.SyncState;
import io.staffos.governance.audit.AuditRecord;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.modeling.PreviewMasks;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Data source management for data stewards and admins. Passwords are accepted, never returned. */
@RestController
@RequestMapping("/api/v1/datasources")
public class DataSourceController {
    private final io.staffos.app.store.ExternalSnapshots snapshots;
    private final io.staffos.app.store.SnapshotRefresh refresh;
    private final DataSourceService service;
    private final SyncService sync;
    private final SemanticRepository semantics;
    private final JdbcAuditSink audit;
    private final Clock clock;
    private final io.staffos.app.store.FileSources files;

    public DataSourceController(
            io.staffos.app.store.ExternalSnapshots snapshots,
            io.staffos.app.store.SnapshotRefresh refresh,
            DataSourceService service,
            SyncService sync,
            SemanticRepository semantics,
            JdbcAuditSink audit,
            Clock clock,
            io.staffos.app.store.FileSources files) {
        this.snapshots = snapshots;
        this.refresh = refresh;
        this.files = files;
        this.service = service;
        this.sync = sync;
        this.semantics = semantics;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * A connector type for the type picker.
     *
     * @param type type id
     * @param label display name
     * @param group group id
     * @param groupLabel group display name
     * @param defaultPort default port; 0 when the type has none
     * @param available a source can be created, by connecting or by importing a snapshot
     * @param direct the platform connects to it and queries it live
     * @param versions supported versions
     * @param needsHost host and port are asked for
     * @param supportsSchema a schema is asked for
     * @param defaultSchema the schema used when none is given
     * @param sslModes transport security to choose from, the default first
     * @param params extra connection parameters users may set
     * @param grantExample least-privilege grant for a read-only account
     */
    public record TypeView(
            DataSourceType type,
            String label,
            String group,
            String groupLabel,
            int defaultPort,
            boolean available,
            boolean direct,
            String versions,
            boolean needsHost,
            boolean supportsSchema,
            @Nullable String defaultSchema,
            List<ConnectionSettings.SslMode> sslModes,
            List<String> params,
            String grantExample,
            List<io.staffos.app.store.ExternalSnapshots.SnapshotOption> snapshots) {}

    /**
     * A data source as the UI sees it.
     *
     * @param key key
     * @param name name
     * @param description description
     * @param type type
     * @param typeLabel type display name
     * @param builtIn configured by the deployment, read-only
     * @param address host, port and database in one line
     * @param settings connection settings, without the password
     * @param hasPassword a password is stored
     * @param status status of the latest test
     * @param lastTest latest test
     * @param lastSync latest metadata sync
     * @param syncState latest background metadata sync, independent of connection and snapshot status
     * @param refresh schedule and latest result of an external snapshot; null for other sources
     * @param usageCount datasets reading from it
     * @param createdBy creator
     * @param createdAt created
     * @param updatedBy last editor
     * @param updatedAt last edit
     * @param version version for optimistic locking
     */
    public record DataSourceView(
            String key,
            String name,
            @Nullable String description,
            DataSourceType type,
            String typeLabel,
            @Nullable DataSourceType connector,
            boolean builtIn,
            String address,
            ConnectionSettings settings,
            boolean hasPassword,
            DataSourceRecord.Status status,
            @Nullable TestResult lastTest,
            @Nullable SyncSummary lastSync,
            SyncState syncState,
            io.staffos.app.store.SnapshotRefresh.@Nullable RefreshView refresh,
            int usageCount,
            String createdBy,
            Instant createdAt,
            String updatedBy,
            Instant updatedAt,
            long version) {}

    /**
     * A synced table without its columns, for the table list.
     *
     * @param schema schema
     * @param name name
     * @param type TABLE or VIEW
     * @param remarks database comment
     * @param columnCount number of columns
     */
    public record TableSummary(
            String schema, String name, String type, @Nullable String remarks, int columnCount) {}

    @PostMapping("/{key}/snapshot")
    @Audited("datasource.snapshot")
    public DataSourceView pullSnapshot(
            @PathVariable String key,
            @RequestParam long version,
            @RequestParam(defaultValue = "false") boolean full) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return view(scope, refresh.pull(scope, key, version, full));
    }

    @GetMapping("/types")
    public List<TypeView> dataSourceTypes() {
        Access.requireSteward(CurrentScope.get());
        return service.types().stream()
                .map(t ->
                        new TypeView(
                                t,
                                t.label(),
                                t.group().name(),
                                t.group().label(),
                                t.defaultPort(),
                                service.connects(t)
                                        || !snapshots.options(CurrentScope.get(), t).isEmpty(),
                                service.connects(t),
                                t.versions(),
                                t.needsHost(),
                                t.supportsSchema(),
                                t.defaultSchema(),
                                t.sslModes(),
                                t.allowedParams().stream().sorted().toList(),
                                t.grantExample(),
                                snapshots.options(CurrentScope.get(), t)))
                .toList();
    }

    @GetMapping
    public List<DataSourceView> listDataSources(
            @RequestParam(required = false) @Nullable String q,
            @RequestParam(required = false) @Nullable DataSourceType type,
            @RequestParam(required = false) DataSourceRecord.@Nullable Status status) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        String needle = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        var connectors = files.connectors(scope.tenant());
        var states = sync.latestStates(scope.tenant(), null);
        return service.list(scope.tenant()).stream()
                .filter(r -> type == null || connectors.getOrDefault(r.key(), r.type()) == type)
                .filter(r -> status == null || r.status() == status)
                .filter(r ->
                        needle.isEmpty()
                                || r.key().contains(needle)
                                || r.name().toLowerCase(Locale.ROOT).contains(needle)
                                || r.address().toLowerCase(Locale.ROOT).contains(needle))
                .map(r -> view(scope, brief(r), connectors.get(r.key()), states))
                .toList();
    }

    /** The worksheets of a workbook, to choose from before importing it; none for a CSV file. */
    @PostMapping(value = "/upload/sheets", consumes = "multipart/form-data")
    public List<FileParser.SheetOption> listSheets(
            @RequestParam org.springframework.web.multipart.MultipartFile file) {
        Access.requireSteward(CurrentScope.get());
        return FileParser.sheets(file);
    }

    @PostMapping(value = "/upload", consumes = "multipart/form-data")
    @Audited("datasource.upload")
    @ResponseStatus(HttpStatus.CREATED)
    public DataSourceView upload(
            @RequestParam String key,
            @RequestParam String name,
            @RequestParam org.springframework.web.multipart.MultipartFile file,
            @RequestParam(required = false) @Nullable String sheet) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return view(scope, files.upload(service, scope, key.strip(), name, file, sheet));
    }

    /** What an uploaded file source holds now and the earlier contents it can go back to. */
    @GetMapping("/{key}/file")
    public FileSources.FileView getFile(@PathVariable String key) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return files.describe(service.get(scope.tenant(), key));
    }

    /** Puts an earlier content back; the current one is kept as an earlier content in turn. */
    @PostMapping("/{key}/file/restore")
    @Audited("datasource.file-restore")
    public Map<String, Integer> restoreFile(
            @PathVariable String key, @RequestParam long version, @RequestParam long revision) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        var source = service.get(scope.tenant(), key);
        return Map.of("rows", files.restore(source, scope.userId(), version, revision));
    }

    @PostMapping(value = "/{key}/file", consumes = "multipart/form-data")
    @Audited("datasource.file-update")
    public Map<String, Integer> updateFile(
            @PathVariable String key,
            @RequestParam long version,
            @RequestParam FileSources.Mode mode,
            @RequestParam org.springframework.web.multipart.MultipartFile file,
            @RequestParam(required = false) @Nullable String sheet) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        var source = service.get(scope.tenant(), key);
        return Map.of("rows", files.update(source, scope.userId(), version, mode, file, sheet));
    }

    /** Tests settings from the create or edit form; {@code key} names the source being edited. */
    @PostMapping("/test")
    @Audited("datasource.test-draft")
    public TestResult testConnection(
            @RequestParam(required = false) @Nullable String key,
            @RequestBody DataSourceDraft draft) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return service.testDraft(scope.tenant(), draft, key);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public DataSourceView createDataSource(@RequestBody DataSourceDraft draft) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        long start = System.nanoTime();
        String rawKey = draft.key();
        String target = rawKey == null ? "" : rawKey.strip();
        String outcome = "ok";
        try {
            return view(scope, service.create(scope.tenant(), scope.userId(), draft));
        } catch (BiException e) {
            outcome = e.code().name();
            throw e;
        } finally {
            audit.record(
                    new AuditRecord(
                            clock.instant(),
                            scope.tenant(),
                            scope.userId(),
                            "datasource.create",
                            target,
                            outcome,
                            (System.nanoTime() - start) / 1_000_000));
        }
    }

    @GetMapping("/{key}")
    public DataSourceView getDataSource(@PathVariable String key) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return view(scope, service.get(scope.tenant(), key));
    }

    @PutMapping("/{key}")
    @Audited("datasource.update")
    public DataSourceView updateDataSource(
            @PathVariable String key,
            @RequestParam long version,
            @RequestBody DataSourceDraft draft) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return view(scope, service.update(scope.tenant(), scope.userId(), key, draft, version));
    }

    @DeleteMapping("/{key}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Audited("datasource.delete")
    public void deleteDataSource(@PathVariable String key) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        service.delete(scope.tenant(), key);
    }

    @PostMapping("/{key}/test")
    @Audited("datasource.test")
    public TestResult testDataSource(@PathVariable String key) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return service.test(scope.tenant(), key);
    }

    @GetMapping("/{key}/tables")
    public List<TableSummary> listTables(
            @PathVariable String key, @RequestParam(required = false) @Nullable String q) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        String needle = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        return service.tables(scope.tenant(), key).stream()
                .filter(t ->
                        needle.isEmpty()
                                || t.name().toLowerCase(Locale.ROOT).contains(needle)
                                || java.util.Objects.toString(t.remarks(), "")
                                        .toLowerCase(Locale.ROOT)
                                        .contains(needle))
                .map(t ->
                        new TableSummary(
                                t.schema(), t.name(), t.type(), t.remarks(), t.columns().size()))
                .toList();
    }

    @GetMapping("/{key}/columns")
    public ColumnSearch searchColumns(
            @PathVariable String key,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(required = false) @Nullable String dataType,
            @RequestParam(defaultValue = "0") int offset) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return ColumnSearch.find(service.tables(scope.tenant(), key), q, dataType, offset);
    }

    @GetMapping("/{key}/table")
    public TableMeta describeTable(
            @PathVariable String key, @RequestParam String schema, @RequestParam String name) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return service.table(scope.tenant(), key, schema, name);
    }

    @GetMapping("/{key}/preview")
    @Audited("datasource.preview")
    public TablePreview previewTable(
            @PathVariable String key, @RequestParam String schema, @RequestParam String name) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        var type = service.get(scope.tenant(), key).type();
        var table = service.table(scope.tenant(), key, schema, name);
        Set<String> masked =
                PreviewMasks.of(semantics.current(scope), key, type, table, scope.clearance());
        return service.preview(scope.tenant(), key, schema, name, masked);
    }

    @GetMapping("/{key}/usage")
    public List<Usage> dataSourceUsage(@PathVariable String key) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        return service.usage(scope.tenant(), key);
    }

    @GetMapping("/{key}/activity")
    public List<AuditRecord> dataSourceActivity(
            @PathVariable String key, @RequestParam(defaultValue = "50") int limit) {
        Scope scope = CurrentScope.get();
        Access.requireSteward(scope);
        service.get(scope.tenant(), key);
        return audit.forTarget(scope.tenant(), "datasource.", key, limit);
    }

    /** Lists show counts only, not every changed column of every source. */
    private static DataSourceRecord brief(DataSourceRecord r) {
        SyncSummary last = r.lastSync();
        return last == null ? r : r.withSync(last.brief());
    }

    private DataSourceView view(Scope scope, DataSourceRecord r) {
        return view(
                scope,
                r,
                r.type() == DataSourceType.FILE
                        ? files.connectors(scope.tenant()).get(r.key())
                        : null,
                sync.latestStates(scope.tenant(), r.key()));
    }

    private DataSourceView view(
            Scope scope,
            DataSourceRecord r,
            @Nullable DataSourceType connector,
            Map<String, SyncState> states) {
        return new DataSourceView(
                r.key(),
                r.name(),
                r.description(),
                r.type(),
                connector != null ? connector.label() + " 外部快照" : r.type().label(),
                connector,
                r.builtIn(),
                r.address(),
                r.settings(),
                r.secret() != null,
                r.status(),
                r.lastTest(),
                r.lastSync(),
                states.getOrDefault(r.key(), SyncState.IDLE),
                connector == null ? null : refresh.view(scope.tenant(), r),
                service.usage(scope.tenant(), r.key()).size(),
                r.createdBy(),
                r.createdAt(),
                r.updatedBy(),
                r.updatedAt(),
                r.version());
    }
}
