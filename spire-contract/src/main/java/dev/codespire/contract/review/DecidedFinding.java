package dev.codespire.contract.review;

/**
 * A finding of this pull request that a person declined in its thread and the reconcile accepted, carried into a later
 * review so the model does not raise it again. {@code note} is the verdict's note: the person's reason in short. It may
 * quote source, like a finding.
 */
public record DecidedFinding(String path, int line, Severity severity, String message, FindingVerdict.Status status,
                             String note) {
}
