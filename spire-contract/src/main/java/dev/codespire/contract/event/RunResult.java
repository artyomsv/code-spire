package dev.codespire.contract.event;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.work.HarnessPayer;
import dev.codespire.contract.work.StepSummary;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** What the run worker reports back on {@code cs.run-results}, keyed by {@code runId}. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = RunResult.RunStarted.class, name = "RunStarted"),
        @JsonSubTypes.Type(value = RunPublicationClaimed.class, name = "RunPublicationClaimed"),
        @JsonSubTypes.Type(value = RunPublicationParked.class, name = "RunPublicationParked"),
        @JsonSubTypes.Type(value = RunResult.RunWorkReady.class, name = "RunWorkReady"),
        @JsonSubTypes.Type(value = RunWorkArtifact.class, name = "RunWorkArtifact"),
        @JsonSubTypes.Type(value = RunReviewArtifact.class, name = "RunReviewArtifact"),
        @JsonSubTypes.Type(value = RunResult.RunFinished.class, name = "RunFinished"),
        @JsonSubTypes.Type(value = RunResult.RunFailed.class, name = "RunFailed"),
        @JsonSubTypes.Type(value = RunCredentialObserved.class, name = "RunCredentialObserved"),
        @JsonSubTypes.Type(value = RunWorkStoreUnavailable.class, name = "RunWorkStoreUnavailable"),
        @JsonSubTypes.Type(value = RunWorkHeldElsewhere.class, name = "RunWorkHeldElsewhere")
})
<<<<<<< HEAD
public sealed interface RunResult permits RunResult.RunStarted, RunPublicationClaimed, RunPublicationParked, RunResult.RunWorkReady, RunWorkArtifact, RunReviewArtifact,
        RunResult.RunFinished, RunResult.RunFailed, RunCredentialObserved, RunWorkStoreUnavailable {
=======
public sealed interface RunResult permits RunResult.RunStarted, RunResult.RunWorkReady, RunWorkArtifact, RunReviewArtifact,
        RunResult.RunFinished, RunResult.RunFailed, RunCredentialObserved, RunWorkStoreUnavailable, RunWorkHeldElsewhere {
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e

    String runId();

    /**
     * The pool member the run's command was sent with, null when nobody knows it: a command that named none, an older
     * worker, or a watchdog that holds no command. Every result that is charged carries it, because the start that
     * names it too can be the one record the broker refuses.
     */
    default HarnessPayer payer() {
        return null;
    }

    /** Rebuild naming who paid. Not a default on purpose: a new result must decide whether it carries a payer. */
    RunResult withPayer(HarnessPayer member);

    /**
     * @param payer the pool member the command this worker ran was sent with, null when it named none. A dispatch can be
     *              sent twice with two members, so this is what settles which one pays.
     */
    record RunStarted(String runId, String providerRunId, HarnessPayer payer) implements RunResult {

        /** A start that names no payer; absent on the wire, from an older worker, reads the same. */
        public RunStarted(String runId, String providerRunId) {
            this(runId, providerRunId, null);
        }

        public RunStarted {
            Objects.requireNonNull(runId, "runId");
        }

        @Override
        public RunStarted withPayer(HarnessPayer member) {
            return new RunStarted(runId, providerRunId, member);
        }
    }

    /**
     * A completed build whose checkpoint remains unpublished. This is not a terminal publication
     * result. The same measured token map rides the eventual terminal result under the same charge
     * key; active wall time excludes the human hold between these two observations.
     *
     * <p>{@code stepSummary} is what the agent said it decided (M4 slice 8, §6.8), already capped and scrubbed by the
     * worker. Null means the build handed over none, or none that was a JSON object: the orchestrator records that as
     * {@code summary_missing}, never as an empty summary. A ready written before the field existed reads as null.
     * The six-component constructor carries none; rebuild through {@link #withStepSummary}, which enumerates the
     * components once, next to the record.
     *
     * <p>{@code startFromHead} is the checkpoint head the build started from (M4 slice 3, A2), null for a build from the
     * base; the orchestrator refuses a plan step's ready whose start is not the one it chose. Set through
     * {@link #withStartFromHead}.
     *
     * <p>{@code empty} says the held publisher saw no commit at all (M4 slice 3, §6.7, A3): a plan step that changed
     * nothing, reported at the head it started from. Only a step started from the base can be empty this way; a
     * checkpoint-started idle step still bundles its start and is judged empty by the orchestrator. A ready written
     * before the field existed reads as false. Set through {@link #withEmpty}.
     *
     * <p>{@code heldIn} says where the build is kept. Null, from an older worker, means a disk. Set through
     * {@link #withHeldIn}.
     */
    record RunWorkReady(String runId, dev.codespire.contract.work.WorkRunBinding work, String head,
                        List<String> changedPaths, Map<String, Long> tokenUsage,
                        long activeWallSeconds, dev.codespire.contract.work.StepSummary stepSummary,
                        String startFromHead, boolean empty, List<EgressAttempt> egress,
                        HarnessPayer payer, HeldIn heldIn) implements RunResult {
        public RunWorkReady {
            egress = RunResultRules.egress(egress);
            RunResultRules.requireIdentity(runId, work, head);
            changedPaths = RunResultRules.paths(changedPaths);
            tokenUsage = RunResultRules.usage(tokenUsage);
            RunResultRules.requireTime(activeWallSeconds);
            RunResultRules.requireStart(startFromHead, head, empty);
        }

        public RunWorkReady(String runId, dev.codespire.contract.work.WorkRunBinding work, String head,
                            List<String> changedPaths, Map<String, Long> tokenUsage, long activeWallSeconds) {
            this(runId, work, head, changedPaths, tokenUsage, activeWallSeconds, null, null, false, List.of(), null);
        }

        /** Every ready written before a build could be in a build store. */
        public RunWorkReady(String runId, dev.codespire.contract.work.WorkRunBinding work, String head,
                            List<String> changedPaths, Map<String, Long> tokenUsage, long activeWallSeconds,
                            dev.codespire.contract.work.StepSummary stepSummary, String startFromHead, boolean empty,
                            List<EgressAttempt> egress, HarnessPayer payer) {
            this(runId, work, head, changedPaths, tokenUsage, activeWallSeconds, stepSummary, startFromHead, empty, egress, payer, null);
        }

        /** Rebuild carrying the agent's step summary, enumerating the components once. */
        public RunWorkReady withStepSummary(dev.codespire.contract.work.StepSummary summary) {
            return new RunWorkReady(runId, work, head, changedPaths, tokenUsage, activeWallSeconds, summary, startFromHead, empty, egress, payer, heldIn);
        }

        /** Rebuild carrying the head the build started from, enumerating the components once. */
        public RunWorkReady withStartFromHead(String start) {
            return new RunWorkReady(runId, work, head, changedPaths, tokenUsage, activeWallSeconds, stepSummary, start, empty, egress, payer, heldIn);
        }

        /** Rebuild saying whether the build committed nothing, enumerating the components once. */
        public RunWorkReady withEmpty(boolean nothingCommitted) {
            return new RunWorkReady(runId, work, head, changedPaths, tokenUsage, activeWallSeconds, stepSummary, startFromHead, nothingCommitted, egress, payer, heldIn);
        }

        /** Rebuild carrying what the agent asked its egress proxy for, enumerating the components once. */
        public RunWorkReady withEgress(List<EgressAttempt> attempts) {
            return new RunWorkReady(runId, work, head, changedPaths, tokenUsage, activeWallSeconds, stepSummary, startFromHead, empty, attempts, payer, heldIn);
        }

        /** Rebuild saying where the build is kept, enumerating the components once. Null reads as a disk that nobody named. */
        public RunWorkReady withHeldIn(HeldIn place) {
            return new RunWorkReady(runId, work, head, changedPaths, tokenUsage, activeWallSeconds, stepSummary, startFromHead, empty, egress, payer, place);
        }

        @Override
        public RunWorkReady withPayer(HarnessPayer member) {
            return new RunWorkReady(runId, work, head, changedPaths, tokenUsage, activeWallSeconds, stepSummary, startFromHead, empty, egress, member, heldIn);
        }
    }

    /**
     * One path the push gate refused, and what the run did to it.
     *
     * <p><b>The kind is the point.</b> "ci.yml was blocked" does not tell an operator whether the
     * factory edited that workflow or deleted it, and after M2 dispatches agents at real findings
     * that distinction is the difference between a bad fix and an attempt to remove what reviews
     * the fix. The publisher has always emitted it, three modules argued in their javadocs for
     * carrying it, and the worker parsed it out of the JSON and threw it away.
     *
     * <p><b>{@code kind} is a String, not an enum, and that is deliberate.</b> The enum is
     * {@code ChangeKind} in {@code spire-workspace}, and this module depends on nothing — it is the
     * base every service builds on. Mirroring the enum here would create two closed sets to keep in
     * step, which is the drift {@code RunFailureCause} exists to prevent rather than to repeat. The
     * value is a string on the wire either way, since the publisher writes JSON.
     *
     * <p>Null means the producer did not say. That is a real state: a row written before this
     * change carries a path and no kind, and inventing one would be worse than admitting it.
     */
    record BlockedChange(String path, String kind) {

        public BlockedChange {
            Objects.requireNonNull(path, "path");
        }
    }

    /**
     * One host the unit asked an egress proxy for. Hosts and ports only: the log is agent-controlled text. A result
     * written before the list existed reads as empty. {@code allowed} is false where the proxy refused; {@code unreached}
     * where it let the request through and no connection was made. {@code source} is {@link #MODEL} for the harness's
     * own hosts, {@link #WEB} for what the agent opened under the repository's internet setting.
     */
    record EgressAttempt(String host, int port, boolean allowed, boolean unreached, String source) {
        public static final String MODEL = "model", WEB = "web";
        public EgressAttempt(String host, int port, boolean allowed) { this(host, port, allowed, false, MODEL); }
        public EgressAttempt {
            if (host == null || host.isBlank()) throw new IllegalArgumentException("An egress attempt names its host");
            if (port < 1 || port > 65535) throw new IllegalArgumentException("Not a port: " + port);
            source = source == null ? MODEL : source;
            if (!source.equals(MODEL) && !source.equals(WEB)) throw new IllegalArgumentException("Not an egress source");
        }
    }

    /**
     * A finished run.
     *
     * <p>{@code pushedRef} is null when the gate refused, and {@code blocked} then names each path and what was done to it.
     *
     * <p><b>{@code changedPaths} deliberately carries no kind.</b> Nothing reads it but a count in
     * one log line: it is not stored, not projected and not shown. {@code blocked} is what the operator reads.
     *
     * <p><b>{@code tokenUsage} is nullable, and null IS unknown.</b> A flag beside the numbers could
     * disagree with them, and a consumer that ignored it would price a run nobody measured.
     *
     * <p>The map is keyed by the neutral token-bucket NAME: the enum lives in {@code spire-harness}, and
     * {@code TokenBucketMatchesLedgerDimensionsTest} keeps the two from drifting.
     *
     * <p><b>{@code agentUnobserved} carries two facts.</b> A run can put its
     * work on the branch and still not have finished: the agent overran its wall clock, or the
     * runtime could not read its exit. Reporting that as a failure hid delivered work; reporting it
     * as an ordinary finish asserted a clean delivery for a run whose agent was killed mid-thought.
     * So the result carries both: the work IS on the branch, and the run is NOT complete.
     *
     * <p>Both this field and {@code blocked}, once {@code List<String> blockedPaths}, changed without an
     * {@code eventVersion} (ADR-013): {@code RunResult} is a bus type under ADR-014 short retention, never
     * written to the event store and never replayed. Old JSON reads a missing flag as "observed", which is what it meant.
     *
     * <p>A refused result of an old worker has no {@code blocked}, so it fails to deserialize and goes to
     * {@code cs.dlq}, visible and replayable. That is the right failure: defaulting the field to empty
     * would make {@link #refused()} answer false for a run the gate DID refuse, and the row would
     * be written as "delivered nothing" — a silent lie in place of a loud stop.
     *
     * <p>The shorter constructors name no payer, which the worker adds in one place before it
     * sends ({@link #withPayer}), or no {@code stepSummary}: a held build the gate refused adds it
     * (artyomsv/code-spire#694), null when the agent wrote none. They are for a new result only.
     * Rebuild through the withers: a shorter constructor silently drops the components it does not name.
     */
    record RunFinished(String runId, String pushedRef, List<String> changedPaths,
                       List<BlockedChange> blocked, Map<String, Long> tokenUsage,
                       boolean agentUnobserved, List<EgressAttempt> egress,
                       HarnessPayer payer, StepSummary stepSummary) implements RunResult {

        /** A new result, before the worker names who paid. */
        public RunFinished(String runId, String pushedRef, List<String> changedPaths, List<BlockedChange> blocked,
                           Map<String, Long> tokenUsage, boolean agentUnobserved, List<EgressAttempt> egress) {
            this(runId, pushedRef, changedPaths, blocked, tokenUsage, agentUnobserved, egress, null, null);
        }

        /** A result as it was before {@code stepSummary}. */
        public RunFinished(String runId, String pushedRef, List<String> changedPaths, List<BlockedChange> blocked,
                           Map<String, Long> tokenUsage, boolean agentUnobserved, List<EgressAttempt> egress, HarnessPayer payer) {
            this(runId, pushedRef, changedPaths, blocked, tokenUsage, agentUnobserved, egress, payer, null);
        }

        public RunFinished {
            Objects.requireNonNull(runId, "runId");
            egress = RunResultRules.egress(egress);
            changedPaths = List.copyOf(Objects.requireNonNull(changedPaths, "changedPaths"));
            blocked = List.copyOf(Objects.requireNonNull(blocked, "blocked"));
            tokenUsage = RunResultRules.usage(tokenUsage);
            RunResultRules.requireOneEnd(pushedRef, blocked);
        }

        /** Whether the harness reported usage at all. Never infer this from a count. */
        public boolean usageIsKnown() {
            return tokenUsage != null;
        }

        /** Whether the push gate refused this run. */
        public boolean refused() {
            return pushedRef == null && !blocked.isEmpty();
        }

        /** Whether this run both delivered work and left the agent's own outcome unobserved. */
        public boolean deliveredUnfinished() {
            return agentUnobserved && pushedRef != null;
        }

        /** Rebuild carrying a different observation flag, enumerating the components once. */
        public RunFinished withAgentUnobserved(boolean unobserved) {
            return new RunFinished(runId, pushedRef, changedPaths, blocked, tokenUsage, unobserved, egress, payer, stepSummary);
        }

        /** Rebuild carrying what the agent asked its egress proxy for, enumerating the components once. */
        public RunFinished withEgress(List<EgressAttempt> attempts) {
            return new RunFinished(runId, pushedRef, changedPaths, blocked, tokenUsage, agentUnobserved, attempts, payer, stepSummary);
        }

        @Override
        public RunFinished withPayer(HarnessPayer member) {
            return new RunFinished(runId, pushedRef, changedPaths, blocked, tokenUsage, agentUnobserved, egress, member, stepSummary);
        }

        /** Rebuild carrying what the agent said it left, enumerating the components once. */
        public RunFinished withStepSummary(StepSummary summary) {
            return new RunFinished(runId, pushedRef, changedPaths, blocked, tokenUsage, agentUnobserved, egress, payer, summary);
        }
    }

    /**
     * A run that did not deliver.
     *
     * <p><b>{@code tokenUsage} is nullable, and null IS unknown</b> — the same contract as
     * {@link RunFinished}, and it is here for a reason that is easy to miss: a failure is not a
     * free outcome. An agent can work for an hour and then have its push rejected, so the tokens
     * were bought whatever the run's verdict. Without this the deployment's rolling spend window
     * was blind to exactly the runs most likely to be run again — under-counted precisely where
     * it is about to be charged a second time.
     *
     * <p>It is genuinely null for a failure raised before anything ran (a command refused at
     * validation), which is why the field cannot be made required: "spent nothing" and "spent an
     * amount nobody measured" are different facts and the ledger prices them differently. The
     * ledger tells them apart by the CAUSE rather than by this field, since a post-agent failure
     * with unmeasured usage must still be charged — see {@code RunFailureCause.agentMayHaveSpent}.
     *
     * <p>{@code stepSummary} is what the agent of a held build wrote before the failure, null when there is none.
     *
     * <p>Rebuild through the withers rather than the shorter constructor, which is for a new result
     * that does not name who paid yet — adding a component to a wire record silently drops it at
     * every rebuild site while a convenience constructor stays valid.
     */
    record RunFailed(String runId, String cause, String detail, boolean retryable,
                     Map<String, Long> tokenUsage, List<EgressAttempt> egress,
<<<<<<< HEAD
                     HarnessPayer payer, StepSummary stepSummary, java.util.UUID unpublishedAttemptId) implements RunResult {

        public RunFailed unpublished(java.util.UUID attempt) {
            return new RunFailed(runId, cause, detail, retryable, tokenUsage, egress, payer, stepSummary, attempt);
        }
=======
                     HarnessPayer payer, StepSummary stepSummary, RunFailureFacts facts) implements RunResult {
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e

        /** A new failure that names no payer. */
        public RunFailed(String runId, String cause, String detail, boolean retryable, Map<String, Long> tokenUsage,
                         List<EgressAttempt> egress) {
            this(runId, cause, detail, retryable, tokenUsage, egress, null, null, null);
        }

        /** A failure as it was before {@code stepSummary}. */
        public RunFailed(String runId, String cause, String detail, boolean retryable, Map<String, Long> tokenUsage,
                         List<EgressAttempt> egress, HarnessPayer payer) {
            this(runId, cause, detail, retryable, tokenUsage, egress, payer, null, null);
<<<<<<< HEAD
=======
        }

        /** A failure as it was before {@code facts}. */
        public RunFailed(String runId, String cause, String detail, boolean retryable, Map<String, Long> tokenUsage,
                         List<EgressAttempt> egress, HarnessPayer payer, StepSummary stepSummary) {
            this(runId, cause, detail, retryable, tokenUsage, egress, payer, stepSummary, null);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        }

        public RunFailed {
            Objects.requireNonNull(runId, "runId");
            egress = RunResultRules.egress(egress);
            tokenUsage = RunResultRules.usage(tokenUsage);
<<<<<<< HEAD
            if (cause == null || cause.isBlank()) {
                throw new IllegalArgumentException("a failed run must name its cause");
            }
            detail = PushFailure.detail(cause, detail);
            if (RunFailureCause.of(cause) == RunFailureCause.PUSH_REJECTED) retryable = false;
=======
            RunResultRules.requireCause(cause);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        }

        /** Whether the harness reported usage at all. Never infer this from a count. */
        public boolean usageIsKnown() {
            return tokenUsage != null;
        }

        /** Rebuild carrying measured usage, enumerating the components once. */
        public RunFailed withUsage(Map<String, Long> usage) {
<<<<<<< HEAD
            return new RunFailed(runId, cause, detail, retryable, usage, egress, payer, stepSummary, unpublishedAttemptId);
=======
            return new RunFailed(runId, cause, detail, retryable, usage, egress, payer, stepSummary, facts);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        }

        /** Rebuild carrying what the agent asked its egress proxy for, enumerating the components once. */
        public RunFailed withEgress(List<EgressAttempt> attempts) {
<<<<<<< HEAD
            return new RunFailed(runId, cause, detail, retryable, tokenUsage, attempts, payer, stepSummary, unpublishedAttemptId);
=======
            return new RunFailed(runId, cause, detail, retryable, tokenUsage, attempts, payer, stepSummary, facts);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        }

        @Override
        public RunFailed withPayer(HarnessPayer member) {
<<<<<<< HEAD
            return new RunFailed(runId, cause, detail, retryable, tokenUsage, egress, member, stepSummary, unpublishedAttemptId);
=======
            return new RunFailed(runId, cause, detail, retryable, tokenUsage, egress, member, stepSummary, facts);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        }

        /** Rebuild carrying what the agent said it left, enumerating the components once. */
        public RunFailed withStepSummary(StepSummary summary) {
<<<<<<< HEAD
            return new RunFailed(runId, cause, detail, retryable, tokenUsage, egress, payer, summary, unpublishedAttemptId);
=======
            return new RunFailed(runId, cause, detail, retryable, tokenUsage, egress, payer, summary, facts);
        }

        /** Rebuild carrying what is known beside the cause, enumerating the components once. */
        public RunFailed withFacts(RunFailureFacts known) {
            return new RunFailed(runId, cause, detail, retryable, tokenUsage, egress, payer, stepSummary, known);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        }
    }
}
