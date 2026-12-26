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

/** Held execution and publisher-only resumption, backed by durable claims and two independent result slots. */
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
    @Inject PublicationPlaces places;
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
    final UnsentAnswers answers=new UnsentAnswers(this,active);
    final PermitHandBack handBacks=new PermitHandBack(this);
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

    public void publish(RunCommand.PublishWorkRun request) {
        if(!(runtime instanceof PublicationRuntime publication))return;
        HeldPublication held=new HeldPublication(this,publication);
        PermitTries tries=new PermitTries(this,request); // None once a publisher may push.
        handBacks.begins(held); // Before the look at the stop, so one that comes later waits for this permit.
        try {
            if(tries.untilAnswered(()->tries.mayClaim() && answered(request,held),()->!held.isAsked()))held.cleanUp(request.runId());
            else if(tries.isTooLate() || registry.isStopping())handBacks.handBack(request,tries);
        } finally { // Once, on every way out: after a failure nobody knows what its publisher did.
            answers.keep(request.runId());handBacks.ends(held);
        }
    }

    /** @return whether this worker claimed the permit and did not give it back. In a stop a failure is a no, until a publisher may push. */
    private boolean answered(RunCommand.PublishWorkRun request,HeldPublication held) {
        try {
            if(registry.isStopping())return false; // Before any question: a decline by one of them would not wait for a sibling.
            Optional<RunHandle> unit=units().publishable(request.runId());
            return unit.isPresent() && active.enterAlone(request.runId()) && published(request,held,unit.orElseThrow());
        } catch(RuntimeException failure) {
            if(!handBacks.mayGoBack(held))throw failure;
            LOG.warnf(WithoutText.of(failure),"run %s: its publication failed in the stop, before a publisher was asked for",request.runId());
            return false;
        }
    }

    /** The caller entered the run as active, and this leaves it. The answer is as in {@link #answered}. */
    private boolean published(RunCommand.PublishWorkRun request,HeldPublication held,RunHandle unit) {
        boolean isClaimed;
        try {
            stored.learn(request.runId(),request.store());
            isClaimed=!new StoredWork(this).isUnanswered(request) && claimed(request,held,unit);
        } finally {active.leave(request.runId());}
        if(!isClaimed && registry.isStopping())return false; // The hand-back sends it.
        answers.sendOf(request.runId()); // Before any removal: the orchestrator waits for the answer only while the permit lives.
        return isClaimed;
    }

    /** For a permit that comes when this worker is drained. Nothing changes when another worker claims it. */
    void handBack(RunCommand.PublishWorkRun request) {handBacks.handBack(request);}

    /** After the runs, whose stop has the same end ({@link ReadOnlyRunShutdown}). */
    void awaitHandBacks(@Observes @Priority(Interceptor.Priority.LIBRARY_AFTER) ShutdownEvent event) {handBacks.awaitAll(deadline);}

    private boolean claimed(RunCommand.PublishWorkRun request,HeldPublication held,RunHandle unit) {
        if(!held.clearsTheLastPermit(request,unit) || registry.isStopping())return false; // That may have taken half a minute.
        try {
            if(!publications.claim(request)) {publications.logRefusal(request);return false;}
            if(handBacks.gaveBack(request))return false; // The claim may have waited minutes, and a link to the build can take the time of the stop.
            held.publish(store.find(request.runId()).orElseThrow(()->new IllegalStateException("The claimed run "+request.runId()+" has no row")),unit);
        } catch(RuntimeException failure) {
            if(!handBacks.mayGoBack(held)) {if(!held.isAsked())handBacks.letGo(request.runId());throw failure;} // Here, where no other thread of this worker has the run.
            LOG.warnf(WithoutText.of(failure),"run %s: no publisher was asked for with its permit",request.runId());
            handBacks.givesUp(request); // Also when only the answer of the claim was lost.
            return false; // A build that waits still is declined next, and one of another worker is left alone.
        }
        return !handBacks.mayGoBack(held) || !handBacks.gaveBack(request);
    }

    @Scheduled(every="${spire.run.work-recovery:5s}",concurrentExecution=Scheduled.ConcurrentExecution.SKIP,skipExecutionIf=Scheduled.ApplicationNotRunning.class)
    public void recover() {
        flushResults();
        if(!(runtime instanceof PublicationRuntime publication))return;
        Optional<Instant> horizon=leases.staleBefore(Duration.ofSeconds(staleAfterSeconds));
        if(horizon.isEmpty())return;
        new UnfinishedWork(this,publication).settle(horizon.orElseThrow());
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
        try {new LeftPublishers(this,publication).remove();} // After the reports, as in publish.
        catch(RuntimeException failure){LOG.warn("the publishers that were left could not be read",WithoutText.of(failure));}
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
    public void flushResults() {answers.send(UnsentRows.SOME);}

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
    }

    void releasePublished(WorkRunStore.Held held,PublicationRuntime publication) {
        if(!(held.terminal() instanceof RunResult.RunFinished finished) || finished.pushedRef()==null
                || finished.agentUnobserved())return;
        String id=held.execution().runId();
        RunHandle handle=unitOf(id);
        if(publication.publicationHeld(handle))publication.destroyHeld(handle,new PublicationKey(held.execution().work().publicationKey()));
        else if(units().local(id).isPresent())throw new IllegalStateException("Published resources no longer carry their expected hold");
        store.released(id);
        leases.release(id);
        LiveSecrets.forget(id);
        LiveSecrets.forget(id+PUBLICATION_SECRETS);
    }

    /** A unit that nothing lists any more is still named by its run: its volumes may be there. */
    RunHandle unitOf(String id) {return units().local(id).orElse(new RunHandle(id,id));}

    HeldUnits units() {return new HeldUnits(runtime,stored);}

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
        units().cancel(command.runId());
    }
}
