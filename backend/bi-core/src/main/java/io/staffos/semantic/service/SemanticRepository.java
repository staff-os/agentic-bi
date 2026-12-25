package io.staffos.semantic.service;

import io.staffos.common.BiException;
import io.staffos.common.ErrorCode;
import io.staffos.common.Scope;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.SemanticModel.Owned;
import java.util.function.UnaryOperator;

/**
 * Holds the current semantic model snapshot. Writers replace the snapshot atomically so readers
 * always see one consistent version.
 */
public interface SemanticRepository {

    /**
     * The current snapshot with the objects of every tenant. Only for publishing and maintenance that
     * is not done for one user; everything else reads {@link #current(Scope)}.
     */
    SemanticModel current();

    /** The current snapshot as the user's tenant may know it. */
    default SemanticModel current(Scope scope) {
        return forTenant(scope.tenant());
    }

    /** The current snapshot as one tenant may know it. */
    default SemanticModel forTenant(String tenant) {
        return current().forTenant(tenant);
    }

    /** Whether stewards of the tenant may change shared objects, which every tenant then sees. */
    default boolean mayEditShared(String tenant) {
        return true;
    }

    /**
     * Rejects a change to an object the user's tenant does not own, or to a shared one when another
     * tenant looks after those. An object of another tenant is reported as missing.
     */
    default void requireEditable(Owned kind, String key, Scope scope) {
        SemanticModel all = current();
        if (!all.has(kind, key)) {
            return;
        }
        if (!all.forTenant(scope.tenant()).has(kind, key)) {
            throw new BiException(ErrorCode.NOT_FOUND, key + " 不存在");
        }
        if (all.owner(kind, key).isEmpty() && !mayEditShared(scope.tenant())) {
            throw new BiException(ErrorCode.PERMISSION_DENIED, "这是所有租户共用的内容，只能由平台指定的租户修改");
        }
    }

    /**
     * Applies a change and publishes the result as the next version.
     *
     * @param change builds the next model from a builder seeded with the current one
     * @return the published snapshot
     */
    SemanticModel update(UnaryOperator<SemanticModel.Builder> change);
}
