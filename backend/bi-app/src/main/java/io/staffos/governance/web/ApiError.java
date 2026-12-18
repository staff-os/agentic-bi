package io.staffos.governance.web;

import java.util.Map;

/**
 * Error body of every failed API call.
 *
 * @param code stable error code
 * @param message human-readable message
 * @param details structured details (candidates, suggestions, limits)
 */
public record ApiError(String code, String message, Map<String, Object> details) {}
