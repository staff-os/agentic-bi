package io.staffos.governance.audit;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a controller method whose calls are audited. The first String argument, if any, is recorded
 * as the target.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Audited {
    /** Action name, e.g. {@code query.execute}. */
    String value();

    /** When true, writes the audit record off the HTTP request thread (for read-only queries). */
    boolean async() default false;
}
