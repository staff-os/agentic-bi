package io.staffos.semantic.model;

import java.util.Map;

/**
 * Personal memory: caliber overrides and preferences. Applies to its owner only and never changes
 * permission-related attributes.
 *
 * @param userId owner
 * @param personalCalibers metric key -> caliber id
 * @param preferences e.g. default time grain
 */
public record UserMemory(
        String userId, Map<String, String> personalCalibers, Map<String, String> preferences) {
    public UserMemory {
        personalCalibers = io.staffos.common.Copies.map(personalCalibers);
        preferences = io.staffos.common.Copies.map(preferences);
    }

    public static UserMemory empty(String userId) {
        return new UserMemory(userId, Map.of(), Map.of());
    }
}
