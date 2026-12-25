package io.staffos.semantic.service;

import java.util.List;

/** The semantic model is inconsistent; the message lists every problem found. */
public class SemanticModelException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final List<String> problems;

    public SemanticModelException(List<String> problems) {
        super("Invalid semantic model:\n- " + String.join("\n- ", problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }
}
