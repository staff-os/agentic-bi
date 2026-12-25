package io.staffos.common;

import java.util.Map;

/** A failure that carries an {@link ErrorCode} and machine-readable details for the caller. */
public class BiException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final ErrorCode code;
    private final transient Map<String, Object> details;

    public BiException(ErrorCode code, String message) {
        this(code, message, Map.of());
    }

    public BiException(ErrorCode code, String message, Map<String, Object> details) {
        super(message);
        this.code = code;
        this.details = Copies.map(details);
    }

    public BiException(ErrorCode code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.details = Map.of();
    }

    public ErrorCode code() {
        return code;
    }

    public Map<String, Object> details() {
        return details;
    }
}
