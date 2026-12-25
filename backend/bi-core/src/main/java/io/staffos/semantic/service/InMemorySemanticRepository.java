package io.staffos.semantic.service;

import io.staffos.semantic.model.SemanticModel;
import java.util.function.UnaryOperator;

/**
 * Copy-on-write repository. Every update is validated before it becomes visible; an invalid change
 * is rejected and the previous snapshot stays current.
 */
public final class InMemorySemanticRepository implements SemanticRepository {
    private final SemanticModelValidator validator = new SemanticModelValidator();
    private volatile SemanticModel current;

    public InMemorySemanticRepository(SemanticModel initial) {
        validator.validate(initial);
        this.current = initial;
    }

    @Override
    public SemanticModel current() {
        return current;
    }

    @Override
    public synchronized SemanticModel update(UnaryOperator<SemanticModel.Builder> change) {
        SemanticModel next = change.apply(current.toBuilder()).build();
        validator.validate(next);
        current = next;
        return next;
    }
}
