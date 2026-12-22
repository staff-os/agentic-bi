package io.staffos.common;

/**
 * Structured error codes shared by the semantic query protocol, the SQL gateway and the agent
 * runtime. The agent maps each code to a recovery action (retry, clarification, explanation).
 */
public enum ErrorCode {
  /** The query referenced a metric, dimension or field that does not exist. */
  UNKNOWN_FIELD(400),
  /** A name matched several candidates; the details carry them for a clarification question. */
  AMBIGUOUS_FIELD(409),
  /** The requested caliber is retired, or one metric is used with two calibers. */
  CALIBER_CONFLICT(409),
  /** Metrics and dimensions cannot be combined at one grain. */
  INCOMPATIBLE_GRAIN(400),
  /** The tenant decided that this figure is not given out; the message says why. */
  USAGE_BLOCKED(409),
  /** The caller is not authenticated or supplied invalid credentials. */
  UNAUTHORIZED(401),
  /** The caller may not access a metric, dimension, column or table. */
  PERMISSION_DENIED(403),
  /** The requested result is larger than the caller's quota. */
  RESULT_TOO_LARGE(413),
  /** The query ran longer than its timeout. */
  QUERY_TIMEOUT(504),
  /** The request does not follow the protocol (shape, enums, values). */
  INVALID_QUERY(400),
  /** The request fails validation (for example a malformed connection setting). */
  INVALID_REQUEST(400),
  /** SQL submitted to the gateway is not a single read-only statement. */
  UNSAFE_SQL(400),
  /** A referenced object does not exist. */
  NOT_FOUND(404),
  /** The request conflicts with the object's state (for example editing a published caliber). */
  CONFLICT(409),
  /** The caller exceeded the request rate. */
  RATE_LIMITED(429),
  /** An unexpected failure in a downstream system. */
  INTERNAL(500);

  private final int httpStatus;

  ErrorCode(int httpStatus) {
    this.httpStatus = httpStatus;
  }

  public int httpStatus() {
    return httpStatus;
  }
}
