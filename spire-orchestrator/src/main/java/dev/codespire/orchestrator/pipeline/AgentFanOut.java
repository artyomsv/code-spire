package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.orchestrator.repository.AgentFailurePolicy;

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
