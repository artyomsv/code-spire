package dev.codespire.contract.event;

import dev.codespire.contract.command.RecordCommand.RequestReview;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.ThreadRef;

/**
 * Domain events are appended ONLY by the ReviewLifecycle aggregate — the
 * single-writer source of truth (CONTRACT §4, ADR-010).
 */
public sealed interface DomainEvent {

    /**
     * {@code ownClaims}: the worker keeps this round's claims apart from those of earlier rounds of the commit
     * (artyomsv/code-spire#783). False for a push, and for an event from before the field: that round's answers are under
     * the claims every round of the commit shares, and must be found there.
     */
    record ReviewRequested(String commit, String trigger, boolean ownClaims) implements DomainEvent {

        /** A round requested now: its trigger says whether it starts afresh. */
        public ReviewRequested(String commit, String trigger) {
            this(commit, trigger, RequestReview.startsAfresh(trigger));
        }
    }

    /** A newer commit arrived mid-run; the old run is abandoned (workers pre-check staleness, ADR-013). */
    record ReviewSuperseded(String commit) implements DomainEvent {
    }

    /** The aggregate keeps only a digest — findings live in read models (ADR-011). */
    record ReviewOutcomeRecorded(String commit, int findingsCount, String summaryDigest) implements DomainEvent {
    }

    record ReviewCompleted(String commit, String summaryCommentId) implements DomainEvent {
    }

    record ReviewPostingResumed(String commit, int round) implements DomainEvent {
    }

    record ReviewFailedTerminally(String commit, String phase) implements DomainEvent {
    }

    /** PR closed/merged/declined mid-run, or an operator cancelled (ADR-013). */
    record ReviewCancelled(String reason) implements DomainEvent {
    }

    record ThreadOpened(ThreadRef threadRef, String parentCommentId) implements DomainEvent {
    }

    record FollowUpRecorded(ThreadRef threadRef, String commentId) implements DomainEvent {
    }

    /**
     * A finding raised from a conversation rather than from reviewing the diff. Anchor and
     * severity only — replay-safe, no source quoted. The message lives in the encrypted read
     * model, as every other finding's does.
     */
    record ConversationFindingRaised(ThreadRef threadRef, String path, int line, Severity severity,
                                     String triggeringCommentId) implements DomainEvent {
    }

    /**
     * A finding was declined and is closed (round-aware re-review, slice 3): never for a BLOCKER, once per thread.
     * Coordinates and ids only — no message, no reason text, no email; {@code actorId} is the forge's stable id.
     */
    record FindingDeclined(ThreadRef threadRef, String path, int line, Severity severity, Decline.Source source,
                           String actorId, int reviewRound) implements DomainEvent {
    }
}
