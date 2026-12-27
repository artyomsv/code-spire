package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunFailureCause;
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

    private static final String NOT_MADE = "it could be given no way to the build, or its container was made and never started";

    private final WorkRunWorker worker;
    private final PublicationRuntime publication;
    private final PublicationResults results;

    /** The arm was about to start a publisher, or found one: from here on it may push. */
    private boolean isAsked;

    HeldPublication(WorkRunWorker worker, PublicationRuntime publication) {
        this.worker = worker;
        this.publication = publication;
        this.results = new PublicationResults(worker.failures);
    }

    /** Whether there may be a publisher at work. When not, nothing of this call was started, and nothing keeps it here. */
    boolean isAsked() {
        return isAsked;
    }

    private void asks() {
        isAsked = true;
        worker.handBacks.ends(this);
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
     * Before a permit is claimed: earlier ones may have been given back while their publisher could not be removed. When it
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
            if (!publication.unitOutlivesItsWork()) {
                worker.declined.clearEarlier(request, (binding, permit) -> publication.takeBackPermit(handle, binding, permit));
            }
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
        publish(held, handle, Operation.INITIAL);
    }

    void recover(WorkRunStore.Held held, RunHandle handle) {
        publish(held, handle, Operation.RECOVERY);
    }

    private enum Operation { INITIAL, RECOVERY }

    private void publish(WorkRunStore.Held held, RunHandle handle, Operation operation) {
        String id = held.execution().runId();
        holdSecrets(held);
        // Register the retained handle before publisher creation so control can find this run again.
        worker.registry.register(id, held.execution().execution().harness(), handle, RunNotes.IGNORING);
        boolean isLeft = false;
        try {
            if (held.permit().permit().reviewFix()) {
                observeRepair(held, handle, operation);
                return;
            }
            Optional<RunResult> result = observed(held, handle);
            result.ifPresent(end -> worker.store.terminal(finalOf(held, end)));
        } catch (WorkerStopped stopped) {
            // The row stays 'publishing' and its lease ages: the next worker observes the same publisher, if there can be one.
            isLeft = isAsked;
            LOG.infof("run %s: the worker stops; its publication is left to the next worker", id);
        } catch (RuntimeException failure) {
            LOG.errorf(WithoutText.of(failure), "run %s: publication observation is incomplete; its claimed publisher is retained", id);
        } finally {
            if (!isLeft) {
                worker.handBacks.letGo(id);
            }
        }
    }

    /** A publisher may run in a later process than the build did. The permit's forge credential may be newer than the build's. */
    private void holdSecrets(WorkRunStore.Held held) {
        String id = held.execution().runId();
        LiveSecrets.register(id, () -> worker.failures.scrubFor(held.execution().execution()));
        LiveSecrets.register(id + WorkRunWorker.PUBLICATION_SECRETS,
                () -> worker.failures.scrubForPublication(held.execution().execution(), held.permit()));
    }

    /** Paid usage and publication evidence are durable before any send, and {@link #cleanUp} comes after both. */
    private RunResult finalOf(WorkRunStore.Held held, RunResult observed) {
        RunResult result = isStopped(held) ? worker.cancelledResult(held.execution(), observed) : observed;
        return result.withPayer(held.execution().execution().payer());
    }

    /** The row says whether this host may end it, so its end is written there and not by the caller. */
    private Optional<RunResult> unseen(WorkRunStore.Held held) {
        new UnseenPublication(worker).end(held.permit(), finalOf(held, results.notKnown(held)));
        return Optional.empty();
    }

    /**
     * Removes what a publication left in the arm: the unit of a build that was pushed, or the publisher of a permit that was
     * given back. Call it after the report: the orchestrator waits for that only while the permit lives, and a removal can take
     * minutes. The next permit may come meanwhile. It waits for the lock that a take-back holds, and a late take-back sees that
     * permit's claim and takes nothing. What stays goes with a later pass ({@link LeftPublishers}), a permit, or the release.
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
            return unseen(held);
        }
        if (earlier == Earlier.NEVER_STARTED) {
            // A thread of the last worker may start it right now: then its mark is there, and the next recovery reads that.
            return givenBack(held, NOT_MADE, worker.declined::giveBackUnstarted);
        }
        // With no link the store is to blame. A publisher that is only read was there a moment ago, and needs no link.
        Publisher publisher = earlier == Earlier.A_PUBLISHER ? onlyToRead(held) : publisherOf(held);
        PublisherOutcome outcome = new PublisherOutcome();
        HeldPublish publish = new HeldPublish(keyOf(held), held.permit().permit().deliveryAttemptId(), publisher.unit(),
                outcome::accept, startOf(held, publisher, earlier));
        WorkerStopped.check(worker.registry::isStopping);
        Finalization end = WorkerStopped.after(() -> worker.registry.isAbandoned(id), () -> publication.publishHeld(handle, publish));
        return observedResult(held, new Report(handle, earlier, publisher, outcome, end));
    }

    private record Report(RunHandle handle, Earlier earlier, Publisher publisher, PublisherOutcome outcome, Finalization end) {}

    private Optional<RunResult> observedResult(WorkRunStore.Held held, Report report) {
        var outcome = report.outcome();
        var end = report.end();
        if (outcome.pushedRef().isPresent() && !outcome.refused()) {
            return Optional.of(PublicationResults.finished(held, outcome.pushedRef().orElseThrow(), List.of()));
        }
        if (outcome.refused()) {
            return Optional.of(PublicationResults.finished(held, null, outcome.blocked()));
        }
        if (outcome.failureCause().filter(NOT_STARTED::equals).isPresent()) {
            if (report.publisher().mayStart() || !publication.takesBackPermits()) {
                return Optional.of(worker.cancelledResult(held.execution(), held.ready()));
            }
            // It was here a moment ago. When it is gone now, nobody saw whether it had been started.
            String cause = report.earlier() == Earlier.A_PUBLISHER ? RunWorkStoreUnavailable.PUBLISHER_NOT_READY : null;
            return report.earlier() == Earlier.A_PUBLISHER && isPublisherGone(held, report.handle())
                    ? unseen(held) : givenBack(held, NOT_MADE,
                            permit -> worker.declined.giveBack(permit, cause));
        }
        String reportedCause = outcome.failureCause().orElse("");
        if ("PUSH_REJECTED".equals(reportedCause) || end.salvaged() && ("PUSH_FAILED".equals(reportedCause)
                || "PUSH_TRANSPORT_FAILED".equals(reportedCause) || "NON_FAST_FORWARD".equals(reportedCause))) {
            return Optional.of(PushFacts.of(failure(held, reportedCause, outcome.failureDetail()), outcome.pushed()));
        }
        if (!end.salvaged()) {
            // A restarted publisher may already have written remotely. Keep its claim
            // recoverable until the actual log/exit is observed, even if cancel raced it.
            return Optional.empty();
        }
        return endedWithoutAPush(held, outcome);
    }

    private Optional<RunResult> endedWithoutAPush(WorkRunStore.Held held, PublisherOutcome outcome) {
        String said = outcome.failureCause().orElse(""); // The last one: an end that nobody read adds its own after it.
        if (publication.takesBackPermits() && (STORE_UNAVAILABLE.equals(said) || NOT_READY.equals(said))) {
            String cause = NOT_READY.equals(said) ? RunWorkStoreUnavailable.PUBLISHER_NOT_READY : null;
            return givenBack(held, outcome.failureDetail(), permit -> worker.declined.giveBack(permit, cause));
        }
        return Optional.of(results.failed(held, outcome.failureCause().orElse("Publication was not observed") + ": "
                + outcome.failureDetail(), outcome.pushed()));
    }

    // A stop finds a permit that may still go back, or a publisher that may push. A mark in the row comes first: until it is
    // committed the stop waits, and when it fails nothing was started. A stop during the commit starts nothing either; the claim
    // stays then, as with the mark of an arm, which nobody can look at.
    private HeldStart startOf(WorkRunStore.Held held, Publisher publisher, Earlier earlier) {
        return new HeldStart(() -> publisher.mayStart() && worker.publicationAllowed(held.execution()),
                () -> (publication.unitOutlivesItsWork() || worker.places.starts(held.permit(), () -> !worker.registry.isStopping()))
                        && worker.registry.unlessStopping(this::asks),
                () -> earlier != Earlier.A_PUBLISHER_ON_ITS_DISK, this::asks);
    }

    private static PublicationKey keyOf(WorkRunStore.Held held) {
        return new PublicationKey(held.execution().work().publicationKey());
    }

    private record Observation(WorkRunStore.Held held, RunHandle handle, RunUnitSpec spec, RepairLog log) {}

    private void observeRepair(WorkRunStore.Held held, RunHandle handle, Operation operation) {
        String id = held.execution().runId();
        var permit = held.permit();
        var publisher = operation == Operation.RECOVERY ? onlyToRead(held) : publisherOf(held);
        var spec = operation == Operation.RECOVERY ? observation(publisher.unit()) : publisher.unit();
        var log = new RepairLog(new PublisherOutcome());
        WorkerStopped.check(worker.registry::isStopping);
        Finalization end;
        if (operation == Operation.RECOVERY) {
            // Recovery can read an earlier writer or the branch, but can never create a writer.
            asks();
            end = publication.publishHeld(handle, keyOf(held), permit.permit().deliveryAttemptId(), spec,
                    log::accept, () -> worker.publicationAllowed(held.execution()));
        } else {
            var start = startOf(held, publisher, Earlier.NOTHING);
            var guarded = new HeldStart(() -> start.allowed().getAsBoolean() && worker.store.find(id)
                    .filter(row -> "publishing".equals(row.state()) && permit.equals(row.permit())).isPresent(),
                    start.marked(), start.mayBeMade(), start.found());
            end = publication.publishHeld(handle, new HeldPublish(keyOf(held), permit.permit().deliveryAttemptId(),
                    spec, log::accept, guarded));
        }
        WorkerStopped.check(() -> worker.registry.isAbandoned(id));
        var observation = new Observation(held, handle, spec, log);
        if (operation == Operation.INITIAL && !publisher.mayStart() && publication.takesBackPermits()
                && log.outcome().failureCause().filter(NOT_STARTED::equals).isPresent()) {
            givenBack(held, NOT_MADE, request -> worker.declined.giveBack(request, null))
                    .ifPresent(result -> worker.store.finish(finalOf(held, result), permit.permit().deliveryAttemptId()));
            return;
        }
        settleRepair(observation, end, operation);
    }

    private void settleRepair(Observation observation, Finalization end, Operation operation) {
        var held = observation.held();
        var permit = held.permit();
        var log = observation.log();
        if (end.salvaged() && log.outcome().failureCause()
                .filter(cause -> STORE_UNAVAILABLE.equals(cause) || NOT_READY.equals(cause)).isPresent()) {
            endedWithoutAPush(held, log.outcome()).ifPresent(result ->
                    worker.store.finish(finalOf(held, result), permit.permit().deliveryAttemptId()));
            return;
        }
        interpret(observation, end, operation).ifPresent(result -> {
            if (!isStopped(held) && result instanceof RunResult.RunFailed failed
                    && "PUSH_REJECTED".equals(failed.cause()) && "INTERNAL".equals(failed.detail())) {
                if (worker.store.park(held)) new ParkedPublication(worker).check(held, publication);
            } else {
                worker.store.finish(finalOf(held, result), permit.permit().deliveryAttemptId());
            }
        });
    }

    private Optional<RunResult> interpret(Observation observation, Finalization end, Operation operation) {
        var held = observation.held();
        var permit = held.permit();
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
        if (!outcome.publicationReported() || switch (cause) {
            case "PUBLISHER_FAILED", "REFUSAL_UNRESOLVED", "MOVEMENT_UNRESOLVED", "TRANSPORT_UNRESOLVED" -> true;
            default -> false;
        }) {
            // Never start another writer, even if the runtime lost the original instance.
            if (operation != Operation.RECOVERY || !end.salvaged()) return Optional.empty();
            // Without an end report a stalled creator could still start under this permit.
            if ("PUBLISHER_FAILED".equals(cause) && java.time.Instant.now().isBefore(permit.permit().expiresAt())) {
                return Optional.empty();
            }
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
                case "TRANSPORT_UNRESOLVED" -> transportOnOriginalHead(held);
                default -> failure(held, "PUBLISHER_FAILED", "The publication was not observed");
            });
            default -> Optional.empty();
        };
    }

    private RunResult.RunFailed transportOnOriginalHead(WorkRunStore.Held held) {
        var failed = failure(held, "PUSH_TRANSPORT_FAILED", "The forge connection failed");
        return PushFacts.of(failed.unpublished(held.permit().permit().deliveryAttemptId()), false);
    }

    private RunResult.RunFailed failure(WorkRunStore.Held held, String cause, String detail) {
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
