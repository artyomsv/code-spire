package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.*;
import dev.codespire.secrets.WithoutText;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.jboss.logging.Logger;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/** Held execution and publisher-only resumption, backed by durable claims and independent result slots. */
@ApplicationScoped
public class WorkRunWorker {
    private static final Logger LOG=Logger.getLogger(WorkRunWorker.class);
    @Inject WorkRunStore store;
    @Inject RunClaimStore claims;
    @Inject WorkspaceLeases leases;
    @Inject RunRegistry registry;
    @Inject RunLauncher launcher;
    @Inject HeldUnitSuccessors successors;
    @Inject HeldBuildUsers users;
    @Inject WorkPublicationClaims publications;
    @Inject DeclinedPermits declined;
    @Inject RunRuntime runtime;
    @Inject RunFailures failures;
    @Inject RunResultReporter results;
    @Inject RunTranscript transcript;
    @Inject StoredBuilds stored;
    @Inject KeptWorkUploads uploads;
    @ConfigProperty(name="spire.run.orphan-stale-after-seconds") long staleAfterSeconds;
    final ActiveWork<String> active=new ActiveWork<>();
    /** Keys a publication's own credential apart from the build's, under the same run id. */
    static final String PUBLICATION_SECRETS=":publication";

    public CompletionStage<Void> execute(Message<RunCommand> message,RunCommand.ExecuteWorkRun command) {
        String id=command.runId();
        if(registry.isStopping()) {
            // Neither claimed nor acked, so the broker gives the record to the next worker.
            LOG.infof("run %s: the worker is stopping; this build is left for the next one",id);
            return RunExecution.DONE;
        }
        stored.learn(id,command.store(),command.startStore()); // Before the claim, which names the object only for a store it knows.
        HeldClaim claim=store.claim(command); // No ack until the command and shared M2 execute slot commit together.
        message.ack().toCompletableFuture().join();
        if(claim.isClaimed()) {
            active.enter(id);
            build(command,claim);
        } else {
            // A refused build is stored finished with its result, so all that is left is to send it.
            LOG.infof("run %s: nothing is built by this delivery (%s)",id,claim.answer());
        }
        if(!registry.isStopping())flushResults(); // A stored result waits for the next worker.
        return RunExecution.DONE;
    }

    /** Builds a claimed run and stores its result, unless the worker stops first: the next worker's recovery answers then. */
    private void build(RunCommand.ExecuteWorkRun command,HeldClaim claim) {
        String id=command.runId();
        boolean isStored=false;
        try {
            RunResult result=WorkerStopped.after(()->registry.isAbandoned(id),()->launched(command,claim));
            if(cancelled(id) || store.revoked(command)) result=cancelledResult(command,result);
            result=result.withPayer(command.execution().payer()); // The start names it too, and the broker may refuse the start.
            result=new StoredWork(this).placed(result);
            store.buildResult(result);
            isStored=true;
            // An empty ready holds no bundle (amendment 3): it supersedes nothing, and nothing can start from it or publish it.
            if(result instanceof RunResult.RunWorkReady ready){if(ready.empty())retireEmpty(command);else retireSuperseded(command);}
        } catch(WorkerStopped stopped) {
            LOG.infof("run %s: the worker stops; this build is left to the next worker's recovery",id);
        } catch(RuntimeException failure) {
            // No raw exception text: it can quote the retained topology's decrypted environment.
            LOG.errorf("run %s: held execution could not be recorded (%s); retained for recovery",id,failure.getClass().getSimpleName());
        } finally {
            // A build that a stop leaves keeps its ageing lease, and this process's own recovery passes it by.
            if(isStored || !registry.isAbandoned(id)) {
                registry.forget(id);
                leases.preserve(id);
                active.leave(id); // Last: from here any slot may send the result, and a check may use the build.
            }
        }
    }

    private RunResult launched(RunCommand.ExecuteWorkRun command,HeldClaim claim) {
        String id=command.runId();
        Optional<RunResult> refused=new HeldBuildAdmission(this).refusal(command,claim.checks());
        if(refused.isPresent())return refused.orElseThrow();
        WorkerStopped.check(()->registry.isAbandoned(id)); // That answer may have taken minutes.
        // Held until the retained workspace is released: a held unit's publisher runs later. Not
        // before the refusals above, which create nothing and would leave the entry held for ever.
        LiveSecrets.register(id,()->failures.scrubFor(command.execution()));
        // The topology is saved immediately before creation is attempted. Only a launch that
        // never got that far is proven to have created nothing: a create that fails part-way can
        // leave credential-bearing containers behind with no unit reported (review of PR #178).
        boolean[] creationAttempted={false};
        // After the save: a save that throws stops the launch before anything is created.
        RunResult result=launcher.launchHeld(readableStart(command),new HeldBuildObserver(this,command),unit->{store.saveUnit(id,unit);creationAttempted[0]=true;});
        if(!creationAttempted[0])LiveSecrets.forget(id);
        return result;
    }

    public void publish(RunCommand.PublishWorkRun request) {
        if(!(runtime instanceof PublicationRuntime publication))return;
        if (request.permit().reviewFix() && store.find(request.runId())
                .filter(row -> "publishing".equals(row.state()) && request.equals(row.permit())).isPresent()) {
            acknowledgeClaim(request);
            return;
        }
        if (request.permit().reviewFix() && !Instant.now().isBefore(request.permit().expiresAt())) {
            if (publications.expireUnclaimed(request)) flushResults();
            return;
        }
        Optional<RunHandle> unit=localUnit(request.runId());
        if(unit.isEmpty() || !publication.publicationHeld(unit.orElseThrow()))return;
        if(!active.enterAlone(request.runId()))return;
        try {
<<<<<<< HEAD
            if (request.permit().parkedAttemptId() != null && !publication.publicationRetained(unit.orElseThrow(),
                    new PublicationKey(request.permit().work().publicationKey()))) return;
            if(!publications.claim(request)) {
                LOG.warnf("run %s: publication permit was not claimed; binding, head, state, time, cancellation, another build or a running check did not permit it",request.runId());
                return;
            }
            var current = store.find(request.runId()).orElseThrow();
            if ("publishing".equals(current.state()) && request.equals(current.permit())) {
                if (request.permit().reviewFix()) acknowledgeClaim(request);
                new HeldPublication(this, publication).publish(current, unit.orElseThrow());
            }
=======
            stored.learn(request.runId(),request.store());
            if(!new StoredWork(this).isUnanswered(request))claimed(request,publication,unit.orElseThrow());
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
        } finally {active.leave(request.runId());}
        flushResults();
    }

<<<<<<< HEAD
    /** Do not spend the permit waiting for Kafka. Redelivery reads the committed claim again. */
    private void acknowledgeClaim(RunCommand.PublishWorkRun request) {
        results.send(new dev.codespire.contract.event.RunPublicationClaimed(request.runId(),
                request.permit().deliveryAttemptId()));
=======
    private void claimed(RunCommand.PublishWorkRun request,PublicationRuntime publication,RunHandle unit) {
        if(!publications.claim(request)) {
            LOG.warnf("run %s: publication permit was not claimed; binding, head, state, time, cancellation, another build or a running check did not permit it",request.runId());
            return;
        }
        new HeldPublication(this,publication).publish(store.find(request.runId()).orElseThrow(()->new IllegalStateException("The claimed run "+request.runId()+" has no row")),unit);
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
    }

    @Scheduled(every="${spire.run.work-recovery:5s}",concurrentExecution=Scheduled.ConcurrentExecution.SKIP,skipExecutionIf=Scheduled.ApplicationNotRunning.class)
    public void recover() {
        flushResults();
        if(!(runtime instanceof PublicationRuntime publication))return;
        Optional<Instant> horizon=leases.staleBefore(Duration.ofSeconds(staleAfterSeconds));
        if(horizon.isEmpty())return;
        for(var held:store.unfinished()) {
            String id=held.execution().runId();
            if(registry.isExecuting(id) || !active.enterAlone(id))continue;
            try {
                var unit=localUnit(id);
                if("publishing".equals(held.state())) {
                    if ((unit.isPresent() || held.permit().permit().reviewFix()) && store.claimPublicationRecovery(id, horizon.orElseThrow())) {
                        var current = store.find(id).orElseThrow();
                        if ("publishing".equals(current.state()) && held.permit().equals(current.permit()))
                            new HeldPublication(this, publication).recover(current, unit.orElseGet(() -> new RunHandle(id, id)));
                    }
                } else if ("parked".equals(held.state())) {
                    if (cancelled(id) || store.revoked(held.execution())) {
                        store.dropParked(held, failures.of(held.execution().execution(), "CANCELLED",
                                "The parked build was cancelled and queued for release").withUsage(held.ready().tokenUsage())
                                .withPayer(held.execution().execution().payer()));
                    } else {
                        new ParkedPublication(this).check(held, publication);
                    }
                } else if("ready".equals(held.state()) && (cancelled(id) || store.revoked(held.execution()))) {
                    unit.ifPresent(publication::cancel);
                    store.cancelReady(cancelledResult(held.execution(),held.ready()));
                } else if("building".equals(held.state()) && held.updatedAt().isBefore(horizon.orElseThrow())) {
                    var lease=leases.find(id);
                    if(lease.isPresent() && !lease.orElseThrow().preserved()
                            && !lease.orElseThrow().heartbeatAt().isBefore(horizon.orElseThrow()))continue;
                    // Death before the ready commit is uncertainty, never permission to rebuild.
                    // Stop any remaining compute; preserve its held workspace and report unknown usage.
                    unit.ifPresent(publication::cancel);
                    store.abandonBuild(failures.of(held.execution().execution(),RunFailureCause.SALVAGE_FAILED.name(),
                            "The worker stopped before recording build readiness; its unpublished workspace is retained"));
                }
            } catch(RuntimeException failure) {
                LOG.warnf("run %s: retained work recovery deferred (%s)",id,failure.getClass().getSimpleName());
            } finally {active.leave(id);}
        }
        dropFromDisk(publication);
        for(var held:store.awaitingRelease()) {
            // Only a retired build owes a removal with a failed result: every other owed removal is a publication.
            try {
                if(held.terminal() instanceof RunResult.RunFailed)
                    releaseRetired(held.execution().runId(),held.execution().work().publicationKey(),publication);
                else releasePublished(held,publication);
            }
            catch(RuntimeException failure){LOG.warnf("run %s: published workspace cleanup deferred (%s)",held.execution().runId(),failure.getClass().getSimpleName());}
        }
        flushResults();
    }

    /** Its own failure must not hold up the removals that follow it. */
    private void dropFromDisk(PublicationRuntime publication) {
        try {new StoredWork(this).dropFromDisk(publication);}
        catch(RuntimeException failure){LOG.warn("the builds that are in a build store could not be read",WithoutText.of(failure));}
    }

    /**
     * A retried build that reached its checkpoint replaces the held build it started from (M4): that unit's
     * workspace is released, and its row closed locally with nothing sent, since its item moved on.
     */
    private void retireSuperseded(RunCommand.ExecuteWorkRun command) {
        String previous=command.execution().startFromRunId();
        if(previous==null || !(runtime instanceof PublicationRuntime publication))return;
        try {
            var old=store.find(previous);
            if(old.isEmpty() || !store.retire(previous,failures.of(old.orElseThrow().execution().execution(),"CANCELLED",
                    "Superseded by the retried build "+command.runId())))return;
            releaseRetired(previous,old.orElseThrow().execution().work().publicationKey(),publication);
        } catch(RuntimeException failure) {
            LOG.warnf("run %s: the superseded held build %s was not released (%s)",command.runId(),previous,failure.getClass().getSimpleName());
        }
    }

    /**
     * An empty plan step that started from the base holds no bundle (M4 slice 3, §6.7): nothing can start from it or
     * publish it, and nothing else would ever release it. Its row is closed locally once the ready is stored, which is
     * still sent, and its workspace released, as {@link #retireSuperseded} does.
     */
    private void retireEmpty(RunCommand.ExecuteWorkRun command) {
        if(!(runtime instanceof PublicationRuntime publication))return;
        try {
            if(store.retire(command.runId(),failures.of(command.execution(),"CANCELLED","An empty plan step holds no bundle to publish")))
                releaseRetired(command.runId(),command.work().publicationKey(),publication);
        } catch(RuntimeException failure) {
            LOG.warnf("run %s: the empty held build was not released (%s)",command.runId(),failure.getClass().getSimpleName());
        }
    }

    static final String BASE_FALLBACK_NOTE=CheckpointStart.BASE_FALLBACK_NOTE;

    /** A retried build reads the previous held run's bundles (M4), or starts from the base ({@link CheckpointStart}). */
    RunCommand.ExecuteWorkRun readableStart(RunCommand.ExecuteWorkRun command) {
        return new CheckpointStart(runtime,stored).readable(command);
    }

    /**
     * Sends each stored result, but not one of work in hand: that thread still settles its registry entry and its lease,
     * and a check or a permit that the result brings would lose its own. The thread sends it when it has left.
     */
    public void flushResults() {
<<<<<<< HEAD
        new ParkedPublication(this).flush();
=======
        for(RunResult result:store.pendingResults()) {
            if(!active.contains(result.runId()) && results.report(result))store.acknowledged(result);
        }
        for(var unanswered:declined.unreported())if(results.report(unanswered))declined.reported(unanswered);
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
    }

    /**
     * Removes a retired build's workspace, then records it removed: a failure leaves the removal owed. The daemon
     * lists units by their containers, so a teardown that stopped after removing them leaves volumes no unit names;
     * the hold is asked by run id, as {@link #releasePublished} does (second review of PR #184, M-3).
     */
    private void releaseRetired(String id,String publicationKey,PublicationRuntime publication) {
        if(!users.endChecks(id,HeldBuildUsers.LIMIT) || registry.isStopping())return; // The removal stays owed.
        RunHandle handle=unitOf(id);
        if(publication.publicationHeld(handle)){publication.destroyHeld(handle,new PublicationKey(publicationKey));store.released(id);}
        // No unit here: gone when this worker's arm held it. Another arm's worker cannot see it, and records nothing.
        else if(!store.releasedWhenGone(id))return;
        leases.release(id);
        LiveSecrets.forget(id);
        LiveSecrets.forget(id+PUBLICATION_SECRETS);
    }

    void releasePublished(WorkRunStore.Held held,PublicationRuntime publication) {
        if(!(held.terminal() instanceof RunResult.RunFinished finished) || finished.pushedRef()==null
                || finished.agentUnobserved())return;
        String id=held.execution().runId();
        RunHandle handle=unitOf(id);
        if(publication.publicationHeld(handle))publication.destroyHeld(handle,new PublicationKey(held.execution().work().publicationKey()));
        else if(localUnit(id).isPresent())throw new IllegalStateException("Published resources no longer carry their expected hold");
        store.released(id);
        leases.release(id);
        LiveSecrets.forget(id);
        LiveSecrets.forget(id+PUBLICATION_SECRETS);
    }

<<<<<<< HEAD
    Optional<RunHandle> localUnit(String id) {
=======
    /** A unit that nothing lists any more is still named by its run: its volumes may be there. */
    RunHandle unitOf(String id) {return localUnit(id).orElse(new RunHandle(id,id));}

    private Optional<RunHandle> localUnit(String id) {
>>>>>>> spire-base-9cc382123615478a8ed22d7093a4ddde61ea5a86
        return runtime.discoverUnits().stream().filter(handle->handle.runId().equals(id)).findFirst();
    }

    boolean cancelled(String id) {return registry.wasCancelled(id) || claims.taken(id,RunDispatcher.CANCEL_SLOT);}

    boolean publicationAllowed(RunCommand.ExecuteWorkRun command) {
        try {return !cancelled(command.runId()) && !store.revoked(command);}
        catch(RuntimeException failure) {
            LOG.warnf("run %s: publication cannot read cancellation (%s); no publisher may start",command.runId(),failure.getClass().getSimpleName());
            return false;
        }
    }

    RunResult cancelledResult(RunCommand.ExecuteWorkRun command,RunResult result) {return HeldCancellation.resultOf(failures,command,result);}

    public void hold(RunCommand.HoldWorkRun command) {
        store.revoke(command); // Must commit before touching Docker, even if execution has not arrived.
        var held=store.find(command.runId());
        if(held.isEmpty() || !held.orElseThrow().execution().work().equals(command.work()))return;
        registry.cancel(command.runId());
        if(runtime instanceof PublicationRuntime publication)
            localUnit(command.runId()).filter(publication::publicationHeld).ifPresent(publication::cancelRequested);
    }
}
