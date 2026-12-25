package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.HeldStart;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.UnitNotStartedException;
import dev.codespire.secrets.WithoutText;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.jboss.logging.Logger;

/** One claimed publication of a held build: its publisher is started or found again, observed, and recorded. */
final class HeldPublication {
    /** The worker's category, so these lines read in its log as they always have. */
    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    /** What the publisher says before any push, when the build store did not answer. A build that is gone has another name. */
    private static final String STORE_UNAVAILABLE = "STORE_UNAVAILABLE";

    /** What an arm says when it started no publisher and the store is not to blame: an old network policy that stays, say. */
    private static final String NOT_READY = "PUBLISHER_NOT_READY";
    private static final String NOT_STARTED = "PUBLICATION_CANCELLED";

    /** Why a publisher that needs a link to the build, or its disk, was not started. */
    private static final String NOT_MADE = "it could be given no way to the build, or its container was made and never started";

    /** The name that an arm with a mark of its own uses for the same. */
    private static final String NOT_KNOWN = "PUBLICATION_UNKNOWN: the publisher may have pushed, and its container is gone"
            + " with what it did; nothing is published a second time";

    private final WorkRunWorker worker;
    private final PublicationRuntime publication;

    HeldPublication(WorkRunWorker worker, PublicationRuntime publication) {
        this.worker = worker;
        this.publication = publication;
    }

    /**
     * What to publish with.
     *
     * @param mayStart false when it has no way to its build: it is only good to find a publisher that is there
     */
    private record Publisher(RunUnitSpec unit, boolean mayStart) {}

    /** What an earlier call left of this permit's publication, on an arm that keeps no mark of its own. */
    private enum Earlier {
        /** Nothing was started that could have pushed, or the arm knows it itself. */
        NOTHING,
        /** Its publisher may have pushed and is still here, so it is read and no other one is made. */
        A_PUBLISHER,
        /** The same with its disk whole. A worker may have died just before the start: such a publisher is started now. */
        A_PUBLISHER_ON_ITS_DISK,
        /** Its disk is cut and it has neither a mark nor a publisher: nothing was started, and the next permit may choose again. */
        NEVER_STARTED,
        /** Its publisher may have pushed, and nobody can read it any more. */
        NOT_KNOWN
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
            worker.declined.decline(request, RunWorkStoreUnavailable.PUBLISHER_NOT_READY);
            return false;
        }
    }

    private void takeBackPublisher(String id, RunHandle handle) {
        worker.declined.clearGivenBack(id, (binding, permit) -> publication.takeBackPermit(handle, binding, permit));
    }

    /** The caller has the run in hand, for a permit as for a recovery, until its answer is sent. */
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

    /** Paid usage and publication evidence are durable before any send, and {@link #cleanUp} comes after both. */
    private void record(WorkRunStore.Held held, RunResult observed) {
        String id = held.execution().runId();
        RunResult result = isStopped(held) ? worker.cancelledResult(held.execution(), observed) : observed;
        worker.store.terminal(result.withPayer(held.execution().execution().payer()));
    }

    /**
     * Removes what a publication left in the arm: the unit of a build that was pushed, or the publisher of a permit that was
     * given back. Call it after the report. The orchestrator waits for that only while the permit lives, and a removal can
     * take minutes. The build is not in hand any more, so the next permit may come meanwhile: it waits for the lock that a
     * take-back holds, and a late take-back sees that permit's claim in the row and takes nothing. What stays goes with a
     * later pass ({@link LeftPublishers}), the next permit, or the release of the build.
     */
    void cleanUp(String id) {
        try {
            new HeldRemovals(worker, publication).published(worker.store.find(id).orElseThrow());
            if (publication.takesBackPermits()) {
                takeBackPublisher(id, worker.unitOf(id));
            }
        } catch (RuntimeException left) {
            LOG.warnf(WithoutText.of(left), "run %s: what its publication left was not removed; a later pass or the next"
                    + " permit does it", id);
        }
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
            return onlyToRead(held);
        }
    }

    private Publisher onlyToRead(WorkRunStore.Held held) {
        return new Publisher(worker.successors.withoutItsBuild(held.unit(), held.execution(), held.permit()), false);
    }

    /**
     * Each start has a mark in the row, because other work on this host can remove ended containers, and then only the row
     * knows. One permit never changes its place: when the disk that it chose is not whole any more, a publisher that is here is
     * only read, and one that is gone without a mark was never started.
     */
    private Earlier earlierOf(WorkRunStore.Held held, RunHandle handle) {
        if (publication.unitOutlivesItsWork()) {
            return Earlier.NOTHING;
        }
        Optional<PublicationPlaces.Chosen> chosen = worker.places.of(held.permit());
        if (chosen.isEmpty()) {
            return Earlier.NOTHING;
        }
        boolean isFromDisk = chosen.orElseThrow().from() == PublicationPlaces.Place.DISK;
        boolean isDiskCut = isFromDisk && !publication.isWholeOnDisk(handle);
        boolean isStarted = chosen.orElseThrow().isStarted();
        if (!isDiskCut && !isStarted) {
            return Earlier.NOTHING;
        }
        if (isPublisherGone(held, handle)) {
            return isStarted ? Earlier.NOT_KNOWN : Earlier.NEVER_STARTED;
        }
        return isFromDisk && !isDiskCut ? Earlier.A_PUBLISHER_ON_ITS_DISK : Earlier.A_PUBLISHER;
    }

    private boolean isPublisherGone(WorkRunStore.Held held, RunHandle handle) {
        return publication.publisherGone(handle, held.permit().permit().deliveryAttemptId());
    }

    /**
     * No publisher got the build and nothing was pushed: the build waits again, and its next permit tries again. The row
     * is the decision. What the arm still keeps of this permit goes after the report ({@link #cleanUp}), and in any case
     * before the next one is claimed.
     *
     * @param giveBack changes the row, or says that this permit may not go back; then its claim stays
     */
    private Optional<RunResult> givenBack(WorkRunStore.Held held, String reason, Predicate<RunCommand.PublishWorkRun> giveBack) {
        String id = held.execution().runId();
        if (isStopped(held)) {
            return Optional.of(worker.cancelledResult(held.execution(), held.ready()));
        }
        if (!giveBack.test(held.permit())) {
            return Optional.empty();
        }
        // Before the secrets are forgotten: the reason is the publisher's text.
        LOG.warnf("run %s: the publisher could not get the build (%s); nothing was pushed, and the build waits", id, reason);
        LiveSecrets.forget(id + WorkRunWorker.PUBLICATION_SECRETS); // The next permit brings its own.
        return Optional.empty();
    }

    /** What the publisher did, or empty while nobody can say: its claim then stays recoverable. */
    private Optional<RunResult> observed(WorkRunStore.Held held, RunHandle handle) {
        String id = held.execution().runId();
        Earlier earlier = earlierOf(held, handle);
        if (earlier == Earlier.NOT_KNOWN) {
            return Optional.of(failed(held, NOT_KNOWN, null));
        }
        if (earlier == Earlier.NEVER_STARTED) {
            // A thread of the last worker may start it right now: then its mark is there, and the next recovery reads that.
            return givenBack(held, NOT_MADE, worker.declined::giveBackUnstarted);
        }
        // With no link the store is to blame. A publisher that is only read was there a moment ago, and needs no link.
        String cause = earlier == Earlier.A_PUBLISHER ? RunWorkStoreUnavailable.PUBLISHER_NOT_READY : null;
        Publisher publisher = earlier == Earlier.A_PUBLISHER ? onlyToRead(held) : publisherOf(held);
        PublisherOutcome outcome = new PublisherOutcome();
        BooleanSupplier isLeft = () -> worker.registry.isAbandoned(id);
        WorkerStopped.check(isLeft); // The claim may have waited minutes for a check.
        HeldPublish publish = new HeldPublish(keyOf(held), held.permit().permit().deliveryAttemptId(), publisher.unit(),
                outcome::accept, startOf(held, publisher, earlier));
        worker.handBacks.ends(this); // From here on only the arm knows whether there is a publisher.
        Finalization end = WorkerStopped.after(isLeft, () -> publication.publishHeld(handle, publish));
        if (outcome.pushedRef().isPresent() && !outcome.refused()) {
            return Optional.of(finished(held, outcome.pushedRef().orElseThrow(), List.of()));
        }
        if (outcome.refused()) {
            return Optional.of(finished(held, null, outcome.blocked()));
        }
        if (outcome.failureCause().filter(NOT_STARTED::equals).isPresent()) {
            if (publisher.mayStart() || !publication.takesBackPermits()) {
                return Optional.of(worker.cancelledResult(held.execution(), held.ready()));
            }
            // It was here a moment ago. When it is gone now, nobody saw whether it had been started.
            return earlier == Earlier.A_PUBLISHER && isPublisherGone(held, handle)
                    ? Optional.of(failed(held, NOT_KNOWN, null)) : givenBack(held, NOT_MADE,
                            permit -> worker.declined.giveBack(permit, cause));
        }
        if (!end.salvaged()) {
            // A restarted publisher may already have written remotely. Keep its claim
            // recoverable until the actual log/exit is observed, even if cancel raced it.
            return Optional.empty();
        }
        return endedWithoutAPush(held, outcome);
    }

    private Optional<RunResult> endedWithoutAPush(WorkRunStore.Held held, PublisherOutcome outcome) {
        // The last cause: an end that nobody read adds its own after it, and then the publisher may have pushed.
        String said = outcome.failureCause().orElse("");
        if (publication.takesBackPermits() && (STORE_UNAVAILABLE.equals(said) || NOT_READY.equals(said))) {
            String cause = NOT_READY.equals(said) ? RunWorkStoreUnavailable.PUBLISHER_NOT_READY : null;
            return givenBack(held, outcome.failureDetail(), permit -> worker.declined.giveBack(permit, cause));
        }
        return Optional.of(failed(held, outcome.failureCause().orElse("Publication was not observed") + ": "
                + outcome.failureDetail(), outcome.pushed()));
    }

    /** @param pushed whether a commit reached the forge, or null when nobody can say */
    private RunResult failed(WorkRunStore.Held held, String detail, Boolean pushed) {
        return PushFacts.of(worker.failures.ofPublication(held.execution().execution(), held.permit(), "PUBLISHER_FAILED", detail)
                .withUsage(held.ready().tokenUsage()), pushed);
    }

    private HeldStart startOf(WorkRunStore.Held held, Publisher publisher, Earlier earlier) {
        return new HeldStart(() -> publisher.mayStart() && worker.publicationAllowed(held.execution()),
                () -> worker.places.starts(held.permit()), () -> earlier != Earlier.A_PUBLISHER_ON_ITS_DISK);
    }

    private static PublicationKey keyOf(WorkRunStore.Held held) {
        return new PublicationKey(held.execution().work().publicationKey());
    }

    private static RunResult finished(WorkRunStore.Held held, String pushedRef, List<RunResult.BlockedChange> blocked) {
        return new RunResult.RunFinished(held.execution().runId(), pushedRef, held.ready().changedPaths(), blocked,
                held.ready().tokenUsage(), false, List.of());
    }
}
