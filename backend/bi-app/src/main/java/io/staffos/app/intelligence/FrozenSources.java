package io.staffos.app.intelligence;

import io.staffos.app.config.PlatformProperties;
import io.staffos.common.Hashing;
import io.staffos.common.Scope;
import io.staffos.reconcile.Reconciliation.Incomplete;
import io.staffos.semantic.model.Dataset;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 只承认有独立版本的只读文件、外部快照及固定日期的隔离演示库。小时缓存标记不作为批次。 */
@Component
public class FrozenSources {
    private final JdbcClient jdbc;
    private final PlatformProperties platform;

    /** 部署方逐表声明的不可变只读批次，格式为 租户/数据源/物理表/批次，多个用逗号分隔。 */
    @Value("${BI_IMMUTABLE_TABLES:}")
    private String immutable = "";

    public FrozenSources(JdbcClient jdbc, PlatformProperties platform) {
        this.jdbc = jdbc;
        this.platform = platform;
    }

    public record Batch(String reference, String kind, long revision) {}

    public Optional<Batch> find(Scope scope, Dataset dataset) {
        var demo = platform.demo();
        if (demo != null
                && demo.enabled()
                && "warehouse".equals(dataset.dataSource())
                && demo.anchor() != null) {
            return Optional.of(new Batch(Hashing.sha256("demo:" + demo.anchor()), "DEMO", 1));
        }
        String prefix = scope.tenant() + "/" + dataset.dataSource() + "/";
        if (!immutable.isBlank() && !dataset.customSql()) {
            List<String> names = new java.util.ArrayList<>(dataset.baseTables());
            dataset.joins().forEach(j -> names.add(j.table()));
            var entries =
                    java.util.Arrays.stream(immutable.split(","))
                            .map(String::strip)
                            .filter(text -> text.startsWith(prefix))
                            .toList();
            List<String> batches = new java.util.ArrayList<>();
            for (String name : names) {
                String table = prefix + name + "/";
                var selected =
                        entries.stream()
                                .filter(row -> row.startsWith(table))
                                .map(row -> row.substring(table.length()))
                                .filter(code -> code.matches("[a-zA-Z0-9_.-]{1,80}"))
                                .toList();
                if (selected.size() != 1) {
                    batches.clear();
                    break;
                }
                batches.add(selected.getFirst());
            }
            if (!batches.isEmpty()) {
                long rev =
                        jdbc.sql("SELECT version FROM data_version WHERE data_source=?")
                                .param(dataset.dataSource())
                                .query(Long.class)
                                .optional()
                                .orElse(0L);
                return Optional.of(
                        new Batch(
                                Hashing.sha256(prefix + names + "|" + batches + "|" + rev),
                                "IMMUTABLE",
                                rev));
            }
        }
        return jdbc.sql(
                        """
                        SELECT f.token, f.revision, f.connector FROM file_source f JOIN data_source d ON d.ds_key=f.ds_key
                         WHERE d.tenant=? AND f.ds_key=?
                        """)
                .params(scope.tenant(), dataset.dataSource())
                .query((rs, i) ->
                        new Batch(
                                Hashing.sha256(
                                        rs.getString("token") + ":" + rs.getLong("revision")),
                                rs.getString("connector") == null ? "FILE" : "SNAPSHOT",
                                rs.getLong("revision")))
                .optional();
    }

    public Batch require(Scope scope, Dataset dataset) {
        return find(scope, dataset).orElseThrow(() -> new Incomplete("SOURCE_NOT_FROZEN"));
    }
}
