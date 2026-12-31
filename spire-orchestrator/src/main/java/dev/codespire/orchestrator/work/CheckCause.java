package dev.codespire.orchestrator.work;

/** Fixed vocabulary derived from a counted check's own evidence. Never parse the fixer's report into this type. */
public enum CheckCause {
    UNKNOWN(null),
    CODE(null),
    DEPENDENCY_TRANSFER("A dependency download failed during transfer."),
    RUNNER_LOST("The CI runner lost its connection."),
    TIME_LIMIT("The CI job exceeded its execution time limit.");

    private final String explanation;

    CheckCause(String explanation) { this.explanation = explanation; }

    public boolean external() { return explanation != null; }
    public String explanation() { return explanation; }
}
