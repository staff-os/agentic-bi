package io.staffos.query.acl;

import java.util.Optional;

/** Where the permission engine reads each dataset's data permissions. */
public interface DatasetPolicies {

    /** No dataset has permissions of its own. */
    DatasetPolicies NONE =
            new DatasetPolicies() {
                @Override
                public Optional<DatasetPolicy> find(String tenant, String dataset) {
                    return Optional.empty();
                }

                @Override
                public long revision(String tenant) {
                    return 0;
                }
            };

    /**
     * The permissions of a dataset.
     *
     * @param tenant tenant id
     * @param dataset dataset key
     * @return the policy, or empty when the dataset has none
     */
    Optional<DatasetPolicy> find(String tenant, String dataset);

    /**
     * A number that changes whenever the tenant's permissions change, so cached results computed
     * under older permissions are not reused.
     *
     * @param tenant tenant id
     * @return the tenant's permission revision
     */
    long revision(String tenant);

    /** 租户的导出限制。 */
    default ExportAccess exports(String tenant) {
        return ExportAccess.OPEN;
    }
}
