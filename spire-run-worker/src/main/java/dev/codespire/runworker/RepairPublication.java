package dev.codespire.runworker;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import java.util.List;
import java.util.Optional;

import static dev.codespire.runworker.PublicationResults.finished;

/** Interpret a repair writer's report and reconcile ambiguous results with a read-only probe. */
record RepairPublication(WorkRunWorker worker, PublicationRuntime publication) {
    enum Operation { INITIAL, RECOVERY }
    record Observation(WorkRunStore.Held held, RunHandle handle, RunUnitSpec spec, RepairLog log) {}

    Optional<RunResult> interpret(Observation observation, Finalization end, Operation operation) {
        var held = observation.held();
        var outcome = observation.log().outcome();
        if (outcome.pushedRef().isPresent() && !outcome.refused()) {
            return Optional.of(finished(held, outcome.pushedRef().orElseThrow(), List.of()));
        }
        if (outcome.refused()) {
            return Optional.of(finished(held, null, outcome.blocked()));
        }
        if (outcome.failureCause().filter("PUBLICATION_CANCELLED"::equals).isPresent()) {
            return Optional.of(worker.cancelledResult(held.execution(), held.ready()));
        }
        String cause = observation.log().cause();
        // Without an end report a stalled creator could still start under this permit.
        boolean missing = missingReport(outcome, cause);
        if (missing && java.time.Instant.now().isBefore(held.permit().permit().expiresAt())) return Optional.empty();
        if (missing || unresolved(cause)) {
            if (operation != Operation.RECOVERY || !end.salvaged()) return Optional.empty();
            return reconcile(observation);
        }
        if (!end.salvaged()) {
            // A restarted publisher may already have written remotely. Keep its claim
            // recoverable until the actual log/exit is observed, even if cancel raced it.
            return Optional.empty();
        }
        if (outcome.unchanged() && ("PUSH_TRANSPORT_FAILED".equals(cause) || "PUSH_FAILED".equals(cause)))
            return Optional.of(transportOnOriginalHead(held));
        return Optional.of(PushFacts.of(failure(held, cause, outcome.failureDetail()),
                outcome.unchanged() && outcome.pushed() == null ? Boolean.FALSE : outcome.pushed()));
    }

    private static boolean missingReport(PublisherOutcome outcome, String cause) {
        return !outcome.publicationReported() || "PUBLISHER_FAILED".equals(cause) || "PUBLICATION_UNKNOWN".equals(cause);
    }

    private static boolean unresolved(String cause) {
        return switch (cause) {
            case "REFUSAL_UNRESOLVED", "MOVEMENT_UNRESOLVED", "TRANSPORT_UNRESOLVED" -> true;
            default -> false;
        };
    }

    RunUnitSpec observation(RunUnitSpec spec) {
        var publisher = spec.publisher();
        var env = new java.util.HashMap<>(publisher.environment());
        env.put("SPIRE_OBSERVE_HEAD", env.remove("SPIRE_PERMITTED_HEAD"));
        env.remove("SPIRE_PERMIT_ISSUED_AT");
        env.remove("SPIRE_PERMIT_EXPIRES_AT");
        return spec.withPublisher(new dev.codespire.runtime.ContainerSpec(worker.successors.observerImage(), publisher.argv(),
                env, List.of()));
    }

    private Optional<RunResult> reconcile(Observation observation) {
        var held = observation.held();
        var original = observation.log();
        PublisherOutcome answer = new PublisherOutcome();
        publication.reconcileHeld(new PublicationRuntime.Observation(observation.handle(),
                new PublicationKey(held.execution().work().publicationKey()), held.permit().permit().deliveryAttemptId(),
                observation.spec()), new RepairLog(answer)::accept);
        if (answer.pushedRef().isPresent()) {
            return Optional.of(finished(held, answer.pushedRef().orElseThrow(), List.of()));
        }
        return switch (answer.failureCause().orElse("")) {
            case "REMOTE_HEAD_MOVED" -> Optional.of(failure(held, "NON_FAST_FORWARD", "The destination changed"));
            case "REMOTE_HEAD_UNCHANGED" -> Optional.of(switch (original.cause()) {
                case "REFUSAL_UNRESOLVED" -> failure(held, "PUSH_REJECTED", original.outcome().failureDetail());
                case "MOVEMENT_UNRESOLVED" -> failure(held, "NON_FAST_FORWARD", "The destination changed");
                case "TRANSPORT_UNRESOLVED" -> transportOnOriginalHead(held);
                default -> unpublished(held, "PUBLISHER_FAILED", "The publication was not observed");
            });
            default -> Optional.empty();
        };
    }

    private RunResult.RunFailed transportOnOriginalHead(WorkRunStore.Held held) {
        return unpublished(held, "PUSH_TRANSPORT_FAILED", "The forge connection failed");
    }

    private RunResult.RunFailed unpublished(WorkRunStore.Held held, String cause, String detail) {
        var failed = failure(held, cause, detail);
        return PushFacts.of(failed.unpublished(held.permit().permit().deliveryAttemptId()), false);
    }

    RunResult.RunFailed failure(WorkRunStore.Held held, String cause, String detail) {
        if ("HANDOFF_LOST".equals(cause)) cause = "CHECKPOINT_MISSING";
        String mapped = switch (RunFailureCause.of(cause)) {
            case CHECKPOINT_MISSING, CLONE_FAILED, PUSH_REJECTED, NON_FAST_FORWARD, PUSH_TRANSPORT_FAILED, GATE_REFUSED -> RunFailureCause.of(cause).name();
            default -> "PUBLISHER_FAILED";
        };
        var failed = worker.failures.ofPublication(held.execution().execution(), held.permit(), mapped, detail)
                .withUsage(held.ready().tokenUsage());
        return held.permit().permit().reviewFix() && ("PUSH_REJECTED".equals(mapped)
                || "CHECKPOINT_MISSING".equals(mapped) || "CLONE_FAILED".equals(mapped))
                ? failed.unpublished(held.permit().permit().deliveryAttemptId()) : failed;
    }
}
