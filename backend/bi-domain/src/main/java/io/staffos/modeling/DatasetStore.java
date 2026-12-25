package io.staffos.modeling;

import java.util.List;
import java.util.Optional;

/** Persistence for modeled datasets. */
public interface DatasetStore {

    /** Datasets of a tenant ({@code *} for all), by name. */
    List<DatasetRecord> list(String tenant);

    Optional<DatasetRecord> find(String key);

    void insert(DatasetRecord r);

    /**
     * Saves a record if its stored version is still {@code r.version()}; the stored version becomes
     * {@code r.version() + 1}.
     *
     * @return false when someone else saved first
     */
    boolean update(DatasetRecord r);

    void delete(String key);
}
