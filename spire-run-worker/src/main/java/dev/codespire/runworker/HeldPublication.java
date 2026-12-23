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

    void publish(WorkRunStore.Held held, RunHandle handle) {
        String id = held.execution().runId();
        holdSecrets(held);
        // Register the retained handle before publisher creation so control can find this run again.
        worker.registry.register(id, held.execution().execution().harness(), handle, RunNotes.IGNORING);
        boolean isLeft = false;
        try {
            Optional<RunResult> result = observed(held, handle);
            if (result.isPresent()) {
                record(held, result.orElseThrow());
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
    private void record(WorkRunStore.Held held, RunResult observed) {
        String id = held.execution().runId();
        boolean isStopped = worker.cancelled(id) || worker.store.revoked(held.execution());
        RunResult result = isStopped ? worker.cancelledResult(held.execution(), observed) : observed;
        worker.store.terminal(result.withPayer(held.execution().execution().payer()));
        worker.releasePublished(worker.store.find(id).orElseThrow(), publication);
    }

    /** What the publisher did, or empty while nobody can say: its claim then stays recoverable. */
    private Optional<RunResult> observed(WorkRunStore.Held held, RunHandle handle) {
        String id = held.execution().runId();
        RunCommand.PublishWorkRun permit = held.permit();
        RunUnitSpec spec = worker.successors.publication(held.unit(), held.execution(), permit);
        PublisherOutcome outcome = new PublisherOutcome();
        WorkerStopped.check(() -> worker.registry.isAbandoned(id)); // The claim may have waited minutes for a check.
        Finalization end = WorkerStopped.after(() -> worker.registry.isAbandoned(id), () -> publication.publishHeld(handle,
                new PublicationKey(held.execution().work().publicationKey()), permit.permit().deliveryAttemptId(), spec,
                outcome::accept, () -> worker.publicationAllowed(held.execution())));
        if (outcome.pushedRef().isPresent() && !outcome.refused()) {
            return Optional.of(finished(held, outcome.pushedRef().orElseThrow(), List.of()));
        }
        if (outcome.refused()) {
            return Optional.of(finished(held, null, outcome.blocked()));
        }
        if (outcome.failureCause().filter("PUBLICATION_CANCELLED"::equals).isPresent()) {
            return Optional.of(worker.cancelledResult(held.execution(), held.ready()));
        }
        String cause = outcome.failureCause().orElse("PUBLISHER_FAILED");
        if (!end.salvaged() && !"PUSH_REJECTED".equals(cause)) {
            // A restarted publisher may already have written remotely. Keep its claim
            // recoverable until the actual log/exit is observed, even if cancel raced it.
            return Optional.empty();
        }
        return Optional.of(failure(held, cause, outcome.failureDetail()));
    }

    private RunResult failure(WorkRunStore.Held held, String cause, String detail) {
        String mapped = switch (RunFailureCause.of(cause)) {
            case PUSH_REJECTED, NON_FAST_FORWARD, PUSH_TRANSPORT_FAILED, GATE_REFUSED -> RunFailureCause.of(cause).name();
            default -> "PUBLISHER_FAILED";
        };
        return worker.failures.ofPublication(held.execution().execution(), held.permit(), mapped, detail)
                .withUsage(held.ready().tokenUsage());
    }

    private static RunResult finished(WorkRunStore.Held held, String pushedRef, List<RunResult.BlockedChange> blocked) {
        return new RunResult.RunFinished(held.execution().runId(), pushedRef, held.ready().changedPaths(), blocked,
                held.ready().tokenUsage(), false, List.of());
    }
}
