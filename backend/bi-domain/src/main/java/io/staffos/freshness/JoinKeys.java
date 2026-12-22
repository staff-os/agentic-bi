package io.staffos.freshness;

import io.staffos.query.exec.QueryExecutor;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.service.SemanticRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps checking that joined tables have unique keys. Publishing a dataset checks it once, and the
 * compiler relies on it: a repeated key repeats the base rows and inflates every sum without an
 * error. While a key is repeated, results that use the join carry a warning.
 */
public final class JoinKeys {
  static final Duration DAILY = Duration.ofDays(1);

  /** How soon a repeated or failed check is tried again. */
  static final Duration RETRY = Duration.ofHours(1);

  private static final System.Logger LOG = System.getLogger(JoinKeys.class.getName());

  private final SemanticRepository semantics;
  private final QueryExecutor executor;
  private final FreshnessStore store;
  private final FreshnessNotifier notifier;
  private final Clock clock;

  public JoinKeys(
      SemanticRepository semantics,
      QueryExecutor executor,
      FreshnessStore store,
      FreshnessNotifier notifier,
      Clock clock) {
    this.semantics = semantics;
    this.executor = executor;
    this.store = store;
    this.notifier = notifier;
    this.clock = clock;
  }

  /** Checks the datasets that are due; returns how many. Called every minute. */
  public int tick() {
    int checked = 0;
    for (Dataset ds : semantics.current().datasets()) {
      if (!ds.joins().isEmpty() && due(store.joinKeys(ds.key()).orElse(null))) {
        check(ds);
        checked++;
      }
    }
    return checked;
  }

  private boolean due(@org.jspecify.annotations.Nullable JoinKeyState s) {
    if (s == null) {
      return true;
    }
    Instant checked = s.checkedAt();
    boolean settled = checked != null && !checked.isBefore(s.attemptedAt());
    Duration wait = settled && s.repeated().isEmpty() ? DAILY : RETRY;
    return !s.attemptedAt().plus(wait).isAfter(clock.instant());
  }

  void check(Dataset ds) {
    JoinKeyState old = store.joinKeys(ds.key()).orElse(null);
    Set<String> before = old == null ? Set.of() : Set.copyOf(old.repeated());
    List<String> repeated = new ArrayList<>();
    List<String> fresh = new ArrayList<>();
    boolean complete = true;
    for (Dataset.Join j : ds.joins()) {
      String signature = signature(j);
      boolean bad;
      try {
        bad =
            !executor
                .execute(ds.dataSource(), sql(j), List.of(), FreshnessProbe.TIMEOUT, 1)
                .rows()
                .isEmpty();
      } catch (RuntimeException e) {
        // 查不到结果时沿用上次结论，不把故障当成恢复。
        LOG.log(
            System.Logger.Level.WARNING,
            "Join key check of {0} on {1} failed: {2}",
            ds.key(),
            j.table(),
            e.getMessage());
        complete = false;
        bad = before.contains(signature);
      }
      if (bad) {
        repeated.add(signature);
        if (!before.contains(signature)) {
          fresh.add("关联表 " + j.table() + " 的 " + String.join("、", columns(j)) + " 出现重复值");
        }
      }
    }
    Instant now = clock.instant();
    store.save(
        new JoinKeyState(
            ds.key(), repeated, complete ? now : old == null ? null : old.checkedAt(), now));
    if (!fresh.isEmpty()) {
      LOG.log(System.Logger.Level.WARNING, "Dataset {0}: {1}", ds.key(), fresh);
      notifier.keysRepeated(ds, fresh);
    }
  }

  /** Aliases of the dataset's joins that repeat rows now. */
  static Set<String> repeated(Dataset ds, FreshnessStore store) {
    if (ds.joins().isEmpty()) {
      return Set.of();
    }
    List<String> bad = store.joinKeys(ds.key()).map(JoinKeyState::repeated).orElse(List.of());
    Set<String> out = new LinkedHashSet<>();
    for (Dataset.Join j : ds.joins()) {
      if (bad.contains(signature(j))) {
        out.add(j.alias());
      }
    }
    return out;
  }

  /** Changes with the join, so a finding does not outlive the definition it was made on. */
  static String signature(Dataset.Join j) {
    return j.alias() + "|" + j.table() + "|" + j.on();
  }

  /** Finds one repeated key. Uses only identifiers from the semantic model. */
  static String sql(Dataset.Join j) {
    List<String> refs = columns(j).stream().map(c -> j.alias() + "." + c).toList();
    String keys = String.join(", ", refs);
    return "SELECT "
        + keys
        + " FROM "
        + j.table()
        + " "
        + j.alias()
        + " WHERE "
        + String.join(" AND ", refs.stream().map(r -> r + " IS NOT NULL").toList())
        + " GROUP BY "
        + keys
        + " HAVING COUNT(*) > 1";
  }

  private static List<String> columns(Dataset.Join j) {
    Matcher m = Pattern.compile("\\b" + Pattern.quote(j.alias()) + "\\.(\\w+)").matcher(j.on());
    Set<String> out = new LinkedHashSet<>();
    while (m.find()) {
      out.add(m.group(1));
    }
    return List.copyOf(out);
  }
}
