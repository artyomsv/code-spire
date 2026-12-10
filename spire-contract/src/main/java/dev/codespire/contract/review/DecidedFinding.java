package dev.codespire.contract.review;

/**
 * A finding of this pull request that is closed (declined in its thread, fixed, or no longer applying), carried into a
 * later review so the model does not raise it again. {@code note} is the reconcile verdict's note: for a decline, the
 * person's reason in short. It may quote source, like a finding.
 */
public record DecidedFinding(String path, int line, Severity severity, String message, FindingVerdict.Status status,
                             String note) {
}
