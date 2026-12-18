/**
 * Dashboards: widgets hold semantic queries, never data, so every viewer's numbers are computed
 * with their own permissions. Global filters and click linkage apply to a widget only where the
 * datasets behind its metrics carry the filtered dimension.
 */
@NullMarked
package io.staffos.dashboard;

import org.jspecify.annotations.NullMarked;
