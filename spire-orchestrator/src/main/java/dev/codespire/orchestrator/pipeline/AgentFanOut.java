package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.orchestrator.repository.AgentFailurePolicy;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** The shapes {@link AgentFanOutStore} reads and writes (review agents, increment 2, V130). */
public final class AgentFanOut {

    private AgentFanOut() {
    }

    /** One fan-out: a review's run on one commit. */
    public record FanOutKey(String reviewId, String commit, int run) {
    }

    /** What every agent command of the fan-out repeats. */
    public record Held(FanOutKey key, long prId, String contextRef, ReviewAgents agents, List<FindingVerdict> verdicts,
                       AgentFailurePolicy policy, Instant deadline) {
    }

    /** An entry to send: its stored agent ({@code ""} for the combined group) and the attempt it is sent as. */
    public record Entry(String agent, int attempt) {
    }

    /** One answer as the store applies it. */
    public record Answer(String agent, int attempt, String failure, boolean retryable) {
    }

    /** What an answer did to its entry; {@code IGNORED} for an entry already settled or another attempt's answer. */
    public enum Recorded { ANSWERED, RETRYING, FAILED, IGNORED }

    /**
     * When a silent entry is recovered, and when it fails (review of PR #502, H-1). Every send happens before the
     * deadline, and a worker starts no call after {@code notAfter} (the deadline) minus its LLM timeout and holds its claim
     * for {@code lease} (that timeout plus a margin), so no answer can be stored later than a lease after the deadline.
     * Then the sweep sends each silent entry a replay-only command, which needs no spend, model or account and announces
     * a stored answer, and sends it again each lease while the entry stays silent, until the ceiling, {@code
     * CEILING_LEASES} leases after the deadline, where an entry whose last replay is a lease old fails. A replay is a
     * send, not a delivery: one lost in the lane is followed by the next. An entry no replay could ever be sent to fails
     * a lease after the ceiling. A paid re-send before the deadline stays as it was.
     */
    public record Silence(Instant now, Duration lease) {

        static final Duration RESEND_LEAD = Duration.ofSeconds(120);
        static final int CEILING_LEASES = 3;

        /** A send at or before this may be followed by another: its handler's claim has ended. */
        Instant resendSince() {
            return now.minus(lease);
        }

        /** A fan-out whose deadline is at or before this can store no more answers: its silent entries are replayed. */
        Instant replayFrom() {
            return now.minus(lease);
        }

        /** A replay sent at or before this had a lease to be answered: another is sent, or past the ceiling it fails. */
        Instant replayAnsweredBy() {
            return now.minus(lease);
        }

        /** A fan-out whose deadline is at or before this sends no further replay and fails a replayed silent entry. */
        Instant ceilingDeadline() {
            return now.minus(lease.multipliedBy(CEILING_LEASES));
        }

        /** A fan-out whose deadline is at or before this fails a silent entry no replay could be sent to. */
        Instant unreplayedCeilingDeadline() {
            return now.minus(lease.multipliedBy(CEILING_LEASES + 1));
        }

        /** A fan-out whose deadline is at or before this is near it: its silent entries are sent again. */
        Instant resendWindow() {
            return now.plus(RESEND_LEAD);
        }
    }

    /** A failed entry and why. */
    public record Failed(String agent, String reason) {
    }

    /** A merge to send: every entry settled. */
    public record MergeReady(Held held, List<String> answered, List<Failed> failed) {
    }

    /** The stored name of an entry: the agent, or {@code ""} for the combined group (null on the wire). */
    static String stored(String agent) {
        return agent == null ? "" : agent;
    }

    /** The wire name of a stored entry: null for the combined group. */
    static String wire(String stored) {
        return stored == null || stored.isEmpty() ? null : stored;
    }
}
