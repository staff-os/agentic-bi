package io.staffos.app.store;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.semantic.model.BusinessEvent;
import io.staffos.semantic.model.BusinessTerm;
import io.staffos.semantic.model.DataSource;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Domain;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.PhysicalTable;
import io.staffos.semantic.model.RowPolicy;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.UsageRule;
import io.staffos.semantic.model.UserMemory;
import io.staffos.semantic.model.VerifiedQuery;
import io.staffos.semantic.service.InMemorySemanticRepository;
import io.staffos.semantic.service.SemanticRepository;
import java.util.Collection;
import java.util.List;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import tools.jackson.databind.json.JsonMapper;

/** 使用元数据库发布完整快照。每个实例独立检查版本，避免只刷新抢到锁的节点。 */
public class SharedSemantics implements SemanticRepository {
  private record Snapshot(
      long version,
      Collection<Domain> domains,
      Collection<DataSource> dataSources,
      Collection<PhysicalTable> tables,
      Collection<Metric> metrics,
      Collection<MetricCaliber> calibers,
      Collection<Dimension> dimensions,
      Collection<Dataset> datasets,
      Collection<VerifiedQuery> verifiedQueries,
      Collection<BusinessEvent> events,
      Collection<UserMemory> userMemories,
      Collection<RowPolicy> rowPolicies,
      @Nullable Collection<BusinessTerm> terms,
      @Nullable Collection<UsageRule> rules) {
    static Snapshot of(SemanticModel model) {
      return new Snapshot(
          model.version(),
          model.domains(),
          model.dataSources(),
          model.tables(),
          model.metrics(),
          model.calibers(),
          model.dimensions(),
          model.datasets(),
          model.verifiedQueries(),
          model.events(),
          model.userMemories(),
          model.rowPolicies(),
          model.terms(),
          model.rules());
    }

    SemanticModel model() {
      return SemanticModel.builder()
          .version(version)
          .domains(domains)
          .dataSources(dataSources)
          .tables(tables)
          .metrics(metrics)
          .calibers(calibers)
          .dimensions(dimensions)
          .datasets(datasets)
          .verifiedQueries(verifiedQueries)
          .events(events)
          .userMemories(userMemories)
          .rowPolicies(rowPolicies)
          // 旧版本写入的快照没有这两项。
          .terms(terms == null ? List.of() : terms)
          .rules(rules == null ? List.of() : rules)
          .build();
    }
  }

  private final JdbcClient jdbc;
  private final JsonMapper json;
  private volatile SemanticModel current;
  private final SemanticModel base;
  private long revision;
  private boolean ready;
  private final boolean words;

  /**
   * @param words whether terms and usage rules may be published. Instances of a version without
   *     them drop them when they publish, so this stays off until all are upgraded.
   */
  public SharedSemantics(SemanticModel base, JdbcClient jdbc, JsonMapper json, boolean words) {
    this.words = words;
    this.current = new InMemorySemanticRepository(base).current();
    this.base = base;
    this.jdbc = jdbc;
    this.json = json;
  }

  @Override
  public SemanticModel current() {
    return current;
  }

  /** 同时读取广播版本和对应模型，保留明确由部署配置共享的基础目录。 */
  public synchronized View view() {
    return new View(revision, current, base);
  }

  public record View(long revision, SemanticModel model, SemanticModel base) {}

  @EventListener(ApplicationReadyEvent.class)
  @Order(30)
  public synchronized void start() {
    ready = true;
    refresh();
  }

  @Scheduled(fixedDelayString = "${bi.semantic.poll:PT2S}")
  public synchronized void refresh() {
    if (!ready) {
      return;
    }
    var changed =
        jdbc.sql("SELECT revision,payload FROM semantic_snapshot WHERE id=1 AND revision>?")
            .param(revision)
            .query((r, i) ->
                new Versioned(r.getLong(1), json.readValue(r.getString(2), Snapshot.class)))
            .optional();
    if (changed.isPresent()) {
      Versioned row = changed.get();
      current = new InMemorySemanticRepository(row.snapshot().model()).current();
      revision = row.revision();
    }
  }

  private record Versioned(long revision, Snapshot snapshot) {}

  /** 元数据与快照同时提交，版本冲突时回滚删除，提交后才切换本机快照。 */
  synchronized void deleteFile(
      String key, org.springframework.transaction.support.TransactionTemplate tx, Runnable remove) {
    refresh();
    var next = new InMemorySemanticRepository(current).update(b -> b.removeUnusedDataSource(key));
    if (next.dataSource(key).isPresent()) {
      throw new BiException(ErrorCode.CONFLICT, "文件数据源仍被语义模型引用");
    }
    tx.executeWithoutResult(status -> {
      remove.run();
      publish(next);
    });
    revision++;
    current = next;
  }

  @Override
  public synchronized SemanticModel update(UnaryOperator<SemanticModel.Builder> change) {
    // 启动时先回放本地配置、数据集和口径，完成前不广播中间模型。
    var next = new InMemorySemanticRepository(current).update(change);
    if (!words && !(same(next.terms(), current.terms()) && same(next.rules(), current.rules()))) {
      throw new BiException(ErrorCode.CONFLICT, "业务用词和使用说明尚未启用，请联系平台管理员");
    }
    if (ready) {
      publish(next);
      revision++;
    }
    current = next;
    return next;
  }

  private static boolean same(Collection<?> a, Collection<?> b) {
    return List.copyOf(a).equals(List.copyOf(b));
  }

  private void publish(SemanticModel next) {
    int n =
        jdbc.sql(
                "UPDATE semantic_snapshot SET revision=revision+1,payload=? WHERE id=1 AND revision=?")
            .params(json.writeValueAsString(Snapshot.of(next)), revision)
            .update();
    if (n != 1) {
      refresh();
      throw new BiException(ErrorCode.CONFLICT, "其他实例已发布新版本，请刷新后重试");
    }
  }
}
