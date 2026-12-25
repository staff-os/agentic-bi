package io.staffos.governance.security;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/** Failed sign-in counts shared by all instances. Buckets are digests, never what users typed. */
public interface AttemptStore {

    /**
     * Counts an attempt before its password is checked, so attempts made at the same time cannot pass
     * the limit together. The attempt that reaches the limit is still checked and locks the bucket
     * for one window.
     *
     * @return how long to wait when the bucket is locked, empty when the attempt may go on
     */
    Optional<Duration> take(String bucket, int limit, Duration window);

    /** Takes back one counted attempt that did not fail. */
    void giveBack(String bucket);

    /** Forgets a bucket's failures and lock. */
    void clear(String bucket);

    /** Buckets that are locked now, with the end of each lock. */
    Map<String, Instant> locks();

    /** Removes counts whose window and lock are over. */
    void purge(Duration window);
}
