package io.staffos.common;

import java.util.UUID;

/** Prefixed random ids, e.g. {@code ses_3f2a9c1e5b7d4e8a}. */
public final class Ids {
    private Ids() {}

    public static String newId(String prefix) {
        return prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
