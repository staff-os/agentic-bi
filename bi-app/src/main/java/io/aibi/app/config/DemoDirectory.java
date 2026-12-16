package io.aibi.app.config;

import io.aibi.common.directory.UserDirectory;
import io.aibi.governance.security.DevTokenController;
import java.time.Clock;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** In dev and e2e, the demo users are in the directory from the start. */
@Component
@Profile({"dev", "e2e"})
public class DemoDirectory implements ApplicationRunner {
  private final UserDirectory directory;
  private final Clock clock;

  public DemoDirectory(UserDirectory directory, Clock clock) {
    this.directory = directory;
    this.clock = clock;
  }

  @Override
  public void run(ApplicationArguments args) {
    DevTokenController.profiles(clock.instant()).forEach(directory::record);
  }
}
