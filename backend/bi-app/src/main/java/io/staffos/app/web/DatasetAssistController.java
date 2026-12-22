package io.staffos.app.web;

import io.staffos.common.Scope;
import io.staffos.governance.audit.Audited;
import io.staffos.governance.security.CurrentScope;
import io.staffos.modeling.DatasetReviews;
import io.staffos.modeling.DatasetSpec;
import io.staffos.modeling.DescriptionDrafts;
import io.staffos.modeling.JoinFinder;
import io.staffos.modeling.ReviewState;
import io.staffos.modeling.SimilarTables;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Hints while modeling, for data stewards and admins. None of them changes a dataset. */
@RestController
@RequestMapping("/api/v1/datasets")
public class DatasetAssistController {
  private final JoinFinder joins;
  private final SimilarTables similar;
  private final DatasetReviews reviews;
  private final DescriptionDrafts descriptions;

  public DatasetAssistController(
      JoinFinder joins,
      SimilarTables similar,
      DatasetReviews reviews,
      DescriptionDrafts descriptions) {
    this.joins = joins;
    this.similar = similar;
    this.reviews = reviews;
    this.descriptions = descriptions;
  }

  /**
   * A difference between a published dataset and its data.
   *
   * @param id stays the same while the difference is the same
   * @param kind TYPE or VALUE
   * @param target field key for a type, dimension key for a value
   * @param name display name of the target
   * @param was the type when modeled; empty for a value
   * @param now the type today, or the new value
   */
  public record ReviewFinding(
      String id, ReviewState.Kind kind, String target, String name, String was, String now) {}

  /**
   * What a steward still has to look at.
   *
   * @param findings open differences
   * @param checkedAt last complete check
   */
  public record ReviewView(List<ReviewFinding> findings, @Nullable Instant checkedAt) {
    static ReviewView of(DatasetReviews.Review r) {
      return new ReviewView(
          r.findings().stream()
              .map(f -> new ReviewFinding(f.id(), f.kind(), f.target(), f.name(), f.was(), f.now()))
              .toList(),
          r.checkedAt());
    }
  }

  /**
   * Findings to leave as they are.
   *
   * @param findings ids of the findings
   */
  public record IgnoreRequest(@NotNull List<@NotNull String> findings) {}

  /** Tables that look like copies of the chosen one. */
  @GetMapping("/similar-tables")
  public SimilarTables.Comparison similarTables(
      @RequestParam String dataSource, @RequestParam String schema, @RequestParam String table) {
    Scope scope = steward();
    return similar.of(scope.tenant(), dataSource, schema, table);
  }

  /** Lookup joins the values suggest, for one table or for the whole data source. */
  @PostMapping("/{key}/joins/recommend")
  @Audited("dataset.recommend-joins")
  public JoinFinder.Found recommendJoins(
      @PathVariable String key,
      @RequestParam(required = false) @Nullable String table,
      @RequestBody DatasetSpec draft) {
    Scope scope = steward();
    return joins.find(scope.tenant(), key, draft, table, scope);
  }

  /** Open findings per dataset. */
  @GetMapping("/pending-reviews")
  public Map<String, Integer> pendingReviews() {
    return reviews.open(steward().tenant());
  }

  @GetMapping("/{key}/review")
  public ReviewView datasetReview(@PathVariable String key) {
    return ReviewView.of(reviews.get(steward().tenant(), key));
  }

  @PostMapping("/{key}/review/check")
  @Audited("dataset.review")
  public ReviewView checkDataset(@PathVariable String key) {
    return ReviewView.of(reviews.checkNow(steward().tenant(), key));
  }

  @PostMapping("/{key}/review/ignore")
  @Audited("dataset.review-ignore")
  public ReviewView ignoreFindings(
      @PathVariable String key, @Valid @RequestBody IgnoreRequest request) {
    return ReviewView.of(reviews.ignore(steward().tenant(), key, request.findings()));
  }

  /** Descriptions and synonyms drafted by the tenant's model from names and comments. */
  @PostMapping("/{key}/descriptions/draft")
  @Audited("dataset.draft-descriptions")
  public DescriptionDrafts.Result draftDescriptions(
      @PathVariable String key, @RequestBody DatasetSpec draft) {
    Scope scope = steward();
    return descriptions.draft(scope.tenant(), key, draft, scope);
  }

  private static Scope steward() {
    Scope scope = CurrentScope.get();
    Access.requireSteward(scope);
    return scope;
  }
}
