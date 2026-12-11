package dev.codespire.contract.review;

/**
 * A finding of this pull request that a person declined in its thread and the reconcile accepted, carried into a later
 * review so the model does not raise it again. {@code note} is the verdict's note: the person's reason in short. It may
 * quote source, like a finding.
 */
public record DecidedFinding(String threadRef, String path, int line, Severity severity, String message,
                             FindingVerdict.Status status, String note, Decline decline) {

    /**
     * Convenience: no thread and no decline — every entry written before slice 3 named them. {@code threadRef} lists a
     * thread once in the posted body; {@code decline} says who declined it and how, and only an entry with one is
     * matched against new findings.
     */
    public DecidedFinding(String path, int line, Severity severity, String message, FindingVerdict.Status status,
                          String note) {
        this(null, path, line, severity, message, status, note, null);
    }
}
