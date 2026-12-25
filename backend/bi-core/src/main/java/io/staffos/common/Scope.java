package io.staffos.common;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The server-issued identity of one request: tenant, workspace, user, roles and the attributes that
 * drive row-level permissions. It is derived from a verified token, never from fields a browser or
 * a model submits.
 *
 * @param tenant tenant id
 * @param workspace workspace id inside the tenant
 * @param userId stable user id
 * @param roles role names
 * @param attributes organization attributes, for example {@code area -> [华东]}
 * @param clearance highest field sensitivity level the user may read (0 public .. 3 secret)
 * @param groups ids of the platform user groups the user belongs to; empty for an identity read
 *     from a token, filled in by a {@link ScopeResolver}
 */
public record Scope(
        String tenant,
        String workspace,
        String userId,
        Set<String> roles,
        Map<String, List<String>> attributes,
        int clearance,
        Set<String> groups)
        implements java.io.Serializable {

    /** Role that bypasses row-level policies. */
    public static final String ADMIN = "admin";

    /** Role that may approve semantic changes. */
    public static final String DATA_STEWARD = "data_steward";

    public Scope {
        roles = Copies.set(roles);
        attributes = Copies.map(attributes);
        groups = Copies.set(groups);
    }

    /** An identity without platform groups, as read from a token. */
    public Scope(
            String tenant,
            String workspace,
            String userId,
            Set<String> roles,
            Map<String, List<String>> attributes,
            int clearance) {
        this(tenant, workspace, userId, roles, attributes, clearance, Set.of());
    }

    /** Whether the user belongs to the platform user group. */
    public boolean inGroup(String group) {
        return groups.contains(group);
    }

    public boolean hasRole(String role) {
        return roles.contains(role);
    }

    public boolean isAdmin() {
        return roles.contains(ADMIN);
    }

    /** Values of one attribute, or an empty list when the user has none. */
    public List<String> attribute(String name) {
        return attributes.getOrDefault(name, List.of());
    }

    /** A stable hash of everything that changes what this user may see. */
    public String permissionFingerprint() {
        return Hashing.sha256(
                tenant
                        + "|"
                        + workspace
                        + "|"
                        + new TreeMap<>(
                                Map.of("roles", String.join(",", new java.util.TreeSet<>(roles))))
                        + "|"
                        + new TreeMap<>(attributes)
                        + "|"
                        + clearance
                        + "|"
                        + String.join(",", new java.util.TreeSet<>(groups)));
    }
}
