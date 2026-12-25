package io.staffos.agent.memory;

import java.util.List;
import java.util.Optional;

/** Saved questions. */
public interface SavedQuestionStore {
    /** A user's saved questions, latest first. */
    List<SavedQuestion> list(String tenant, String owner);

    Optional<SavedQuestion> find(String tenant, String owner, String question);

    void save(SavedQuestion question);

    /** Removes one of the user's questions; false when there is none with that id. */
    boolean delete(String tenant, String owner, String id);
}
