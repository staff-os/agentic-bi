package io.staffos.app.config;

import io.micrometer.core.instrument.MeterRegistry;
import io.staffos.agent.AgentService;
import io.staffos.agent.nlq.NluPredictor;
import io.staffos.agent.route.IntentPilot;
import io.staffos.app.intelligence.LocalIntentModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class NluConfiguration {
    @Bean(destroyMethod = "close")
    @Nullable IntentPilot intentPilot(
            AgentService agent, NluSettings settings, MeterRegistry meters) {
        if (!settings.enabled()) {
            return null;
        }
        var pilot =
                new IntentPilot(
                        settings.mode(),
                        settings.tenants(),
                        settings.languages(),
                        load(settings, meters),
                        LocalIntentModel.VERSION,
                        settings.timeoutMs(),
                        settings.parallelism(),
                        event -> {
                            meters.counter(
                                            "bi.nlu.decisions",
                                            "mode",
                                            event.mode().name(),
                                            "language",
                                            event.language().name(),
                                            "status",
                                            event.status().name(),
                                            "predicted",
                                            event.predicted().name(),
                                            "original",
                                            event.original().name())
                                    .increment();
                            meters.timer(
                                            "bi.nlu.inference",
                                            "mode",
                                            event.mode().name(),
                                            "status",
                                            event.status().name())
                                    .record(event.nanos(), TimeUnit.NANOSECONDS);
                        });
        agent.useIntentPilot(pilot);
        return pilot;
    }

    private static NluPredictor load(NluSettings settings, MeterRegistry meters) {
        try {
            if (settings.model().isBlank() || !settings.sha256().matches("[a-fA-F0-9]{64}")) {
                throw new IOException("配置不完整");
            }
            Path path = Path.of(settings.model());
            if (!path.isAbsolute() || !Files.isRegularFile(path)) {
                throw new IOException("模型路径无效");
            }
            try (var file = Files.newInputStream(path)) {
                var bytes = file.readNBytes(LocalIntentModel.MAX_BYTES + 1);
                var digest =
                        HexFormat.of()
                                .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                if (!digest.equalsIgnoreCase(settings.sha256())) {
                    throw new IOException("模型摘要不匹配");
                }
                return LocalIntentModel.load(bytes);
            }
        } catch (IOException | NoSuchAlgorithmException | IllegalArgumentException ex) {
            meters.counter("bi.nlu.load.failures").increment();
            LoggerFactory.getLogger(NluConfiguration.class).warn("本地意图模型加载失败，停用模型建议，保留不取数保护。");
            return (text, language, deadline) -> null;
        }
    }
}
