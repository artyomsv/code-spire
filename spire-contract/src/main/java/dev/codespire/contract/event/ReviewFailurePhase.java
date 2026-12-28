package dev.codespire.contract.event;

/** The phases of a {@code ReviewFailed} that more than one service has to know. */
public final class ReviewFailurePhase {

    /** Posting failed, and the review may be on the forge all the same. */
    public static final String POST_COMMENTS = "post-comments";

    /** The forge refused the review for a limit of its own: this try left no review there. */
    public static final String POST_REFUSED = "post-refused";

    private ReviewFailurePhase() {
    }
}
