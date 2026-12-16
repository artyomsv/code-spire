package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.llm.RoundPrompts;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import dev.codespire.orchestrator.llm.ReviewRuns;
import dev.codespire.orchestrator.review.checks.ChecksWaitStore;
import dev.codespire.orchestrator.settings.ReviewRoundLimit;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * What the repository's settings make of a generated review before it is posted: the verdict (ADR-047 D4, "Block
 * approval at", V115), whether the worker labels it (V120), and whether it started before its checks finished (V121).
 * Package-private, built by {@link ResultSaga} from its own collaborators, so the saga's hand-written test fakes reach
 * it unchanged; moved out of the saga, which already held more than a reader can.
 *
 * <p>Lambdas, not method references, throughout: a method reference dereferences its receiver when it is built, so
 * an empty repository id would still touch the registries (and a test fake that never set them would throw before the
 * decision ran).
 */
final class ReviewPostSettings {

    /** What a review started on the check timeout says before its own summary (review waits for CI). */
    static final String CHECKS_UNFINISHED_NOTICE = "**CI had not finished when this review started.** The checks on "
            + "this commit were still pending after 60 minutes, so this review does not approve.\n\n";
    /** What a review started on the timeout says when its checks could not be read at all (V121). */
    static final String CHECKS_UNREADABLE_NOTICE = "**The checks on this commit could not be read** for 60 minutes, so "
            + "whether CI passed is unknown and this review does not approve.\n\n";
    /** What a review says when its run could not be identified, so whether its CI had finished is unknown. */
    static final String CHECKS_UNCONFIRMED_NOTICE = "**Whether CI had finished could not be confirmed for this review,** "
            + "so it does not approve.\n\n";

    /** The CI hold of the run being posted (V121), resolved once for the verdict, the notice and the label. */
    private enum CiHold { NONE, UNFINISHED, UNREADABLE, UNCONFIRMED }

    /** The saga's collaborators this reads. */
    record Sources(ReviewProjection projection, RepositoryRegistry repositories, RepositoryAccounts repositoryAccounts,
                   ChecksWaitStore checksWaits, ReviewRuns runs, ReviewRoundLimit roundLimit) {
    }

    /** The length of a commit as the round line shows it. */
    private static final int SHORT_SHA = 7;

    private final Sources sources;
    private CiHold hold;
    /** The round line {@link #posted} writes, set by {@link #decide}: a delta read or a raised level; else null. */
    private String roundLine;
    /**
     * Whether this post's result came from a review worker from before the round limit posted Majors (its
     * {@code limitHeld} counts Majors it listed and did not post): such a result never approves. Kept for one release,
     * for a result in flight or re-emitted from an old worker's claim during the upgrade
     * (docs/superpowers/specs/2026-12-16-round-limit-blockers-and-majors-design.md §4).
     */
    private boolean oldWorkerHold;

    ReviewPostSettings(Sources sources) {
        this.sources = sources;
    }

    /**
     * ADR-047 D4: decided here because the projection's open count at the repository's "Block approval at"
     * (V115) is what the land gate reads, and it is already right at this point (recordOpenFindings ran first).
     * An unknown repository counts at BLOCKER. A review that started before its checks finished never approves, nor
     * does one that did not see its whole diff (PR 456).
     */
    ReviewVerdictDecision.Decision decide(ReviewGenerated generated, ReviewResult visible) {
        String reviewId = generated.reviewId();
        Optional<UUID> repositoryId = sources.projection().repositoryIdOf(reviewId);
        Boolean setting = repositoryId.flatMap(id -> sources.repositories().reviewerMayApprove(id)).orElse(null);
        BlockApprovalAt level = repositoryId.flatMap(id -> sources.repositories().blockApprovalAt(id))
                .orElse(BlockApprovalAt.DEFAULT);
        boolean identityKnown = repositoryId.map(id -> sources.repositoryAccounts().reviewerIdentityKnown(id))
                .orElse(false);
        // Round-aware re-review: from the repository's threshold only Major and above block. Only Minor can be
        // raised, so no other level reads the round unless the round line names the delta it read.
        // The round limit's line is written at every level, so a limit that is set reads the round too.
        Optional<ReviewRound> round = level == BlockApprovalAt.MINOR || visible.deltaFrom() != null || limitSet()
                ? new ReviewRounds(sources.runs(), sources.projection(), sources.repositories())
                        .limitedBy(sources.roundLimit()).of(reviewId)
                : Optional.empty();
        BlockApprovalAt effective = ReviewRounds.effectiveLevel(level, round);
        int openBlocking = sources.projection().openBlocking(reviewId, effective);
        String raised = effective == level ? null : "round " + round.orElseThrow().number() + ", repository level "
                + level.name().toLowerCase(Locale.ROOT);
        roundLine = roundLine(round.orElse(null), visible.deltaFrom(), effective == level ? null
                : levelSentence(round.orElseThrow(), noLongerBlocking(reviewId, level, openBlocking)));
        ReviewVerdictDecision.Decision decision = ReviewVerdictDecision.decide(new ReviewVerdictDecision.VerdictFacts(
                visible.degraded(), openBlocking, effective, setting, identityKnown, raised));
        ReviewVerdictDecision.Decision held = switch (ciHold(generated)) {
            case NONE -> decision;
            case UNFINISHED, UNREADABLE -> ReviewVerdictDecision.holdForUnfinishedChecks(decision);
            case UNCONFIRMED -> ReviewVerdictDecision.holdForUnconfirmedChecks(decision);
        };
        ReviewVerdictDecision.Decision whole =
                ReviewVerdictDecision.isPartial(visible) ? ReviewVerdictDecision.holdForPartialReview(held) : held;
        // A review whose agent did not finish never approves either (review agents, spec §6).
        ReviewVerdictDecision.Decision finished = ReviewVerdictDecision.hasFailedAgents(visible)
                ? ReviewVerdictDecision.holdForFailedAgents(whole) : whole;
        oldWorkerHold = visible.limitHeld() > 0;
        return oldWorkerHold ? ReviewVerdictDecision.holdForRoundLimit(finished) : finished;
    }

    /** Whether {@link #decide} held this post for an older worker's result: its head is marked for the land gate. */
    boolean olderWorkerHold() {
        return oldWorkerHold;
    }

    /** Whether a round limit is set; a hand-built test saga has none. */
    private boolean limitSet() {
        return sources.roundLimit() != null && sources.roundLimit().current() != ReviewRound.NO_LIMIT;
    }

    /** How many open findings the raise stopped counting; 0 (the line without a count) when the read fails. */
    private int noLongerBlocking(String reviewId, BlockApprovalAt level, int openBlocking) {
        try {
            return sources.projection().openBlocking(reviewId, level) - openBlocking;
        } catch (RuntimeException unreadable) { // only the summary needs it, so it never stops the post
            return 0;
        }
    }

    /** What a review whose level was raised says first, with no delta named. */
    static String roundLine(ReviewRound round, int noLongerBlocking) {
        return roundLine(round, null, levelSentence(round, noLongerBlocking));
    }

    /**
     * What a later round says first (round-aware re-review, spec §7): its number, the head it read the change since
     * (a delta round; missing until the live test on spire-test #119), and the raised level. Null when it has neither;
     * no number when the round could not be read ({@code round} null).
     */
    static String roundLine(ReviewRound round, String deltaFrom, String levelSentence) {
        if (round != null && round.atLimit()) {
            return limitLine(round, deltaFrom);
        }
        List<String> parts = new ArrayList<>();
        if (RoundPrompts.isCommitId(deltaFrom)) {
            parts.add("Reviewed the changes since `" + deltaFrom.substring(0, SHORT_SHA) + "`.");
        }
        if (levelSentence != null) {
            parts.add(levelSentence);
        }
        if (parts.isEmpty()) {
            return null;
        }
        String number = round == null ? "" : "**Round " + round.number() + ".** ";
        return number + String.join(" ", parts) + "\n\n";
    }

    /**
     * The round limit's line (slice 4, spec §7), written in every round at the limit whatever the level or the delta;
     * it replaces the threshold sentence, which would name the threshold of a Never repository as round 0.
     */
    static String limitLine(ReviewRound round, String deltaFrom) {
        String line = "**Round " + round.number() + ", round limit.** From this round only a new Blocker, or a new "
                + "Major on a changed line, is posted.";
        if (RoundPrompts.isCommitId(deltaFrom)) {
            line += " Reviewed the changes since `" + deltaFrom.substring(0, SHORT_SHA) + "`.";
        }
        return line + "\n\n";
    }

    /** The threshold, and how many open findings below Major no longer block. */
    private static String levelSentence(ReviewRound round, int noLongerBlocking) {
        String line = "From round " + round.majorBlocksFrom() + " only findings at Major and above block this "
                + "pull request";
        if (noLongerBlocking == 1) {
            line += "; 1 open finding below Major does not";
        } else if (noLongerBlocking > 1) {
            line += "; " + noLongerBlocking + " open findings below Major do not";
        }
        return line + ".";
    }

    /**
     * The result as posted: a review started before its checks finished says so ahead of its summary, then a review
     * whose blocking level was raised says so (the CI notice stays first).
     */
    ReviewResult posted(ReviewGenerated generated, ReviewResult visible) {
        ReviewResult withRound = roundLine == null ? visible
                : visible.withSummary(roundLine + Objects.toString(visible.summary(), ""));
        return withCiNotice(generated, withRound);
    }

    private ReviewResult withCiNotice(ReviewGenerated generated, ReviewResult visible) {
        CiHold held = ciHold(generated);
        if (held == CiHold.NONE) return visible;
        String notice = switch (held) {
            case UNFINISHED -> CHECKS_UNFINISHED_NOTICE;
            case UNREADABLE -> CHECKS_UNREADABLE_NOTICE;
            default -> CHECKS_UNCONFIRMED_NOTICE;
        };
        return visible.withSummary(notice + Objects.toString(visible.summary(), ""));
    }

    /**
     * The repository's "Verdict labels" (V120); off for an unknown repository. The worker labels from the assessment,
     * as before V121 (ADR-047: "Reviewer may approve" off still labels approved). An approving review that started
     * before its checks finished, whose run cannot be identified, that did not see its whole diff (PR 456), or one of
     * whose agents did not finish (review agents, spec §6) sends no
     * label command, so no {@code review: approved} reaches a review that does not approve; a blocking one still
     * labels {@code review: changes-requested}, which an unfinished build or a partial review does not weaken.
     */
    boolean verdictLabels(ReviewGenerated generated, ReviewVerdictDecision.Decision decision) {
        boolean on = sources.projection().repositoryIdOf(generated.reviewId())
                .flatMap(id -> sources.repositories().verdictLabels(id)).orElse(false);
        boolean approvalHeld = ciHold(generated) != CiHold.NONE || ReviewVerdictDecision.isPartial(generated.result())
                || ReviewVerdictDecision.hasFailedAgents(generated.result()) || oldWorkerHold;
        return on && !(decision.assessment() == ReviewVerdict.APPROVE && approvalHeld);
    }

    /**
     * Whether this very run (its head and round) started on the check timeout (V121); never for an unknown repository.
     * A review that never started a run on this head before its checks finished (every "Immediately" repository and
     * every forge with no check read) takes master's path with no further read. An earlier round's hold on the same
     * head is not this run's. A round that cannot be read leaves a hold on the head unresolved, which never approves.
     * Resolved once.
     */
    private CiHold ciHold(ReviewGenerated generated) {
        if (hold == null) {
            hold = sources.projection().repositoryIdOf(generated.reviewId()).map(id -> resolveHold(generated))
                    .orElse(CiHold.NONE);
        }
        return hold;
    }

    private CiHold resolveHold(ReviewGenerated generated) {
        Optional<ChecksWaitStore.Hold> held = sources.checksWaits().holdOn(generated.reviewId(), generated.commit());
        if (held.isEmpty()) return CiHold.NONE;
        int round = sources.runs().roundOrUnknown(generated.reviewId());
        if (round == ReviewRuns.UNKNOWN_RUN) return CiHold.UNCONFIRMED;
        if (held.orElseThrow().round() != round) return CiHold.NONE;
        return held.orElseThrow().readFailure() == null ? CiHold.UNFINISHED : CiHold.UNREADABLE;
    }
}
