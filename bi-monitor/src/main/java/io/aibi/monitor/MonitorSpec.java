package io.aibi.monitor;

import io.aibi.dashboard.FilterState;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** What a subscription or an alert rule does; stored as JSON. */
public sealed interface MonitorSpec {

  List<String> recipients();

  Set<Channel> channels();

  Cadence cadence();

  /**
   * A dashboard digest on a schedule.
   *
   * @param dashboard dashboard id
   * @param widgets widget ids to include; empty means all
   * @param filters filter values applied (time and dimensions only)
   * @param cadence when it runs
   * @param recipients user ids
   * @param channels inbox and/or e-mail
   * @param skipEmpty send nothing to a recipient for whom no widget has data
   */
  record SubscriptionSpec(
      String dashboard,
      List<String> widgets,
      FilterState filters,
      Cadence cadence,
      List<String> recipients,
      Set<Channel> channels,
      boolean skipEmpty)
      implements MonitorSpec {
    public SubscriptionSpec {
      widgets = List.copyOf(widgets);
      recipients = recipients.stream().distinct().toList();
      channels = Set.copyOf(channels);
    }
  }

  /**
   * A metric check per period.
   *
   * @param metric metric key
   * @param grain period checked
   * @param where dimension values the metric is limited to
   * @param splitBy dimension whose values are checked one by one, or null
   * @param condition when it fires
   * @param time time of day the check runs
   * @param recipients user ids
   * @param channels inbox and/or e-mail
   */
  record AlertSpec(
      String metric,
      Grain grain,
      Map<String, List<String>> where,
      @Nullable String splitBy,
      Condition condition,
      LocalTime time,
      List<String> recipients,
      Set<Channel> channels)
      implements MonitorSpec {
    public AlertSpec {
      where = io.aibi.common.Copies.map(where);
      recipients = recipients.stream().distinct().toList();
      channels = Set.copyOf(channels);
    }

    @Override
    public Cadence cadence() {
      return grain.cadence(time);
    }
  }
}
