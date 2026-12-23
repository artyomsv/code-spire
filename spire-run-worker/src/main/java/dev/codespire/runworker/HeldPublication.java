package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import java.util.List;
import java.util.Optional;
import org.jboss.logging.Logger;

/** One claimed publication of a held build: its publisher is started or found again, observed, and recorded. */
final class HeldPublication {
    /** The worker's category, so these lines read in its log as they always have. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    private final WorkRunWorker worker;
    private final PublicationRuntime publication;

    HeldPublication(WorkRunWorker worker, PublicationRuntime publication) {
        this.worker = worker;
        this.publication = publication;
    }

    private enum Operation { INITIAL, RECOVERY }
    private record Observation(WorkRunStore.Held held, RunHandle handle, RunUnitSpec spec, RepairLog log) {}

    void publish(WorkRunStore.Held held, RunHandle handle) {
        run(held, handle, Operation.INITIAL);
    }

    void recover(WorkRunStore.Held held, RunHandle handle) {
        run(held, handle, Operation.RECOVERY);
    }

    private void run(WorkRunStore.Held held, RunHandle handle, Operation operation) {
        String id = held.execution().runId();
        holdSecrets(held);
        // Register the retained handle before publisher creation so control can find this run again.
        worker.registry.register(id, held.execution().execution().harness(), handle, RunNotes.IGNORING);
        boolean isLeft = false;
        try {
            Optional<RunResult> result = observed(held, handle, operation);
            if (result.isPresent()) {
                record(held, handle, result.orElseThrow());
            }
        } catch (WorkerStopped stopped) {
            // The row stays 'publishing' and its lease ages: the next worker observes the same publisher.
            isLeft = true;
            LOG.infof("run %s: the worker stops; its publication is left to the next worker", id);
        } catch (RuntimeException failure) {
            LOG.errorf("run %s: publication observation is incomplete (%s); its claimed publisher is retained", id,
                    failure.getClass().getSimpleName());
        } finally {
            if (!isLeft) {
                worker.registry.forget(id);
                worker.leases.preserve(id);
            }
        }
    }

    /**
     * A publisher may run in a later process than the build did, so its secrets are held again here, and the permit's
     * forge credential with them, which may have been rotated since the build.
     */
    private void holdSecrets(WorkRunStore.Held held) {
        String id = held.execution().runId();
        LiveSecrets.register(id, () -> worker.failures.scrubFor(held.execution().execution()));
        LiveSecrets.register(id + WorkRunWorker.PUBLICATION_SECRETS,
                () -> worker.failures.scrubForPublication(held.execution().execution(), held.permit()));
    }

    /** Paid usage and publication evidence are durable before any deletion or send. */
    private void record(WorkRunStore.Held held, RunHandle handle, RunResult observed) {
        String id = held.execution().runId();
        boolean isStopped = worker.cancelled(id) || worker.store.revoked(held.execution());
        // Only the leased repair protocol reports INTERNAL after reading the original head back.
        if (!isStopped && held.permit().permit().reviewFix() && observed instanceof RunResult.RunFailed failed
                && "PUSH_REJECTED".equals(failed.cause()) && "INTERNAL".equals(failed.detail())) {
            if (worker.store.park(held)) new ParkedPublication(worker).check(held, publication);
            return;
        }
        RunResult result = isStopped ? worker.cancelledResult(held.execution(), observed) : observed;
        if (!worker.store.finish(result.withPayer(held.execution().execution().payer()), held.permit().permit().deliveryAttemptId())) return;
        worker.releasePublished(worker.store.find(id).orElseThrow(), publication);
    }

    /** What the publisher did, or empty while nobody can say: its claim then stays recoverable. */
    private Optional<RunResult> observed(WorkRunStore.Held held, RunHandle handle, Operation operation) {
        String id = held.execution().runId();
        RunCommand.PublishWorkRun permit = held.permit();
        RunUnitSpec spec = worker.successors.publication(held.unit(), held.execution(), permit);
        boolean repair = permit.permit().reviewFix();
        RunUnitSpec requested = repair && operation == Operation.RECOVERY ? observation(spec) : spec;
        PublisherOutcome outcome = new PublisherOutcome();
        WorkerStopped.check(() -> worker.registry.isAbandoned(id)); // The claim may have waited minutes for a check.
        Finalization end = WorkerStopped.after(() -> worker.registry.isAbandoned(id), () -> publication.publishHeld(handle,
                new PublicationKey(held.execution().work().publicationKey()), permit.permit().deliveryAttemptId(), requested,
                repair ? new RepairLog(outcome)::accept : outcome::accept, () -> worker.publicationAllowed(held.execution())
                        && (!repair || worker.store.find(id).filter(row -> "publishing".equals(row.state())
                            && permit.equals(row.permit())).isPresent())));
        return interpret(new Observation(held, handle, requested, new RepairLog(outcome)), end, operation);
    }

    private Optional<RunResult> interpret(Observation observation, Finalization end, Operation operation) {
        var held = observation.held();
        var permit = held.permit();
        boolean repair = permit.permit().reviewFix();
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
        String cause = repair ? observation.log().cause() : outcome.failureCause().orElse("PUBLISHER_FAILED");
        if (repair && (!outcome.publicationReported() || switch (cause) {
            case "PUBLISHER_FAILED", "REFUSAL_UNRESOLVED", "MOVEMENT_UNRESOLVED", "TRANSPORT_UNRESOLVED" -> true;
            default -> false;
        })) {
            // Never start another writer, even if the runtime lost the original instance.
            if (operation != Operation.RECOVERY || !end.salvaged()) return Optional.empty();
            // Without an end report a stalled creator could still start under this permit.
            if ("PUBLISHER_FAILED".equals(cause) && java.time.Instant.now().isBefore(permit.permit().expiresAt())) {
                return Optional.empty();
            }
            return reconcile(observation);
        }
        if (!end.salvaged() && (repair || !"PUSH_REJECTED".equals(cause))) {
            // A restarted publisher may already have written remotely. Keep its claim
            // recoverable until the actual log/exit is observed, even if cancel raced it.
            return Optional.empty();
        }
        return Optional.of(failure(held, cause, outcome.failureDetail()));
    }

    private RunUnitSpec observation(RunUnitSpec spec) {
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
                case "TRANSPORT_UNRESOLVED" -> failure(held, "PUSH_TRANSPORT_FAILED", "The forge connection failed");
                default -> failure(held, "PUBLISHER_FAILED", "The publication was not observed");
            });
            default -> Optional.empty();
        };
    }

    private RunResult failure(WorkRunStore.Held held, String cause, String detail) {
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

    private static RunResult finished(WorkRunStore.Held held, String pushedRef, List<RunResult.BlockedChange> blocked) {
        return new RunResult.RunFinished(held.execution().runId(), pushedRef, held.ready().changedPaths(), blocked,
                held.ready().tokenUsage(), false, List.of());
    }
}
