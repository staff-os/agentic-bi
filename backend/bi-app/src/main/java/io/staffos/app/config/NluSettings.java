package io.staffos.app.config;

import io.staffos.agent.nlq.NluPredictor.Language;
import io.staffos.agent.route.IntentPilot.Mode;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** 第二阶段仅按名单启用本地分类。空租户名单等同关闭。 */
@ConfigurationProperties("bi.nlu")
public record NluSettings(
        @DefaultValue("OFF") Mode mode,
        Set<String> tenants,
        @DefaultValue({"ZH", "EN", "MIXED"}) Set<Language> languages,
        @DefaultValue("") String model,
        @DefaultValue("") String sha256,
        @DefaultValue("250") int timeoutMs,
        @DefaultValue("2") int parallelism) {
    public NluSettings {
        tenants = tenants == null ? Set.of() : Set.copyOf(tenants);
        languages = languages == null ? Set.of() : Set.copyOf(languages);
    }

    boolean enabled() {
        return mode != Mode.OFF
                && tenants.stream().anyMatch(t -> !t.isBlank())
                && !languages.isEmpty();
    }
}
