package dev.codespire.runworker;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.secrets.WithoutText;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.jboss.logging.Logger;

/**
 * What a worker that is gone left unfinished. The builds come first and their results are sent, and only then the
 * publications: one of those can take many minutes, and nothing else may wait for it (artyomsv/code-spire#679).
 */
final class UnfinishedWork {

    private static final Logger LOG = Logger.getLogger(WorkRunWorker.class);

    private final WorkRunWorker worker;

    private final PublicationRuntime publication;

    UnfinishedWork(WorkRunWorker worker, PublicationRuntime publication) {
        this.worker = worker;
        this.publication = publication;
    }

    /** @param horizon a sign of life from before it is of a worker that is gone */
    void settle(Instant horizon) {
        List<WorkRunStore.Held> unfinished = worker.store.unfinished(horizon);
        List<WorkRunStore.Held> publishing = unfinished.stream().filter(UnfinishedWork::isPublishing).toList();
        List<WorkRunStore.Held> others = unfinished.stream().filter(held -> !isPublishing(held)).toList();
        worker.store.parkedDue().stream().filter(this::isTaken).forEach(held -> settle(held, horizon));
        others.stream().filter(this::isTaken).forEach(held -> settle(held, horizon));
        if (!others.isEmpty() && !publishing.isEmpty()) {
            Set<String> settled = others.stream().map(held -> held.execution().runId()).collect(Collectors.toSet());
            worker.answers.send(UnsentRows.of(settled)); // Not every answer: a silent broker holds up each send.
        }
        publishing.stream().filter(this::isTaken).forEach(held -> publish(held, horizon));
    }

    private static boolean isPublishing(WorkRunStore.Held held) {
        return "publishing".equals(held.state());
    }

    /** Asked for one row at a time: what is true enters the row as active, and its settling leaves it. */
    private boolean isTaken(WorkRunStore.Held held) {
        String id = held.execution().runId();
        return !worker.registry.isExecuting(id) && worker.active.enterAlone(id);
    }

    /** In hand from the claim to the sent answer, for a drain. */
    private void publish(WorkRunStore.Held held, Instant horizon) {
        String id = held.execution().runId();
        boolean isDone = worker.hand.during(id, () -> {
            settle(held, horizon);
            worker.answers.sendOf(id);
        });
        if (isDone) {
            new HeldPublication(worker, publication).cleanUp(id);
        } else {
            worker.active.leave(id); // This worker is drained. Its stop would cut the publication, so the next one takes it.
        }
    }

    /** The caller entered {@code held} as active, and this leaves it. */
    private void settle(WorkRunStore.Held held, Instant horizon) {
        String id = held.execution().runId();
        try {
            if ("parked".equals(held.state())) {
                if (worker.cancelled(id) || worker.store.revoked(held.execution())) {
                    worker.store.dropParked(held, worker.failures.of(held.execution().execution(), "CANCELLED",
                            "The parked build was cancelled and queued for release").withUsage(held.ready().tokenUsage())
                            .withPayer(held.execution().execution().payer()));
                } else {
                    new ParkedPublication(worker).check(held, publication);
                }
                return;
            }
            LostPublication lost = new LostPublication(worker);
            if (lost.isOf(held)) {
                if (worker.liveness.isSteadyFor(Duration.ofSeconds(worker.staleAfterSeconds))) {
                    lost.end(held, horizon);
                }
                return; // Before any look for a unit: this host has none, and finding none says nothing.
            }
            Optional<RunHandle> unit = worker.units().recoverable(held, worker.places);
            if (isPublishing(held)) {
                observe(held, unit, horizon);
            } else if ("ready".equals(held.state())
                    && (worker.cancelled(id) || worker.store.revoked(held.execution()))) {
                unit.ifPresent(publication::cancel);
                worker.store.terminal(worker.cancelledResult(held.execution(), held.ready()));
            } else if ("building".equals(held.state()) && held.updatedAt().isBefore(horizon)) {
                abandon(held, unit, horizon);
            }
        } catch (RuntimeException failure) {
            LOG.warnf(WithoutText.of(failure), "run %s: retained work recovery deferred", id);
        } finally {
            worker.active.leave(id);
        }
    }

    /**
     * No thread here publishes it: this one entered it alone. A lease of this worker is what a failure left, and it would be
     * kept fresh for ever. Nothing in a stop: what it cut may still make a publisher that looks gone now, and a publication
     * that is taken over would be left at once, with a fresh lease that keeps a living worker away.
     */
    private void observe(WorkRunStore.Held held, Optional<RunHandle> unit, Instant horizon) {
        String id = held.execution().runId();
        if (worker.registry.isStopping()) {
            return; // Asked here: the look for the unit may have been slow.
        }
        worker.leases.preserve(id);
        if (unit.isEmpty() && held.permit().permit().reviewFix()) {
            takeOver(id, new RunHandle(id, id), horizon);
        } else if (unit.isEmpty()) {
            new UnstartedPublication(worker, publication).endWhenOver(held, horizon);
        } else {
            takeOver(id, unit.orElseThrow(), horizon);
        }
    }

    /**
     * As long as no publisher may push the lease goes back at once, whatever ended this: it is fresh, and would
     * keep every living worker away until it is stale. A stop can come at any moment, and waits for that: with nothing else in
     * hand it would be over first, and the database closed.
     */
    private void takeOver(String id, RunHandle unit, Instant horizon) {
        HeldPublication taken = new HeldPublication(worker, publication);
        worker.handBacks.begins(taken); // Before the look at the stop, so one that comes later waits.
        try {
            if (!worker.registry.isStopping() && worker.store.claimPublicationRecovery(id, horizon)
                    && !worker.registry.isStopping()) {
                taken.publish(worker.store.find(id).orElseThrow(), unit, true);
            }
        } finally {
            if (!taken.isAsked()) {
                worker.handBacks.letGo(id); // Also when only the answer of the claim was lost.
            }
            worker.handBacks.ends(taken);
        }
    }

    /**
     * Death before the ready commit is uncertainty, never permission to rebuild. Stops any remaining compute, keeps the held
     * workspace and reports unknown usage. Not when the build became ready after this pass listed it, or when a worker has it
     * in hand. Nothing was pushed: only a ready build gets a permit.
     */
    private void abandon(WorkRunStore.Held held, Optional<RunHandle> unit, Instant horizon) {
        worker.store.abandonBuild(PushFacts.of(worker.failures.of(held.execution().execution(),
                        RunFailureCause.SALVAGE_FAILED.name(),
                        "The worker stopped before recording build readiness; its unpublished workspace is retained"), false),
                horizon, () -> unit.ifPresent(found -> HeldUnits.stopForCertain(publication, found)));
    }
}
