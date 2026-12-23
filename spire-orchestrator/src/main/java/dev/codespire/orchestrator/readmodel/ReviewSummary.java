package dev.codespire.orchestrator.readmodel;

import java.time.Instant;

/**
 * One row of the reviews list (a page of GET /api/reviews).
 * {@code repo} duplicates {@code slug} as the display name; {@code stage} is the
 * active pipeline step index (0..5, or 6 = done).
 */
public record ReviewSummary(
        String id,
        String workspace,
        String slug,
        String repo,
        long pr,
        String title,
        String author,
        String authorId,
        String branch,
        String base,
        String sha,
        String htmlUrl,
        String providerType,
        String status,
        int stage,
        int findings,
        int blockerCount,
        /** How many of {@code findings} were already open before this run — the rest are new here. */
        int carriedOverFindings,
        /** {@code findings} per severity, carried-over ones included: the list's findings badges. */
        SeverityCounts openBySeverity,
        long costMillicents,
        String model,
        String llmType,
        Instant updatedAt,
        boolean answering,
        String prState,
        /** Distinct calls the ledger could not price — lets the UI tell "zero spend" apart from
         *  "some calls have no known price yet" (never conflated into {@code costMillicents}). */
        int unpricedCalls,
        /** When this review was archived, or null while it is live. A third dimension beside
         *  {@code status} and {@code prState}: archiving must not overwrite whether the run
         *  completed or failed, which is the very statistic the row is retained for. */
        Instant archivedAt,
        /** The model produced no usable result — unparseable, or cut off at its output limit.
         *  Carried on the LIST row, not just the detail page, because the list is where the
         *  symptom was observed: a run that reviewed nothing rendered as done with no findings,
         *  byte-identical to a clean pass. An attention row and a detail note do not fix the
         *  surface the operator was actually looking at. */
        boolean degraded,
        /** How the last posted run's verdict was posted on the forge (ADR-047): {@code approved},
         *  {@code changes_requested}, {@code commented}, or null on the legacy path and other forges. */
        String postedVerdict,
        /** The forge's link to that review, or null. */
        String reviewUrl,
        /** Seat-paid work and its API list price, never part of {@code costMillicents}. List only: the detail page
         *  works it out from its charge lines. */
        SeatCost seatCost,
        /** The newest model each payer paid for, so a review paid both ways shows both. List only, like {@code seatCost}. */
        PayerModels payerModels,
        /** How far the head's checks are while the review waits for them, or what they were when it was skipped; null
         *  when unknown and for every other status. List only, like {@code seatCost}. */
        CheckCounts checks,
        /** The review waits for checks that cannot start, because the pull request conflicts with its base. */
        boolean waitsOnConflict) {
}
