package io.staffos.datasource.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.datasource.ErrorKind;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.sql.SQLException;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;

class ErrorClassifierTest {

    @Test
    void socketFailuresInTheCauseChainWin() {
        assertThat(classify(new SQLException("x", "08S01", 0, new ConnectException("refused"))))
                .isEqualTo(ErrorKind.NETWORK);
        assertThat(classify(new SQLException("x", "08001", 0, new UnknownHostException("h"))))
                .isEqualTo(ErrorKind.NETWORK);
        assertThat(classify(new SQLException("x", "08S01", 0, new SocketTimeoutException())))
                .isEqualTo(ErrorKind.TIMEOUT);
        assertThat(classify(new SQLException("x", "08S01", 0, new SSLHandshakeException("bad"))))
                .isEqualTo(ErrorKind.SSL);
    }

    @Test
    void sqlStatesAndVendorCodes() {
        assertThat(classify(new SQLException("Access denied", "28000", 1045)))
                .isEqualTo(ErrorKind.AUTH);
        assertThat(classify(new SQLException("password", "28P01", 0))).isEqualTo(ErrorKind.AUTH);
        assertThat(classify(new SQLException("Unknown database", "42000", 1049)))
                .isEqualTo(ErrorKind.DATABASE_NOT_FOUND);
        assertThat(classify(new SQLException("db", "3D000", 0)))
                .isEqualTo(ErrorKind.DATABASE_NOT_FOUND);
        assertThat(classify(new SQLException("denied", "42000", 1044)))
                .isEqualTo(ErrorKind.PRIVILEGE);
        assertThat(classify(new SQLException("denied", "42501", 0))).isEqualTo(ErrorKind.PRIVILEGE);
        assertThat(classify(new SQLException("Connect timed out", "08001", 0)))
                .isEqualTo(ErrorKind.TIMEOUT);
        assertThat(classify(new SQLException("SSL error", "08006", 0))).isEqualTo(ErrorKind.SSL);
        assertThat(classify(new SQLException("Connection refused", "08001", 0)))
                .isEqualTo(ErrorKind.NETWORK);
    }

    @Test
    void missingDriverAndTheRest() {
        assertThat(classify(new SQLException("No suitable driver found for jdbc:x", "08001", 0)))
                .isEqualTo(ErrorKind.DRIVER);
        assertThat(classify(new SQLException("No suitable driver found for jdbc:x")))
                .isEqualTo(ErrorKind.DRIVER);
        assertThat(classify(new IllegalStateException("odd"))).isEqualTo(ErrorKind.UNKNOWN);
    }

    private static ErrorKind classify(Throwable t) {
        return ErrorClassifier.classify(t);
    }
}
