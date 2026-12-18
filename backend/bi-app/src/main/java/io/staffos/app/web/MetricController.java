package io.staffos.app.web;

import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.metrics.CaliberChange;
import io.staffos.metrics.Definition;
import io.staffos.metrics.MetricService;
import io.staffos.metrics.MetricService.NewComposite;
import io.staffos.metrics.MetricViews.AtomicDatasetOption;
import io.staffos.metrics.MetricViews.CaliberReview;
import io.staffos.metrics.MetricViews.MetricDetail;
import io.staffos.metrics.MetricViews.MetricEntry;
import io.staffos.metrics.NewAtomic;
import io.staffos.metrics.Replay;
import io.staffos.semantic.model.MetricCaliber;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Metric management: the catalog and each metric's detail for everyone; caliber changes, review,
 * rollback and composite metrics for data stewards and platform admins.
 */
@RestController
@RequestMapping("/api/v1/metrics")
public class MetricController {
  private final MetricService metrics;

  public MetricController(MetricService metrics) {
    this.metrics = metrics;
  }

  /**
   * A caliber change as sent.
   *
   * @param definition how the new version computes
   * @param reason why it changes
   */
  public record ChangeRequest(Definition definition, String reason) {}

  /**
   * A test run as asked.
   *
   * @param dimension split last week by this dimension
   */
  public record ReplayRequest(@Nullable String dimension) {}

  /**
   * A reviewer's decision.
   *
   * @param comment the reviewer's comment; required to reject
   */
  public record ReviewRequest(@Nullable String comment) {}

  /**
   * A rollback.
   *
   * @param reason why
   */
  public record RollbackRequest(String reason) {}

  /**
   * A new composite metric and the dimension to split its test run by.
   *
   * @param metric the metric
   * @param dimension split last week by this dimension
   */
  public record CompositeRequest(NewComposite metric, @Nullable String dimension) {}

  /**
   * A new atomic metric and the dimension to split its test run by.
   *
   * @param metric the metric
   * @param dimension split last week by this dimension
   */
  public record AtomicRequest(NewAtomic metric, @Nullable String dimension) {}

  @GetMapping
  public List<MetricEntry> listMetrics() {
    return metrics.read().catalog(CurrentScope.get());
  }

  @GetMapping("/reviews")
  public List<CaliberReview> listMetricReviews() {
    return metrics.read().reviews(CurrentScope.get());
  }

  @GetMapping("/{key}")
  public MetricDetail getMetric(@PathVariable String key) {
    return metrics.read().detail(CurrentScope.get(), key);
  }

  @GetMapping("/{key}/trend")
  public List<Replay.Compared> getMetricTrend(@PathVariable String key) {
    return metrics.read().trend(CurrentScope.get(), key);
  }

  @PostMapping("/{key}/changes")
  @Audited("metric.caliber.draft")
  public ResponseEntity<CaliberChange> createMetricChange(
      @PathVariable String key, @RequestBody ChangeRequest request) {
    CaliberChange c =
        metrics.create(CurrentScope.get(), key, request.definition(), request.reason());
    return ResponseEntity.status(HttpStatus.CREATED).body(c);
  }

  @PutMapping("/{key}/changes/{version}")
  @Audited("metric.caliber.draft")
  public CaliberChange updateMetricChange(
      @PathVariable String key, @PathVariable int version, @RequestBody ChangeRequest request) {
    return metrics.update(CurrentScope.get(), key, version, request.definition(), request.reason());
  }

  @DeleteMapping("/{key}/changes/{version}")
  @Audited("metric.caliber.delete")
  public ResponseEntity<Void> deleteMetricChange(
      @PathVariable String key, @PathVariable int version) {
    metrics.delete(CurrentScope.get(), key, version);
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/{key}/changes/{version}/replay")
  public Replay replayMetricChange(
      @PathVariable String key,
      @PathVariable int version,
      @RequestBody(required = false) @Nullable ReplayRequest request) {
    return metrics.replay(CurrentScope.get(), key, version, dimension(request));
  }

  @PostMapping("/{key}/changes/{version}/submit")
  @Audited("metric.caliber.submit")
  public CaliberChange submitMetricChange(
      @PathVariable String key,
      @PathVariable int version,
      @RequestBody(required = false) @Nullable ReplayRequest request) {
    return metrics.submit(CurrentScope.get(), key, version, dimension(request));
  }

  @PostMapping("/{key}/changes/{version}/withdraw")
  @Audited("metric.caliber.withdraw")
  public CaliberChange withdrawMetricChange(@PathVariable String key, @PathVariable int version) {
    return metrics.withdraw(CurrentScope.get(), key, version);
  }

  @PostMapping("/{key}/changes/{version}/approve")
  @Audited("metric.caliber.approve")
  public CaliberChange approveMetricChange(
      @PathVariable String key,
      @PathVariable int version,
      @RequestBody(required = false) @Nullable ReviewRequest request) {
    return metrics.approve(
        CurrentScope.get(), key, version, request == null ? null : request.comment());
  }

  @PostMapping("/{key}/changes/{version}/reject")
  @Audited("metric.caliber.reject")
  public CaliberChange rejectMetricChange(
      @PathVariable String key, @PathVariable int version, @RequestBody ReviewRequest request) {
    return metrics.reject(
        CurrentScope.get(), key, version, String.valueOf(request.comment()).strip());
  }

  @PostMapping("/{key}/rollback")
  @Audited("metric.caliber.rollback")
  public MetricCaliber rollbackMetric(
      @PathVariable String key, @RequestBody RollbackRequest request) {
    return metrics.rollback(CurrentScope.get(), key, request.reason());
  }

  @PostMapping("/composites")
  @Audited("metric.composite.create")
  public ResponseEntity<CaliberChange> createCompositeMetric(
      @RequestBody CompositeRequest request) {
    Scope scope = CurrentScope.get();
    CaliberChange c = metrics.createComposite(scope, request.metric(), request.dimension());
    return ResponseEntity.status(HttpStatus.CREATED).body(c);
  }

  @PostMapping("/composites/preview")
  public Replay previewCompositeMetric(@RequestBody CompositeRequest request) {
    return metrics.previewComposite(CurrentScope.get(), request.metric(), request.dimension());
  }

  @GetMapping("/atomics/options")
  public List<AtomicDatasetOption> listAtomicOptions() {
    return metrics.read().atomicOptions(CurrentScope.get());
  }

  @PostMapping("/atomics")
  @Audited("metric.atomic.create")
  public ResponseEntity<CaliberChange> createAtomicMetric(@RequestBody AtomicRequest request) {
    Scope scope = CurrentScope.get();
    CaliberChange c = metrics.createAtomic(scope, request.metric(), request.dimension());
    return ResponseEntity.status(HttpStatus.CREATED).body(c);
  }

  @PostMapping("/atomics/preview")
  public Replay previewAtomicMetric(@RequestBody AtomicRequest request) {
    return metrics.previewAtomic(CurrentScope.get(), request.metric(), request.dimension());
  }

  private static @Nullable String dimension(@Nullable ReplayRequest r) {
    String d = r == null ? null : r.dimension();
    return d == null || d.isBlank() ? null : d;
  }
}
