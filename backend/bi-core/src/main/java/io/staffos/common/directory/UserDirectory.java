package io.staffos.common.directory;

import java.util.List;
import java.util.Optional;

/** The users of each tenant as last seen at sign-in. */
public interface UserDirectory {

    /** Records (or refreshes) a user's profile. */
    void record(UserProfile profile);

    Optional<UserProfile> find(String tenant, String userId);

    /** The tenant's users, by user id. */
    List<UserProfile> list(String tenant);
}
