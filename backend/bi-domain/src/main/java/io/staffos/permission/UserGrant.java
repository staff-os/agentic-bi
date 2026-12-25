package io.staffos.permission;

import io.staffos.common.Copies;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * What is granted to one user directly.
 *
 * @param tenant tenant id
 * @param userId user id
 * @param attrs attribute values added to the user's own
 * @param clearance clearance granted, or null for none
 * @param updatedBy last editor
 * @param updatedAt last edit
 */
public record UserGrant(
        String tenant,
        String userId,
        Map<String, List<String>> attrs,
        @Nullable Integer clearance,
        String updatedBy,
        Instant updatedAt) {

    public UserGrant {
        attrs = Copies.map(attrs);
    }
}
