/**
 * Subscriptions and alerts. A subscription sends a dashboard digest on a schedule, an alert rule
 * checks one metric per period; both compute every number with each recipient's own permissions,
 * record every run and deliver to the inbox (and the mail outbox).
 */
@NullMarked
package io.staffos.monitor;

import org.jspecify.annotations.NullMarked;
