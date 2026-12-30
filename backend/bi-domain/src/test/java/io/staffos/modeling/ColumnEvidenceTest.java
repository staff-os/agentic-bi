package io.staffos.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.TableMeta;
import org.junit.jupiter.api.Test;

class ColumnEvidenceTest {
    @Test
    void onlyNativeDatesWithIndependentEventEvidenceQualify() {
        assertThat(level("phoned_at", "DATE", "呼叫日期")).isEqualTo(1);
        assertThat(level("addressedOn", "DATE", "处置日")).isEqualTo(1);
        assertThat(level("phoned_at", "VARCHAR", "呼叫日期")).isEqualTo(3);
        assertThat(level("phoned_at", "DATE", "")).isEqualTo(3);
        assertThat(level("phone_date", "DATE", "登记时间")).isEqualTo(3);
        assertThat(level("phoned_at", "DATE", "电话登记日")).isEqualTo(3);
        assertThat(level("secret_phoned_at", "DATE", "登记日")).isEqualTo(3);
        assertThat(level("passworded_on", "DATE", "登记日")).isEqualTo(3);
        assertThat(level("email", "DATE", "日期")).isEqualTo(3);
        assertThat(FieldInference.fileSensitivity("phoned_at")).isEqualTo(3);
    }

    private static int level(String key, String type, String note) {
        return ColumnEvidence.sensitivity(new TableMeta.Column(key, type, true, false, note));
    }
}
