package io.staffos.semantic.model;

import io.staffos.semantic.model.Enums.AggFunction;

/**
 * One aggregate over a dataset field, e.g. {@code SUM(pay_amount)}.
 *
 * @param fn aggregate function
 * @param field dataset field key
 */
public record Aggregation(AggFunction fn, String field) {}
