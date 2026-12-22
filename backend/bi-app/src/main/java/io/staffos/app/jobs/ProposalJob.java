package io.staffos.app.jobs;

import io.staffos.evolution.ProposalMiner;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Turns repeated choices for unknown words into settlement cards, on one instance at a time. */
@Component
public class ProposalJob {
  private final ProposalMiner miner;

  public ProposalJob(ProposalMiner miner) {
    this.miner = miner;
  }

  @Scheduled(
      initialDelayString = "${bi.semantic.suggest:PT1H}",
      fixedDelayString = "${bi.semantic.suggest:PT1H}")
  @SchedulerLock(name = "semantic-proposals", lockAtMostFor = "PT30M")
  public void suggest() {
    miner.run();
  }
}
