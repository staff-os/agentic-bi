package io.staffos.semantic.model;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Business domain: the partition for permissions and search.
 *
 * @param key stable key
 * @param name display name
 * @param owner responsible person
 * @param visibleRoles roles that may see the domain's objects; empty means everyone
 * @param parent parent domain key
 */
public record Domain(
        String key, String name, String owner, List<String> visibleRoles, @Nullable String parent) {
    public Domain {
        visibleRoles = io.staffos.common.Copies.list(visibleRoles);
    }
}
