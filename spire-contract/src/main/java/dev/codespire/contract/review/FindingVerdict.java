package dev.codespire.contract.review;

/**
 * The reconcile call's judgment on one prior finding. {@code note} explains a
 * STILL_OPEN gap or a concession — it may quote source, so at-rest storage is
 * encrypted like findings.
 *
 * <p>{@code decline} says who declined an ACKNOWLEDGED finding and how (round-aware re-review, slice 3); null on any
 * other verdict and on a verdict written before it existed.
 */
public record FindingVerdict(String threadRef, String path, int line, Status status, String note, Decline decline) {

    public enum Status { RESOLVED, STILL_OPEN, ACKNOWLEDGED, SUPERSEDED, UNCHANGED }

    /** Convenience: no decline — every verdict but a declined ACKNOWLEDGED one. */
    public FindingVerdict(String threadRef, String path, int line, Status status, String note) {
        this(threadRef, path, line, status, note, null);
    }

    /** The same verdict, naming who declined it and how. */
    public FindingVerdict withDecline(Decline replacement) {
        return new FindingVerdict(threadRef, path, line, status, note, replacement);
    }
}
