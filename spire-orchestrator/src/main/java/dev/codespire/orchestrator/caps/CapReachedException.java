package dev.codespire.orchestrator.caps;

/**
 * A run refused because a deployment cap fired, carrying which cap and the measured figure.
 *
 * <p>An {@link IllegalStateException} whose message is the refusal's {@link CapRefusal#token()}, so every caller
 * that names a funding refusal by its message (a work item's stored reason) keeps working, and a caller that can show
 * more (a harness review's note) reads {@link #refusal()}.
 */
public final class CapReachedException extends IllegalStateException {

    private final transient CapRefusal refusal;

    public CapReachedException(CapRefusal refusal) {
        super(refusal.token());
        this.refusal = refusal;
    }

    public CapRefusal refusal() {
        return refusal;
    }
}
