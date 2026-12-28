package io.staffos.app.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.staffos.agent.nlq.NluPredictor.Language;
import io.staffos.agent.route.Intent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalIntentModelTest {
    private static final String PACKAGE =
            """
            nlu-intent/v1\tbi-intent-1
            CHAT\tHELP\tDISCOVERY\tMETADATA\tUNKNOWN\tQUERY\tANALYSIS\tREPORT
            ZH\t0.7\t0.3
            EN\t0.8\t0.5
            MIXED\t0.6\t0.4
            w:tag\t2\t0\t7\t0\t0\t0\t0\t0\t0
            c:互助\t1\t4\t0\t0\t0\t0\t0\t0\t0
            """;

    @Test
    void usesLearnedWeightsAndLanguageThresholds(@TempDir Path dir) throws IOException {
        var path = Files.writeString(dir.resolve("test.tsv"), PACKAGE);
        var model = LocalIntentModel.load(path);
        var en = model.predict("TAG", Language.EN, Long.MAX_VALUE);
        assertThat(en.best()).isEqualTo(Intent.HELP);
        assertThat(en.confident()).isTrue();
        assertThat(en.minimum()).isEqualTo(0.8);
        assertThat(en.scores()).hasSize(8);
        assertThat(model.predict("互助", Language.ZH, Long.MAX_VALUE).best()).isEqualTo(Intent.CHAT);
        var mixed = model.predict("tag互助", Language.MIXED, Long.MAX_VALUE);
        assertThat(mixed.best()).isEqualTo(Intent.HELP);
        assertThat(mixed.margin()).isEqualTo(0.4);
        assertThat(model.predict("tag", Language.UNKNOWN, Long.MAX_VALUE).confident()).isFalse();
        var empty = model.predict("☁", Language.ZH, Long.MAX_VALUE);
        assertThat(empty.scores().values()).containsOnly(0.125);
        assertThat(empty.confident()).isFalse();
    }

    @Test
    void rejectsBadVersionsLabelsParametersAndPartialInput() {
        for (var bad :
                List.of(
                        PACKAGE.replace("v1", "v2"),
                        PACKAGE.replace("intent-1", "intent-2"),
                        PACKAGE.replace("HELP", "CHAT"),
                        PACKAGE.replace("0.7", "NaN"),
                        PACKAGE.replace("0.6", "1.6"),
                        PACKAGE.replace("w:tag", "c:互助"),
                        PACKAGE.replace("w:tag", "sql:tag"),
                        PACKAGE.replace("\t7\t", "\tInfinity\t"),
                        PACKAGE.replace("\t7\t", "\tfoo\t"),
                        PACKAGE.substring(0, PACKAGE.indexOf("w:tag")),
                        PACKAGE.stripTrailing())) {
            assertThatThrownBy(() -> LocalIntentModel.load(bad.getBytes(StandardCharsets.UTF_8)))
                    .isInstanceOf(IOException.class);
        }
        assertThatThrownBy(() -> LocalIntentModel.load(new byte[LocalIntentModel.MAX_BYTES + 1]))
                .isInstanceOf(IOException.class);
    }

    @Test
    void failsBeforePredictingTruncatedOrExpiredRequests() throws IOException {
        var model = LocalIntentModel.load(PACKAGE.getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> model.predict("tag", Language.EN, System.nanoTime() - 1))
                .isInstanceOf(CancellationException.class);
        assertThatThrownBy(() -> model.predict("a".repeat(2001), Language.EN, Long.MAX_VALUE))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
