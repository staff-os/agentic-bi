package io.staffos.app.jobs;

import io.staffos.modeling.DatasetReviews;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Compares published datasets with their data once a day, on one instance at a time. */
@Component
public class DatasetReviewJob {
  private final DatasetReviews reviews;

  public DatasetReviewJob(DatasetReviews reviews) {
    this.reviews = reviews;
  }

  @Scheduled(fixedDelayString = "${bi.platform.scheduler-tick:PT1M}")
  @SchedulerLock(name = "dataset-review", lockAtMostFor = "PT30M")
  public void review() {
    reviews.tick();
  }
}
