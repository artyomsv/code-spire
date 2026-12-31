package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.harness.FailureCause;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.harness.ReportedFailure;
import dev.codespire.harness.RunEventSummary;
import dev.codespire.harness.TerminalOutcome;
import dev.codespire.harness.UsageReport;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.ModelProxyReport;
import org.jboss.logging.Logger;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Ranks what a run left behind into its one result: a push, a gate refusal, a publisher failure, an agent failure or
 * a lost sandbox. A salvaged unit is ranked by {@link #interpret}; one whose exit nobody observed by
 * {@link #unobserved}, which keeps the same order.
 */
final class RunOutcomes {

    private static final Logger LOG = Logger.getLogger(RunOutcomes.class);

    /**
     * Everything a run left behind: the events, the publisher's report, the exit, and what the unit's egress proxy and
     * model proxy saw.
     */
    record Observed(RunEventFold seen, PublisherOutcome outcome, Finalization finalization,
                    List<RunResult.EgressAttempt> egress, ModelProxyReport modelProxy) {
    }

    /** The cause and detail an agent failure reports when no proxy explains it better, and what the harness itself said. */
    private record Blame(String cause, String detail, ReportedFailure reported) {
    }

    private final RunFailures failures;

    RunOutcomes(RunFailures failures) {
        this.failures = failures;
    }

    /** The result of a salvaged unit; a unit that was not salvaged is ranked by {@link #unobserved}. */
    RunResult interpret(RunLauncher.Launch launch, Observed observed) {
        PublisherOutcome outcome = observed.outcome();
        Finalization finalization = observed.finalization();
        if (!finalization.salvaged()) {
            return unobserved(launch, observed);
        }
        if (outcome.failureCause().isPresent() && outcome.pushedRef().isEmpty() && !outcome.refused()
                && !(leftUnresolved(outcome) && agentFailed(launch, observed))
                && (launch.work() == null || outcome.checkpointHead().isEmpty())) {
            // The publisher failed, but the AGENT ran to completion first and bought its tokens.
            return failure(launch.command(), outcome.failureCause().orElseThrow(), outcome.failureDetail())
                    .withUsage(usageOf(launch.adapter(), observed.seen().summary()));
        }
        logDropped(launch.command(), observed.seen());
        warnOmittedPaths(launch.command(), outcome);
        RunEventSummary summary = observed.seen().summary();
        TerminalOutcome terminal = launch.adapter().classify(finalization.exitCode(), summary,
                observed.modelProxy().errorDigestOn(launch.modelCallPaths()));
        if (!terminal.succeeded() && outcome.pushedRef().isEmpty() && !outcome.refused()) {
            // The agent failed and nothing reached the remote. A run that DID push before failing
            // is reported as finished, because the work is on the branch either way.
            //
            // Its usage rides along regardless: an agent that ran and then failed spent exactly
            // as much as one that ran and succeeded, and this failure is the only record of it
            // the orchestrator will ever see.
            FailureCause cause = scopedCause(launch.wrapper(), terminal.cause().orElseThrow(), summary);
            return agentFailure(launch, new Blame(cause.name(),
                    failures.vendorText(launch.command(), terminal.detail()) + finalization.beyondTheExit(),
                    terminal.reported()), observed)
                    .withUsage(usageOf(launch.adapter(), summary));
        }
        return new RunResult.RunFinished(launch.command().runId(), outcome.pushedRef().orElse(null),
                outcome.changedPaths(), outcome.blocked(), usageOf(launch.adapter(), summary), false, List.of());
    }

    /** Only review rounds distinguish a safety refusal. Other runs keep their original exit and retry semantics. */
    private static FailureCause scopedCause(RunCommand wrapper, FailureCause cause, RunEventSummary summary) {
        if (cause != FailureCause.PROMPT_SAFETY_REFUSED) return cause;
        RunCommand.ExecuteReviewRun review = ReviewWrappers.reviewOf(wrapper);
        if (review != null && (review.review().kind() == ReviewRunBinding.Kind.REVIEW
                || review.review().kind() == ReviewRunBinding.Kind.RECONCILE)) {
            return cause;
        }
        return summary.sawAnyOutput() ? FailureCause.HARNESS_EXIT_NONZERO : FailureCause.NO_MODEL_RESPONSE;
    }

    /**
     * A merge whose conflict marks are left explains nothing when the agent itself failed: the marks were there before it
     * started, and a refused credential or a timeout must keep its own cause.
     */
    private static boolean leftUnresolved(PublisherOutcome outcome) {
        return outcome.failureCause().filter("MERGE_UNRESOLVED"::equals).isPresent();
    }

    private static boolean agentFailed(RunLauncher.Launch launch, Observed observed) {
        return !launch.adapter().classify(observed.finalization().exitCode(), observed.seen().summary()).succeeded();
    }

    /**
     * A run whose exit nobody observed — it overran, or the runtime could not look.
     *
     * <p>The outcomes are ranked exactly as {@link #interpret} ranks them for a salvaged run, which
     * the first version of this branch did not do: it looked only for a push, so a gate refusal fell
     * through to a timeout with its blocked paths discarded and the refusal's attention row never
     * fired, and a forge rejecting the final checkpoint — the case FR-F7 uses as its example — was
     * reported as the clock running out around it.
     */
    RunResult unobserved(RunLauncher.Launch launch, Observed observed) {
        PublisherOutcome outcome = observed.outcome();
        warnOmittedPaths(launch.command(), outcome);
        if (outcome.refused()) {
            // The gate's refusal is the run's outcome whether or not the agent exited. Buried under
            // the overrun it hid the one row RUN_PUSH_GATE_REFUSED exists to raise.
            return unobservedFinish(launch, observed, null);
        }
        if (outcome.pushedRef().isPresent()) {
            // The work is on the branch, so this is finished — but NOT complete, and the result says
            // both. Usage is carried: the fold measured it, and a run that spent its entire wall
            // clock is the most expensive one the system produces, so reporting "unknown" here would
            // lose the largest charge there is.
            return unobservedFinish(launch, observed, outcome.pushedRef().orElseThrow());
        }
        // A run that spent its whole wall clock and then failed is the most expensive outcome
        // the system produces. Reporting it without its usage leaves the spend cap blind to
        // exactly the runs most likely to be run again.
        return unobservedFailure(launch, observed).withUsage(usageOf(launch.adapter(), observed.seen().summary()));
    }

    /** Finished but not complete: the exit was not observed. {@code pushedRef} is null when nothing was pushed. */
    private static RunResult.RunFinished unobservedFinish(RunLauncher.Launch launch, Observed observed,
                                                          String pushedRef) {
        PublisherOutcome outcome = observed.outcome();
        return new RunResult.RunFinished(launch.command().runId(), pushedRef, outcome.changedPaths(),
                outcome.blocked(), usageOf(launch.adapter(), observed.seen().summary()), true, List.of());
    }

    /** An unobserved run that pushed nothing and was not refused, without its usage: the caller adds it. */
    private RunResult.RunFailed unobservedFailure(RunLauncher.Launch launch, Observed observed) {
        PublisherOutcome outcome = observed.outcome();
        Finalization finalization = observed.finalization();
        if (outcome.failureCause().isPresent() && !leftUnresolved(outcome)) {
            // A forge that rejected the final checkpoint is the fact worth classifying, not the
            // clock that ran out around it.
            return failure(launch.command(), outcome.failureCause().orElseThrow(),
                    outcome.failureDetail());
        }
        if (finalization.vanished()) {
            // The unit was gone when salvage looked: no container, no volume. Nothing exited where anybody saw it, so
            // no exit and no agent failure is claimed (and no refused host is blamed); the sandbox was lost.
            return failure(launch.command(), RunFailureCause.SANDBOX_LOST.name(), finalization.detail());
        }
        RunFailureCause cause = finalization.overran()
                ? RunFailureCause.AGENT_TIMEOUT
                : RunFailureCause.SALVAGE_FAILED;
        // Stopped by the clock, the agent may still have said why it was not getting on.
        ReportedFailure said = launch.adapter().reported(observed.seen().summary());
        return agentFailure(launch, new Blame(cause.name(), finalization.detail(), said), observed);
    }

    /**
     * A run the AGENT failed: when the model proxy saw a refused credential or an undeclared path, or the egress proxy
     * refused a host, that is the likely reason and the cause says so ({@link ModelProxyResults}). Only here: a
     * publisher failure, a gate refusal or a push keeps its own outcome, with the refused hosts beside it on the result.
     * Whichever cause wins, what the harness reported and the last model request go with it in parts.
     */
    private RunResult.RunFailed agentFailure(RunLauncher.Launch launch, Blame agents, Observed observed) {
        return failures.reported(launch.command(), blamed(launch, agents, observed),
                FailureReport.of(agents.reported(), observed.modelProxy(), launch.modelCallPaths()));
    }

    private RunResult.RunFailed blamed(RunLauncher.Launch launch, Blame agents, Observed observed) {
        Blame blame = new Blame(agents.cause(), agents.detail()
                + ModelProxyResults.lastRequest(observed.modelProxy(), launch.modelCallPaths()), agents.reported());
        // The model proxy first: a refused credential or an undeclared model path explains the failure more exactly
        // than a refused host, and a refused credential is what marks the pool member (harness reviews step 3).
        Optional<ModelProxyResults.Explained> explained = ModelProxyResults.explain(observed.modelProxy(),
                launch.modelCallPaths(), blame.detail());
        if (explained.isPresent()) {
            return failure(launch.command(), explained.orElseThrow().cause().name(), explained.orElseThrow().detail());
        }
        List<String> refused = EgressResults.refusedHosts(observed.egress());
        if (refused.isEmpty()) {
            return failure(launch.command(), blame.cause(), blame.detail());
        }
        return failure(launch.command(), RunFailureCause.BLOCKED_EGRESS.name(),
                EgressResults.blockedDetail(refused, blame.detail()));
    }

    /** Delegated so the dispatcher's failures get the same scrub and the same retry answer. */
    private RunResult.RunFailed failure(RunCommand.ExecuteRun command, String cause, String detail) {
        return failures.of(command, cause, detail);
    }

    private static void logDropped(RunCommand.ExecuteRun command, RunEventFold seen) {
        if (seen.dropped() > 0) {
            LOG.debugf("run %s: %d agent events folded away", command.runId(), seen.dropped());
        }
    }

    private static void warnOmittedPaths(RunCommand.ExecuteRun command, PublisherOutcome outcome) {
        if (outcome.omittedPaths() > 0) {
            LOG.warnf("run %s: %d changed or blocked paths beyond the result's cap are not listed",
                    command.runId(), outcome.omittedPaths());
        }
    }

    /**
     * Token usage as a plain map, or null.
     *
     * <p>Null IS unknown, and that is the only way this method reports it. Returning an empty map
     * would make "the harness said nothing" indistinguishable from "the harness measured zero" —
     * the fabricated zero ADR-023 exists to prevent, and the reason {@code UsageReport} refuses to
     * answer a count it never measured.
     */
    private static Map<String, Long> usageOf(HarnessAdapter adapter, RunEventSummary summary) {
        UsageReport report = adapter.usage(summary);
        if (report.isUnknown()) {
            return null;
        }
        Map<String, Long> usage = new LinkedHashMap<>();
        report.asMap().orElseThrow().forEach((bucket, count) -> usage.put(bucket.name(), count));
        return usage.isEmpty() ? null : usage;
    }
}
