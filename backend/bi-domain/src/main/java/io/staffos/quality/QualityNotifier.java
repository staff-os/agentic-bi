package io.staffos.quality;

import io.staffos.semantic.model.Dataset;

/** Tells the people responsible that a check started to fail. */
@FunctionalInterface
public interface QualityNotifier {
    void failed(QualityStore.Entry entry, Dataset dataset, QualityResult result);
}
