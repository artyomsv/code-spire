package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.review.restart.RestartView;

import java.time.Instant;
import java.util.List;

/**
 * The per-PR detail payload (GET /api/reviews/{workspace}/{slug}/{pr}). Flat —
 * carries every {@link ReviewSummary} field plus the detail-only extras — so it
 * matches the frontend's {@code ReviewDetail extends ReviewSummary} shape.
 *
 * <p>{@code findings}/{@code blockerCount} are this RUN's raw counts (the findings card's
 * "+ N more" math depends on that meaning). {@code openFindings}/{@code openBlockers} are the
 * reconciled currently-open counts (this run's new findings + still-open/unchanged
 * reconciliation, deduped) — the same figures the reviews list shows via
 * {@code ReviewProjection.openCounts}, so the header badge agrees with the list row instead of
 * quoting a stale per-run outcome. {@code openBlocking} is that open set counted at the repository's
 * "Block approval at" level ({@code blockApprovalAt}), the figure the verdict and the land gate use.
 *
 * <p>{@code unpricedCalls} travels with {@code chargeLines} for the same reason it travels with the
 * list row's total: the page sums the lines itself, and an unpriced line contributes nothing to that
 * sum. Without the count, a review whose every call was unpriceable renders a confident total that
 * cannot be told apart from an asserted zero — so it is part of the payload, not something the client
 * infers.
 */
public record ReviewDetail(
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
        boolean answering,
        int stage,
        int findings,
        int blockerCount,
        int openFindings,
        int openBlockers,
        Instant updatedAt,
        int attempt,
        List<String> stages,
        List<String> timings,
        List<FindingView> findingsList,
        List<ReconciliationView> reconciliation,
        List<ChargeLineView> chargeLines,
        int unpricedCalls,
        String note,
        String errorDetail,
        List<EventView> events,
        String prState,
        /** When this review was archived, or null while it is live — see {@link ReviewSummary}. An
         *  archived review keeps a fully working detail page, so this qualifies the page rather
         *  than replacing anything on it. */
        Instant archivedAt,
        /** The model produced no usable result — see {@link ReviewSummary}.
         *
         *  <p>Carried here as well as on the summary, and that is not redundancy: these are two
         *  independent records over one wire, and the dashboard's type for this page DERIVES from
         *  its type for the summary. So omitting it here type-checks on both sides and simply
         *  arrives undefined, which renders the detail page as a clean pass — with the note that
         *  explains the run shown nowhere, because that note lives in the branch this flag selects. */
        boolean degraded,
        /** How the last posted run's verdict was posted on the forge (ADR-047) — see {@link ReviewSummary}.
         *  Carried here as well as on the summary for the reason {@code degraded} gives: two independent
         *  records over one wire, and a field added to one arrives undefined from the other. */
        String postedVerdict,
        /** The forge's link to that review, or null. */
        String reviewUrl,
        /** The open findings at or above {@code blockApprovalAt}: what makes this review Request changes and
         *  holds a factory land (V115). Equal to {@code openBlockers} at {@code BLOCKER}. Detail only: the list
         *  row keeps {@code openBlockers}, and the dashboard's {@code ReviewDetail} type declares this itself. */
        int openBlocking,
        /** The review's repository's "Block approval at": {@code BLOCKER}, {@code MAJOR} or {@code MINOR};
         *  {@code BLOCKER} when the review has no known repository. */
        String blockApprovalAt,
        /** The automatic restart of this failed review's current round (V139), or null when it has none. */
        RestartView restart,
        /** The new findings the rounds did not post (severity ladder), the newest round first; they do not block. */
        List<DeferredFindingView> deferred,
        /** The review waits for checks that cannot start — see {@link ReviewSummary}. */
        boolean waitsOnConflict,
<<<<<<< HEAD
        dev.codespire.orchestrator.pipeline.PostingRetry.Binding postingRetry,
        String postingUnavailable) {
=======
        /** The round of the run whose header the row holds (V121), null on a row from before it. The page compares it
         *  with a run's own round, so an earlier round's failure is never shown as this round's. */
        Integer runRound) {
>>>>>>> spire-base-ac4df5e2122da32be2985b1e39fd06419f2cf4aa

    /** A finding a round did not post: its round, the commit it was found at, its place and its severity slug. */
    public record DeferredFindingView(int round, String commit, String path, int line, String severity, String message) {
    }

    /**
     * A finding as the UI renders it: severity slug, "path:line" location, message, and the SCM
     * thread it owns ({@code threadRef}, null when it has no conversation / predates thread linking).
     *
     * <p>{@code origin} is null for a finding the review produced from the diff — which is every row
     * written before conversation findings existed — and {@code "conversation"} for one a human filed
     * with {@code /finding}. Provenance differs, and a reader should not have to guess which they are
     * looking at.
     */
    public record FindingView(String sev, String loc, String msg, String threadRef, String origin) {

        /** A review-derived finding: the common case, and what a stored row without the field is. */
        public FindingView(String sev, String loc, String msg, String threadRef) {
            this(sev, loc, msg, threadRef, null);
        }
    }

    /** One reconciliation verdict (ADR-019) as the UI renders it: the prior finding's severity/
     *  location/message, the verdict {@code status} ("still open" | "resolved" | "acknowledged" |
     *  "superseded"), the LLM's {@code note}, the owning SCM thread ({@code threadRef}, null when the
     *  prior finding was never posted), and whether that thread is now resolved on the SCM side.
     *
     *  <p>{@code origin} carries {@link FindingView#origin()} forward from the prior finding this
     *  verdict judges. A conversation finding stops being a fresh entry the round after it is filed
     *  and becomes one of these, so without it the provenance badge would exist only for one round
     *  and vanish for the rest of the PR's life. Null for a review-derived finding, an unmatched
     *  verdict, and every row stored before the field existed. */
    public record ReconciliationView(String sev, String loc, String msg, String status, String note,
                                     String threadRef, boolean resolvedThread, String origin) {
    }

    /**
     * One token dimension of one LLM call, priced. {@code costMillicents} is null exactly when
     * {@code pricingMode} is "UNKNOWN" — never 0, which would be indistinguishable from an UNMETERED
     * model's asserted zero.
     *
     * <p><b>The per-token RATE is deliberately absent.</b> A rate is operator-entered configuration, and
     * ADR-022's third rule makes every registry admin-only <em>including its reads</em> — which is why
     * {@code LlmModelResource} refuses a viewer. This payload is served to viewers, so carrying the rate
     * put the same value on both sides of that rule; and while a cost and a token count were already
     * viewer-visible (making INPUT/OUTPUT rates solvable), {@code CACHED_INPUT}/{@code CACHE_WRITE}/
     * {@code REASONING} had no such counterpart. Dropping it rather than nulling it per role keeps one
     * payload shape for both roles: a shape that varies by caller is the class of bug that already
     * shipped here once, where a field absent from the wire read as {@code undefined} and silently
     * disabled the qualifier it controlled. The consequence, stated: a review page no longer shows the
     * rate that produced its figure. The ledger row still carries it — that is what makes a historical
     * cost reproducible — and the current rate is on the admin-only Models page.
     *
     * <p>{@code callRef} is the ledger's own call identity ({@code UNIQUE (call_ref, token_type)}) — the
     * UI groups lines back into calls by it rather than by {@code pricedAt}, because that identity is
     * what defines a call. {@code pricedAt} would now agree (one call's lines are written in one
     * transaction, so they share {@code now()}), but agreeing by side effect is not the same as being
     * the key: two calls of the same review can share a timestamp, and only {@code call_ref} tells them
     * apart.
     *
     * <p>{@code kind}, {@code tokenType} and {@code pricingMode} are Strings here, not the enums they
     * mirror, deliberately: this is an outbound view read straight from the ledger, whose CHECK
     * constraints already restrict those columns. The enums exist to protect the WRITE path, where a
     * typo'd literal costs a lost charge; a display type has nothing to lose by carrying the stored
     * value verbatim, and typing it would force this record to be defined after the enums rather than
     * alongside the query that fills it.
     *
     * <p>{@code seat} says a subscription seat paid the line; {@code listCostMillicents} is then what it would have
     * cost on an API key, null when no rate is known. It is a cost and not a rate, like {@code costMillicents}.
     */
    public record ChargeLineView(String callRef, String kind, String model, String tokenType, int tokens,
                                 Long costMillicents, String pricingMode, String pricedAt,
                                 boolean seat, Long listCostMillicents) {
    }

    /**
     * One line of the review's scoped event stream. {@code ts}/{@code at}: see above. {@code threadRef}
     * is the SCM thread a conversation turn belongs to (null otherwise); {@code threadKind} classifies it
     * as "finding" | "summary" | "mention" for the UI (null for non-conversation turns).
     */
    /**
     * {@code loc} is {@code path:line} when the event's thread sits somewhere in the diff, else null.
     *
     * <p>Present so a conversation the bot did not start can still be shown as anchored. The UI places
     * a conversation by matching {@code threadRef} against the threads a FINDING owns, so a
     * human-started thread on a line had nowhere to go and rendered as though it had no location at
     * all — even once the read model knew exactly where it was.
     *
     * <p>{@code commentId} (V122) is the person's reply a conversation event belongs to, so the dashboard ends each
     * pending reply with its own answer or decline; null on other events and on rows stored before V122.
     */
    public record EventView(String ts, String at, String lane, String type, String det,
                            String threadRef, String threadKind, String loc, String commentId) {
    }
}
