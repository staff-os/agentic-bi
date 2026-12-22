package io.staffos.freshness;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** Storage of probe results, data versions, sync schedules and sent notices. */
public interface FreshnessStore {

  Optional<FreshnessState> find(String dataset);

  List<FreshnessState> states();

  void save(FreshnessState state);

  /** The data source's version; 0 until it is first bumped. */
  long version(String dataSource);

  /** Increments the data source's version and returns the new value. */
  long bump(String dataSource);

  /** What the last check of a dataset's join keys found. */
  Optional<JoinKeyState> joinKeys(String dataset);

  void save(JoinKeyState state);

  Optional<SyncSchedule> schedule(String tenant, String dataSource);

  List<SyncSchedule> schedules();

  void saveSchedule(SyncSchedule schedule);

  /**
   * Records that a notice about a dataset went out on a day; false when one already did.
   *
   * @param at when, for housekeeping
   */
  boolean claimNotice(String tenant, String dataset, LocalDate day, Instant at);
}
