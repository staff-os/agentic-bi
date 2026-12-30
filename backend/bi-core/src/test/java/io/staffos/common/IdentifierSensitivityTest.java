package io.staffos.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class IdentifierSensitivityTest {
    @ParameterizedTest
    @ValueSource(
            strings = {
                "hotel_name",
                "hostel",
                "motel",
                "satellite",
                "telemetry",
                "textile",
                "intelligence",
                "hostelling",
                "telescope",
                "asteroid",
                "intellect",
                "cartel",
                "cartel_code",
                "hostelNo",
                "motel_number"
            })
    void embeddedLettersDoNotDefineAPhone(String label) {
        assertThat(IdentifierSensitivity.level(label)).isZero();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "tel",
                "TEL01",
                "TEL_2",
                "contact.tel",
                "user_tel_home",
                "officeTel",
                "customerTelMasked",
                "hotelTel",
                "locationTELNumber",
                "worker_ＴＥＬ_23",
                "tel_no",
                "userTel2",
                "customerTelNo",
                "联系人电话",
                "office电话",
                "customertel",
                "callerTEL",
                "hoteltel",
                "callertelephone",
                "token_value",
                "NICKNAME_PASSWORD",
                "idCardNo",
                "ＰＡＳＳＷＯＲＤ",
                "billing-address",
                "contact tｅl"
            })
    void clearIdentifierEvidenceRequiresProtection(String label) {
        assertThat(IdentifierSensitivity.level(label)).isEqualTo(3);
    }
}
