package io.staffos.datasource;

/**
 * Two columns whose values are worth comparing.
 *
 * @param lookup lookup table name
 * @param baseColumn column of the base table
 * @param lookupColumn column of the lookup table, its possible key
 * @param related the names already suggest the join, e.g. {@code province_id} and {@code
 *     dim_province.id}
 */
public record JoinPair(String lookup, String baseColumn, String lookupColumn, boolean related) {}
