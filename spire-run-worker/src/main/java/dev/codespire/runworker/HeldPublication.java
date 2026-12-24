package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.UnitNotStartedException;
import dev.codespire.secrets.WithoutText;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.jboss.logging.Logger;

/** One claimed publication of a held build: its publisher is started or found again, observed, and recorded. */
final class HeldPublication {
    /** The worker's category, so these lines read in its log as they always have. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    /** What the publisher says before any push, when the build store did not answer. A build that is gone has another name. */
    private static final String STORE_UNAVAILABLE = "STORE_UNAVAILABLE";

    private static final String NOT_STARTED = "PUBLICATION_CANCELLED";

    /** Why a publisher that needs a link to the build was not started. */
    private static final String NO_LINK = "no link to the build could be made";

    private final WorkRunWorker worker;
    private final PublicationRuntime publication;

    HeldPublication(WorkRunWorker worker, PublicationRuntime publication) {
        this.worker = worker;
        this.publication = publication;
    }

    /**
     * What to publish with.
     *
     * @param mayStart false when it has no link to its build: it is only good to find a publisher that is there
     */
    private record Publisher(RunUnitSpec unit, boolean mayStart) {
    }

    /**
     * Before a permit is claimed: an earlier one may have been given back while its publisher could not be removed. When it
     * still cannot, this permit is not taken either, and the orchestrator sends another.
     *
     * @return whether this permit may be claimed
     */
    boolean clearsTheLastPermit(RunCommand.PublishWorkRun request, RunHandle handle) {
        if (!publication.takesBackPermits()) {
            return true;
        }
        try {
            takeBackPublisher(request.runId(), handle);
            return true;
        } catch (RuntimeException left) {
            LOG.warnf(WithoutText.of(left), "run %s: the publisher of its last permit was not removed; its publication waits",
                    request.runId());
            worker.declined.decline(request);
            return false;
        }
    }

    private void takeBackPublisher(String id, RunHandle handle) {
        worker.declined.clearGivenBack(id, (binding, permit) -> publication.takeBackPermit(handle, binding, permit));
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
        RunResult result = isStopped(held) ? worker.cancelledResult(held.execution(), observed) : observed;
        worker.store.terminal(result.withPayer(held.execution().execution().payer()));
        worker.releasePublished(worker.store.find(id).orElseThrow(), publication);
    }

    private boolean isStopped(WorkRunStore.Held held) {
        return worker.cancelled(held.execution().runId()) || worker.store.revoked(held.execution());
    }

    /** An earlier call may have started a publisher that pushed, so a link that cannot be made ends nothing. */
    private Publisher publisherOf(WorkRunStore.Held held) {
        try {
            return new Publisher(worker.successors.publication(held.unit(), held.execution(), held.permit()), true);
        } catch (UnitNotStartedException noLink) {
            LOG.warnf("run %s: %s; only a publisher that is already there is read", held.execution().runId(), noLink.detail());
            return new Publisher(worker.successors.withoutItsBuild(held.unit(), held.execution(), held.permit()), false);
        }
    }

    /**
     * The build store gave no answer and nothing was pushed: the build waits again, and its next permit tries again. The row
     * is the decision and is committed first. What the arm still keeps of this permit goes before the next one is claimed.
     */
    private Optional<RunResult> givenBack(WorkRunStore.Held held, RunHandle handle, String reason) {
        String id = held.execution().runId();
        if (isStopped(held)) {
            return Optional.of(worker.cancelledResult(held.execution(), held.ready()));
        }
        if (!worker.declined.giveBack(held.permit())) {
            return Optional.empty();
        }
        // Before the secrets are forgotten: the reason is the publisher's text.
        LOG.warnf("run %s: the build store did not give the build to its publisher (%s); nothing was pushed, and the build"
                + " waits", id, reason);
        LiveSecrets.forget(id + WorkRunWorker.PUBLICATION_SECRETS); // The next permit brings its own.
        try {
            takeBackPublisher(id, handle);
        } catch (RuntimeException left) {
            LOG.warnf(WithoutText.of(left), "run %s: its publisher was not removed; the next permit does it", id);
        }
        return Optional.empty();
    }

    /** What the publisher did, or empty while nobody can say: its claim then stays recoverable. */
    private Optional<RunResult> observed(WorkRunStore.Held held, RunHandle handle) {
        String id = held.execution().runId();
        Publisher publisher = publisherOf(held);
        PublisherOutcome outcome = new PublisherOutcome();
        BooleanSupplier isLeft = () -> worker.registry.isAbandoned(id);
        WorkerStopped.check(isLeft); // The claim may have waited minutes for a check.
        Finalization end = WorkerStopped.after(isLeft, () -> publication.publishHeld(handle, keyOf(held),
                held.permit().permit().deliveryAttemptId(), publisher.unit(), outcome::accept,
                () -> publisher.mayStart() && worker.publicationAllowed(held.execution())));
        if (outcome.pushedRef().isPresent() && !outcome.refused()) {
            return Optional.of(finished(held, outcome.pushedRef().orElseThrow(), List.of()));
        }
        if (outcome.refused()) {
            return Optional.of(finished(held, null, outcome.blocked()));
        }
        if (outcome.failureCause().filter(NOT_STARTED::equals).isPresent()) {
            return !publisher.mayStart() && publication.takesBackPermits() ? givenBack(held, handle, NO_LINK)
                    : Optional.of(worker.cancelledResult(held.execution(), held.ready()));
        }
        if (!end.salvaged()) {
            // A restarted publisher may already have written remotely. Keep its claim
            // recoverable until the actual log/exit is observed, even if cancel raced it.
            return Optional.empty();
        }
        return endedWithoutAPush(held, handle, outcome);
    }

    private Optional<RunResult> endedWithoutAPush(WorkRunStore.Held held, RunHandle handle, PublisherOutcome outcome) {
        // The last cause: an end that nobody read adds its own after it, and then the publisher may have pushed.
        if (outcome.failureCause().filter(STORE_UNAVAILABLE::equals).isPresent() && publication.takesBackPermits()) {
            return givenBack(held, handle, outcome.failureDetail());
        }
        return Optional.of(worker.failures.ofPublication(held.execution().execution(), held.permit(),
                "PUBLISHER_FAILED",
                outcome.failureCause().orElse("Publication was not observed") + ": " + outcome.failureDetail())
                .withUsage(held.ready().tokenUsage()));
    }

    private static PublicationKey keyOf(WorkRunStore.Held held) {
        return new PublicationKey(held.execution().work().publicationKey());
    }

    private static RunResult finished(WorkRunStore.Held held, String pushedRef, List<RunResult.BlockedChange> blocked) {
        return new RunResult.RunFinished(held.execution().runId(), pushedRef, held.ready().changedPaths(), blocked,
                held.ready().tokenUsage(), false, List.of());
    }
}
