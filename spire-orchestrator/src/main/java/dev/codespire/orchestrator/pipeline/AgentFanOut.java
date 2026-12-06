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
     * When a sent entry may still be answered (review of PR #502, H-1). The handler a send reaches holds the agent's
     * claim for at most {@code lease} (the worker's LLM timeout plus its margin); a stored answer whose announcement was
     * lost is replayed only by a later send. So a silent entry is sent again near the deadline and then once per lease,
     * and fails only when its last send's lease and a grace have passed, or at the latest {@code CEILING_LEASES} leases
     * after the deadline.
     */
    public record Silence(Instant now, Duration lease) {

        static final Duration GRACE = Duration.ofSeconds(120);
        static final Duration RESEND_LEAD = Duration.ofSeconds(120);
        static final int CEILING_LEASES = 3;

        /** A send at or before this can no longer be answered by the handler it reached. */
        Instant quietSince() {
            return now.minus(lease).minus(GRACE);
        }

        /** A send at or before this may be followed by another: its handler's claim has ended. */
        Instant resendSince() {
            return now.minus(lease);
        }

        /** A fan-out whose deadline is at or before this fails its silent entries whatever their sends. */
        Instant ceilingDeadline() {
            return now.minus(lease.multipliedBy(CEILING_LEASES));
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
