package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.*;
import dev.codespire.secrets.WithoutText;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.scheduler.Scheduled;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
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
    @Inject HeldElsewhere elsewhere;
    @Inject PublicationPlaces places;
    @Inject GuestRows guests;
    @Inject HeartbeatLiveness liveness;
    @Inject RunHost host;
    @Inject RunRuntime runtime;
    @Inject RunFailures failures;
    @Inject RunResultReporter results;
    @Inject RunTranscript transcript;
    @Inject StoredBuilds stored;
    @Inject KeptWorkUploads uploads;
    @Inject StoredReads reads;
    @Inject WorkInHand hand;
    @Inject StopDeadline deadline;
    @ConfigProperty(name="spire.run.orphan-stale-after-seconds") long staleAfterSeconds;
    final ActiveWork<String> active=new ActiveWork<>();
<<<<<<< HEAD
=======
    final UnsentAnswers answers=new UnsentAnswers(this,active);
    final PermitHandBack handBacks=new PermitHandBack(this);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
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
        // A refused build is stored finished with its result, so all that is left is to send it.
        if(!claim.isClaimed())LOG.infof("run %s: nothing is built by this delivery (%s)",id,claim.answer());
        Optional<RunResult.RunWorkReady> built=claim.isClaimed()?build(command,claim):Optional.empty();
        if(registry.isStopping())return RunExecution.DONE; // A stored result waits for the next worker, and so does its disk.
        answers.sendOf(id); // By its name: behind a broker that was away a pass over any run may not read it.
        built.ifPresent(new StoredWork(this)::dropNow); // Only now: a removal may take minutes, and the ready must not wait for it.
        return RunExecution.DONE;
    }

    /** Builds a claimed run and stores its result, unless the worker stops first: the next worker's recovery answers then. Returns a stored ready with a bundle. */
    private Optional<RunResult.RunWorkReady> build(RunCommand.ExecuteWorkRun command,HeldClaim claim) {
        String id=command.runId();
        boolean isStored=false;
        active.enter(id);
        try {
            RunResult result=WorkerStopped.after(()->registry.isAbandoned(id),()->launched(command,claim));
            if(cancelled(id) || store.revoked(command)) result=cancelledResult(command,result);
            result=result.withPayer(command.execution().payer()); // The start names it too, and the broker may refuse the start.
            result=new StoredWork(this).placed(result);
            store.buildResult(result);
            isStored=true;
            // An empty ready holds no bundle (amendment 3): it supersedes nothing, and nothing can start from it or publish it.
            if(result instanceof RunResult.RunWorkReady ready){
                if(ready.empty())retireEmpty(command);
                else {retireSuperseded(command);return Optional.of(ready);}
            }
        } catch(WorkerStopped stopped) {
            LOG.infof("run %s: the worker stops; this build is left to the next worker's recovery",id);
        } catch(RuntimeException failure) {
            // No raw exception text: it can quote the retained topology's decrypted environment.
            LOG.errorf("run %s: held execution could not be recorded (%s); retained for recovery",id,failure.getClass().getSimpleName());
        } finally {
            // A build that a stop leaves keeps its ageing lease, and this process's own recovery passes it by.
            if(isStored || !registry.isAbandoned(id)) {
                handBacks.letGo(id);
                active.leave(id); // Last: from here any slot may send the result, and a check may use the build.
            }
        }
        return Optional.empty();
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

<<<<<<< HEAD
    public void publish(RunCommand.PublishWorkRun request) {
        if(!(runtime instanceof PublicationRuntime publication))return;
        if (request.permit().reviewFix() && store.find(request.runId())
                .filter(row -> "publishing".equals(row.state()) && request.withStore(null).equals(row.permit())).isPresent()) {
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
=======
    TakenPermit taken(RunCommand.PublishWorkRun request) {return handBacks.taken(request);} // From the control channel.
    public void publish(RunCommand.PublishWorkRun request) {handBacks.publication(new PermitTries(this,request)).run();}

    /** No try is made once a publisher may push. */
    void publish(PermitTries tries,HeldPublication held) {
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        try {
<<<<<<< HEAD
            stored.learn(request.runId(),request.store());
            if (!new StoredWork(this).isUnanswered(request)) claimed(request, publication, unit.orElseThrow());
        } finally {active.leave(request.runId());}
        flushResults();
=======
            if(tries.untilAnswered(()->tries.mayClaim() && answered(tries,held),()->!held.isAsked()))held.cleanUp(tries.request().runId());
            else if(tries.mustGoBack())handBacks.handBack(tries);
        } finally {tries.keepAnswer();handBacks.ends(held);} // After a failure nobody knows what its publisher did.
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }

<<<<<<< HEAD
    private void claimed(RunCommand.PublishWorkRun request, PublicationRuntime publication, RunHandle unit) {
        if (request.permit().parkedAttemptId() != null && !publication.publicationRetained(unit,
                new PublicationKey(request.permit().work().publicationKey()))) return;
        if(!publications.claim(request)) {
            LOG.warnf("run %s: publication permit was not claimed; binding, head, state, time, cancellation, another build or a running check did not permit it",request.runId());
            return;
=======
    /** @return whether this worker claimed the permit and did not give it back. In a stop a failure is a no, until a publisher may push. */
    private boolean answered(PermitTries tries,HeldPublication held) {
        String id=tries.request().runId();
        try {
            if(registry.isStopping())return false; // Before any question: a decline by one of them would not wait for a sibling.
            Optional<RunHandle> unit=units().publishable(id);
            return unit.isPresent() && active.enterAlone(id) && published(tries,held,unit.orElseThrow());
        } catch(RuntimeException failure) {
            if(!handBacks.mayGoBack(held))throw failure;
            LOG.warnf(WithoutText.of(failure),"run %s: its publication failed in the stop, before a publisher was asked for",id);
            tries.failed();
            return false;
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        }
<<<<<<< HEAD
        var current = store.find(request.runId()).orElseThrow();
        if ("publishing".equals(current.state()) && request.withStore(null).equals(current.permit())) {
            if (request.permit().reviewFix()) acknowledgeClaim(request);
            new HeldPublication(this, publication).publish(current, unit);
        }
    }

    /** Do not spend the permit waiting for Kafka. Redelivery reads the committed claim again. */
    private void acknowledgeClaim(RunCommand.PublishWorkRun request) {
        results.send(new dev.codespire.contract.event.RunPublicationClaimed(request.runId(),
                request.permit().deliveryAttemptId()));
=======
    }

    /** The caller entered the run as active, and this leaves it. The answer is as in {@link #answered}. */
    private boolean published(PermitTries tries,HeldPublication held,RunHandle unit) {
        RunCommand.PublishWorkRun request=tries.request();
        boolean isClaimed;
        try {
            stored.learn(request.runId(),request.store());
            isClaimed=!elsewhere.isLeftToItsHost(request) && !new StoredWork(this).isUnanswered(request) && claimed(tries,held,unit);
        } finally {active.leave(request.runId());}
        if(!isClaimed && registry.isStopping())return false; // The hand-back sends it.
        tries.sendAnswer(); // Before any removal: the orchestrator waits for the answer only while the permit lives.
        return isClaimed;
    }

    /** After the runs, whose stop has the same end ({@link ReadOnlyRunShutdown}). */
    void awaitHandBacks(@Observes @Priority(Interceptor.Priority.LIBRARY_AFTER) ShutdownEvent event) {handBacks.awaitAll(deadline);}

    private boolean claimed(PermitTries tries,HeldPublication held,RunHandle unit) {
        RunCommand.PublishWorkRun request=tries.request();
        if(!held.clearsTheLastPermit(request,unit) || registry.isStopping())return false; // That may have taken half a minute.
        try {
            if(!publications.claim(request,tries)) {publications.logRefusal(request);return false;}
            WorkRunStore.Held run=store.find(request.runId()).orElseThrow(()->new IllegalStateException("The claimed run "+request.runId()+" has no row"));
            if(handBacks.endsAfterTheClaim(tries))return false; // Last: the claim and the read may have taken long, and a link to the build can take the time of the stop.
            held.publish(run,unit);
        } catch(RuntimeException failure) {
            if(!handBacks.mayGoBack(held)) {if(!held.isAsked()){tries.failed();handBacks.givesUp(tries);}throw failure;} // Here, where no other thread of this worker has the run.
            LOG.warnf(WithoutText.of(failure),"run %s: no publisher was asked for with its permit",request.runId());
            handBacks.givesUp(tries); // Also when only the answer of the claim was lost.
            tries.failed();
            return false; // A build that waits still is declined next, and one of another worker is left alone.
        }
        return !handBacks.mayGoBack(held) || !handBacks.gaveBack(tries);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }

    @Scheduled(every="${spire.run.work-recovery:5s}",concurrentExecution=Scheduled.ConcurrentExecution.SKIP,skipExecutionIf=Scheduled.ApplicationNotRunning.class)
    public void recover() {
        flushResults();
        if(!(runtime instanceof PublicationRuntime publication))return;
        Optional<Instant> horizon=leases.staleBefore(Duration.ofSeconds(staleAfterSeconds));
        if(horizon.isEmpty())return;
<<<<<<< HEAD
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
=======
        new UnfinishedWork(this,publication).settle(horizon.orElseThrow());
        HeldRemovals removals=new HeldRemovals(this,publication);
        removals.owed();
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        flushResults();
        try {new LeftPublishers(this,publication).remove();} // After the reports, as in publish.
        catch(RuntimeException failure){LOG.warn("the publishers that were left could not be read",WithoutText.of(failure));}
        removals.guests();
        new StoredWork(this).dropFromDisk(publication); // Last: a store that hangs must not hold up a removal or a report.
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
            new HeldRemovals(this,publication).retired(previous,old.orElseThrow().execution().work().publicationKey());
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
                new HeldRemovals(this,publication).retired(command.runId(),command.work().publicationKey());
        } catch(RuntimeException failure) {
            LOG.warnf("run %s: the empty held build was not released (%s)",command.runId(),failure.getClass().getSimpleName());
        }
    }

    /** A retried build reads the previous held run's bundles (M4), or starts from the base ({@link CheckpointStart}). */
    RunCommand.ExecuteWorkRun readableStart(RunCommand.ExecuteWorkRun command) {
        return new CheckpointStart(runtime,stored).readable(command);
    }

    /**
     * Sends each stored result, but not one of work in hand here: that thread still settles its registry entry and its lease,
     * and a check or a permit that the result brings to this worker would lose its own. The thread sends it when it has left.
     * Another worker may send it before: the rows of a check and a permit protect them, whoever has the build in its registry.
     * A permit that was given back waits too: the next one would find the build in hand, and nobody would take it.
     */
<<<<<<< HEAD
    public void flushResults() {
        new ParkedPublication(this).flush();
        for(var unanswered:declined.unreported())if(results.report(unanswered))declined.reported(unanswered);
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
=======
    public void flushResults() {answers.send(UnsentRows.SOME);}
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e

    /** A unit that nothing lists any more is still named by its run: its volumes may be there. */
    RunHandle unitOf(String id) {return units().local(id).orElse(new RunHandle(id,id));}

<<<<<<< HEAD
    Optional<RunHandle> localUnit(String id) {
        return runtime.discoverUnits().stream().filter(handle->handle.runId().equals(id)).findFirst();
    }
=======
    HeldUnits units() {return new HeldUnits(runtime,stored);}
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e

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
<<<<<<< HEAD
        if(runtime instanceof PublicationRuntime publication)
            localUnit(command.runId()).filter(publication::publicationHeld).ifPresent(publication::cancelRequested);
=======
        units().cancel(command.runId());
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }
}
