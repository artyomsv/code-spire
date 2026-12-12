package dev.codespire.contract.review;

/**
 * Why a finding is closed as declined (round-aware re-review, slice 3): a person with push access who is not the
 * reviewer bot said it is wrong, intentional or out of scope. {@code actorId} is the forge's stable id of that person;
 * {@code actorHandle} is the handle seen when they declined, shown in the posted body and never stored on the review
 * stream. A BLOCKER is never declined.
 */
public record Decline(Source source, String actorId, String actorHandle) {

    /** How the decline was seen. */
    public enum Source {
        /** The reconcile answered {@code acknowledged} on a thread a trusted person replied in. */
        RECONCILE,
        /** The reply run withdrew the finding ({@code DECISION: withdrawn}) after a trusted person's reply. */
        REPLY,
        /** A trusted person resolved the bot's thread on the forge. */
        THREAD_RESOLVED
    }
}
