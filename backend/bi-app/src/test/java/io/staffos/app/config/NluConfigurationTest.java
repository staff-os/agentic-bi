package io.staffos.app.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.staffos.agent.AgentService;
import io.staffos.agent.nlq.NluPredictor.Language;
import io.staffos.agent.route.Intent;
import io.staffos.agent.route.IntentPilot.Mode;
import io.staffos.agent.route.IntentRouter;
import io.staffos.common.Hashing;
import io.staffos.skill.BuiltinTools;
import io.staffos.skill.SkillRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NluConfigurationTest {
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final AgentService service = mock(AgentService.class);
    private final NluConfiguration configuration = new NluConfiguration();
    private final IntentRouter router =
            new IntentRouter(new SkillRegistry(SkillRegistry.loadClasspath(), new BuiltinTools()));

    @Test
    void disabledOrNoTenantDoesNotLoadOrAttach() {
        var disabled =
                new NluSettings(Mode.OFF, Set.of("t1"), Set.of(Language.EN), "missing", "", 250, 2);
        var empty =
                new NluSettings(Mode.SHADOW, Set.of(), Set.of(Language.EN), "missing", "", 250, 2);
        assertThat(configuration.intentPilot(service, disabled, meters)).isNull();
        assertThat(configuration.intentPilot(service, empty, meters)).isNull();
        verifyNoInteractions(service);
        assertThat(meters.getMeters()).isEmpty();
    }

    @Test
    void digestMismatchKeepsProtectionAndDoesNotReadAnotherModel(@TempDir Path root)
            throws IOException {
        var model = Files.writeString(root.resolve("intent.tsv"), "untrusted");
        var settings =
                new NluSettings(
                        Mode.SUGGEST,
                        Set.of("t1"),
                        Set.of(Language.EN),
                        model.toString(),
                        "0".repeat(64),
                        250,
                        1);
        try (var pilot = configuration.intentPilot(service, settings, meters)) {
            assertThat(meters.get("bi.nlu.load.failures").counter().count()).isEqualTo(1);
            assertThat(pilot.suggest("Do not query", router, () -> false, false).intent())
                    .isEqualTo(Intent.UNKNOWN);
            assertThat(pilot.suggest("How do I use it?", router, () -> false, false).intent())
                    .isEqualTo(Intent.UNKNOWN);
            assertThat(meters.get("bi.nlu.decisions").tag("status", "INVALID").counter().count())
                    .isEqualTo(1);
        }
    }

    @Test
    void usesOnlyConfiguredLanguagesAndDoesNotOverrideVerifiedQueries(@TempDir Path root)
            throws IOException {
        String data =
                """
                nlu-intent/v1\tbi-intent-1
                CHAT\tHELP\tDISCOVERY\tMETADATA\tUNKNOWN\tQUERY\tANALYSIS\tREPORT
                ZH\t0.7\t0.3
                EN\t0.8\t0.5
                MIXED\t0.6\t0.4
                w:support\t2\t0\t8\t0\t0\t0\t0\t0\t0
                """;
        var model = Files.writeString(root.resolve("intent.tsv"), data);
        var settings =
                new NluSettings(
                        Mode.SUGGEST,
                        Set.of("t1"),
                        Set.of(Language.EN),
                        model.toString(),
                        Hashing.sha256(data),
                        250,
                        1);
        try (var pilot = configuration.intentPilot(service, settings, meters)) {
            assertThat(pilot.suggest("Need support", router, () -> true, false)).isNull();
            assertThat(pilot.suggest("需要 support", router, () -> false, false)).isNull();
            assertThat(pilot.suggest("Need support", router, () -> false, false).intent())
                    .isEqualTo(Intent.HELP);
            assertThat(meters.get("bi.nlu.decisions").tag("status", "ACCEPTED").counter().count())
                    .isEqualTo(1);
        }
    }
}
