package io.staffos.datasource;

import java.util.List;

/**
 * Which column pairs hold the same values.
 *
 * @param matches pairs whose lookup column is unique and has most of the sampled base values
 * @param unchecked pairs not compared, because time ran out or a probe failed
 */
public record JoinSearch(List<Match> matches, int unchecked) {
  public JoinSearch {
    matches = List.copyOf(matches);
  }

  /**
   * A pair that matches.
   *
   * @param pair the columns
   * @param sampled distinct base values compared
   * @param matched how many of them the lookup column has
   * @param examples a few values both have
   */
  public record Match(JoinPair pair, int sampled, int matched, List<String> examples) {
    public Match {
      examples = List.copyOf(examples);
    }

    /** Matched share, 0..1. */
    public double rate() {
      return sampled == 0 ? 0 : (double) matched / sampled;
    }
  }
}
