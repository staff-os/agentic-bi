package io.staffos.app;

import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Entry point. Request handling runs on virtual threads ({@code spring.threads.virtual}). */
@SpringBootApplication(scanBasePackages = {"io.staffos.app", "io.staffos.governance"})
@ConfigurationPropertiesScan("io.staffos.app.config")
@EnableScheduling
@EnableSchedulerLock(defaultLockAtMostFor = "PT5M")
public class BiApplication {
    public static void main(String[] args) {
        SpringApplication.run(BiApplication.class, args);
    }
}
