/**
 * Data freshness: each dataset's declared update time, the latest date probed from its base table,
 * whether it is late, the data versions that key the result cache, whether a subscription or alert
 * has the data it needs, and scheduled metadata sync of data sources with a check of what it
 * breaks.
 */
@NullMarked
package io.staffos.freshness;

import org.jspecify.annotations.NullMarked;
