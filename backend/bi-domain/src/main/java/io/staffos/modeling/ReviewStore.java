package io.staffos.modeling;

import java.util.List;
import java.util.Optional;

/** Storage of what {@link DatasetReviews} found. */
public interface ReviewStore {

  Optional<ReviewState> find(String dataset);

  List<ReviewState> list();

  void save(ReviewState state);
}
