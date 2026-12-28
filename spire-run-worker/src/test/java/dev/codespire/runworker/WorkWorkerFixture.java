package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.runtime.*;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.*;
import static org.junit.jupiter.api.Assertions.*;

/** Discriminating worker decisions; persistence and containers have separate real integration proofs. */
abstract class WorkWorkerFixture {
    final RunCommand.ExecuteWorkRun command=HeldRunLauncherTest.COMMAND;
    final RunResult.RunWorkReady ready=new RunResult.RunWorkReady(command.runId(),command.work(),HeldRunLauncherTest.HEAD,List.of("TEST-file"),Map.of("INPUT",7L),9);
    RunCommand.PublishWorkRun permit=new RunCommand.PublishWorkRun(command.runId(),new WorkPublicationPermit(command.work(),UUID.randomUUID(),ready.head(),Instant.now().minusSeconds(1),Instant.now().plusSeconds(60),List.of()),"TEST-current-scm");
    final List<String> events=new ArrayList<>();
    final List<RunResult> pending=new ArrayList<>(),reported=new ArrayList<>();
    RunResult terminal;
    String state="ready";
    RunCommand.ExecuteWorkRun stored=command; // What the store holds for the run.
    boolean claim=true,permitAllowed=true,cancelled,claimFails,leaseAvailable=true,reportAccepted=true,present=true,held=true,lateCancel;
    /** Whether the fake launch reaches creation, and whether creation reports a unit. */
    boolean attemptsCreation=true,createsUnit=true,saveFails;
    /** What the log filter did to the rotated publisher secret while the publisher ran. */
    String cleanedDuringPublish;
    int launches,publicationClaims,publications,deletions;
    boolean revoked;
    /** The held run a retried build retired, and another unit the fake daemon also holds. */
    String retired,alsoPresent;
    /** What the store owes a workspace removal for. */
    List<WorkRunStore.Held> awaiting=List.of();
    /** A teardown that removed the containers and then stopped: the daemon lists no unit, but holds its volumes. */
    boolean volumesSurvive;
    /** The command the fake launcher was given. */
    RunCommand.ExecuteWorkRun launched;
    List<String> publisherLines=List.of("{\"event\":\"pushed\",\"ref\":\"refs/heads/spire/TEST-held\"}");
    Finalization finalization=Finalization.salvaged(0,"TEST exited");
    List<RunResult> parkedNotices = List.of();
    final WorkRunStore store=new WorkRunStore(){
        // These unit decisions supplement the durable-store and actual killed-JVM proof.
        @Override public boolean revoked(RunCommand.ExecuteWorkRun execution){return revoked;}
        @Override HeldClaim claim(RunCommand.ExecuteWorkRun execution){events.add("claim");if(claimFails)throw new IllegalStateException("TEST store unavailable");return claim?HeldClaim.claimed(List.of()):HeldClaim.REDELIVERED;}
        @Override public Optional<Held> find(String id){return Optional.of(new Held(stored,retained,"TEST-unit",state,ready,terminal,permit,Instant.now().minusSeconds(120)));}
        @Override public void buildResult(RunResult result){events.add("build-result");pending.add(result);if(!(result instanceof RunResult.RunWorkReady))terminal=result;}
        @Override public void cancelReady(RunResult cancellation) { terminal(cancellation); }
        @Override boolean finish(RunResult result, UUID attempt) { terminal(result); return true; }
        @Override public void terminal(RunResult result){events.add("terminal");terminal=result;state="finished";pending.add(result);}
        @Override public boolean park(Held row) {
            assertEquals("publishing", state);
            state = "parked";
            events.add("park");
            return true;
        }
        @Override List<RunResult> pendingParked() { return parkedNotices; }
        @Override void inspect(Held row, Function<Held, ParkedOutbox.Storage> check) {
            boolean available = check.apply(row) == ParkedOutbox.Storage.RETAINED;
            if (events.contains("checked") && available) return;
            events.add("checked");
            pending.add(new dev.codespire.contract.event.RunPublicationParked(command.runId(), command.work(),
                    permit.permit().deliveryAttemptId(), ready.head(), permit.permit().expectedRemoteHead(), available));
        }
        @Override public void dropParked(Held row, RunResult result) { terminal(result); }
        @Override List<RunResult> pendingResults(UnsentRows chosen){return FakeDeclinedPermits.ofChosen(pending,chosen);}
        @Override boolean isUnsent(String id){return !pending.isEmpty();}
        @Override void nameBeforeRemoval(UnnamedBuild build) {}
        @Override public void acknowledged(RunResult result){events.add("ack-result");pending.remove(result);}
        @Override public boolean released(String id){return events.add("released");}
        @Override List<Held> parkedDue(){return List.of();}
        @Override public List<Held> unfinished(Instant stale){return List.of(find(command.runId()).orElseThrow());}
        @Override public List<Held> awaitingRelease(){return awaiting;}
        @Override public boolean claimPublicationRecovery(String id,Instant stale){return permitAllowed;}
        @Override public boolean abandonBuild(RunResult.RunFailed result,Instant stale,Runnable stop){stop.run();terminal(result);return true;}
        // Answered here: a launch that creates a unit records it, and the parent would open a database.
        @Override public void recordUnit(String id,String unitId){events.add("record-unit");}
        // Answered for the same reason: a launch saves its topology just before creating.
        @Override public void saveUnit(String id,RunUnitSpec unit){if(saveFails)throw new IllegalStateException("TEST save failed");events.add("save-unit");}
        // Answered for the same reason: a ready retried build retires the run it started from (M4).
        @Override public boolean retire(String id,RunResult.RunFailed result){retired=id;terminal=result;return true;}
    };
    final WorkspaceLeases leases=new WorkspaceLeases(){
        @Override public boolean take(String id){return leaseAvailable;}
        @Override public boolean preserve(String id){return events.add("preserve");}
        @Override public void release(String id){events.add("release-lease");}
        @Override public Optional<Instant> staleBefore(Duration duration){return Optional.of(Instant.now().minusSeconds(60));}
        @Override public Optional<Lease> find(String id){return Optional.empty();}
        // Answered for the same reason as the store's recordUnit.
        @Override public void recordUnit(String id,String unitId){events.add("lease-unit");}
    };
    List<String> observationLines = List.of();
    int probes;
    RunUnitSpec retained;
    final class Runtime extends RunLauncherTest.FakeRuntime implements PublicationRuntime {
        @Override public RuntimeType type() { return RuntimeType.DOCKER; }
        @Override public List<RunHandle> discoverUnits(){
            List<RunHandle> units=new ArrayList<>();
            if(present)units.add(new RunHandle(command.runId(),"TEST-unit"));
            if(alsoPresent!=null)units.add(new RunHandle(alsoPresent,"TEST-previous-unit"));
            return units;
        }
        boolean takesBack;
        boolean readable = true;
        @Override public boolean publicationBound(RunHandle handle, PublicationKey binding) {
            return publicationHeld(handle) && command.work().publicationKey().equals(binding.value());
        }
        @Override public boolean takesBackPermits() { return takesBack; }
        @Override public boolean checkpointReadable(RunHandle handle) { return readable; }
        @Override public void park(RunHandle handle) { events.add("writer-retired"); }
        boolean drops=true;@Override public boolean dropKeptWork(RunHandle run,PublicationKey key){assertEquals(command.work().publicationKey(),key.value());events.add("drop");return drops;}
        @Override public boolean publicationHeld(RunHandle run){return (present || volumesSurvive) && held;}
        /** What the next verify observes; set by a verify test. */
        dev.codespire.runtime.VerifyRun nextVerify;
        final List<java.util.UUID> removedVerifies=new java.util.ArrayList<>();
        @Override public dev.codespire.runtime.VerifyRun verifyHeld(RunHandle run,PublicationKey key,dev.codespire.runtime.VerifyUnitSpec spec,java.util.function.BooleanSupplier mayContinue){
            if(nextVerify==null)throw new AssertionError("TEST verify was not expected");return nextVerify;}
        @Override public void removeVerify(RunHandle run,java.util.UUID attempt){removedVerifies.add(attempt);}
        @Override public RunHandle createHeld(RunUnitSpec spec,PublicationKey key){throw new AssertionError("TEST publication must not create a build");}
        @Override public Finalization publishHeld(RunHandle run,PublicationKey key,UUID attempt,RunUnitSpec spec,Consumer<String> lines,BooleanSupplier allowed){
            publications++;assertEquals("publishing",state,"The durable claim must precede publisher IO");
            assertEquals(command.work().publicationKey(),key.value());assertEquals(permit.permit().deliveryAttemptId(),attempt);
            cleanedDuringPublish=LiveSecrets.clean("token=TEST-current-publisher-secret");
            if(!allowed.getAsBoolean())lines.accept("{\"event\":\"failed\",\"cause\":\"PUBLICATION_CANCELLED\"}");else WorkWorkerFixture.this.publisherLines.forEach(lines);
            if(lateCancel)WorkWorkerFixture.this.cancelled=true;
            return WorkWorkerFixture.this.finalization;
        }
        @Override public void reconcileHeld(Observation request, Consumer<String> lines) {
            var key = request.binding();
            var attempt = request.permitId();
            var spec = request.spec();
            assertTrue(spec.publisher().mounts().isEmpty());
            assertEquals("TEST-observer-image", spec.publisher().image());
            assertEquals(command.work().publicationKey(), key.value());
            assertEquals(permit.permit().deliveryAttemptId(), attempt);
            assertEquals(ready.head(), spec.publisher().environment().get("SPIRE_OBSERVE_HEAD"));
            assertFalse(spec.publisher().environment().containsKey("SPIRE_PERMITTED_HEAD"));
            probes++;
            observationLines.forEach(lines);
        }
        @Override public void destroyHeld(RunHandle run,PublicationKey key){events.add("destroy");assertNotNull(terminal,"Record final evidence before deleting the workspace");deletions++;present=false;}
    }
    final FakeStoredBuilds builds=new FakeStoredBuilds();
    final FakeDeclinedPermits declined=new FakeDeclinedPermits();
    final Runtime runtime=new Runtime();
    final WorkRunWorker worker=new WorkRunWorker();
    RunResult buildResult=ready;
    @BeforeEach void wire(){
        // No check runs in these cases; HeldBuildUsersTest and HeldBuildClaimsTest prove the rule on a real database.
        worker.users=new HeldBuildUsers(){@Override boolean endChecks(String id,Duration limit){return true;}};
        worker.publications=new WorkPublicationClaims(){@Override public boolean claim(RunCommand.PublishWorkRun request,PermitTries tries){publicationClaims++;tries.ownsTheClaim(permitAllowed);if(permitAllowed){state="publishing";}return permitAllowed;}};
        worker.hand=new WorkInHand();worker.elsewhere=new NothingElsewhere();worker.host=TestHosts.of(runtime,TestHosts.APPLICATION);worker.declined=declined;worker.stored=builds;
        worker.store=store;worker.leases=leases;worker.registry=new RunRegistry();worker.runtime=runtime;worker.staleAfterSeconds=60;
        worker.claims=new RunClaimStore(){@Override public boolean taken(String id,String slot){return cancelled;}};
        worker.launcher=new RunLauncher(){@Override public RunResult launchHeld(RunCommand.ExecuteWorkRun execution,RunObserver observer,Consumer<RunUnitSpec> saved){
            launches++;launched=execution;
            // As the real launcher does: a failed topology save ends the launch before creation.
            if(attemptsCreation){try{saved.accept(null);}catch(RuntimeException saveFailed){return new RunResult.RunFailed(execution.runId(),"RUNTIME_UNAVAILABLE","TEST save failed",true,null, List.of());}}
            if(createsUnit)observer.unitCreated("TEST-unit",RunNotes.IGNORING);
            if(lateCancel)cancelled=true;return buildResult;}};
        worker.successors=new HeldUnitSuccessors(){@Override public RunUnitSpec publication(RunUnitSpec original,RunCommand.ExecuteWorkRun execution,RunCommand.PublishWorkRun request){return null; /* TEST runtime does not consume topology. */}};
        worker.failures=new FakeRunFailures(); // The focused publication tests below decrypt credentials.
        worker.results=new RunResultReporter(){
            @Override public CompletableFuture<?> send(RunResult result) {
                var claimed = assertInstanceOf(dev.codespire.contract.event.RunPublicationClaimed.class, result);
                assertEquals(permit.permit().deliveryAttemptId(), claimed.deliveryAttemptId());
                assertEquals(permit.permit().issuedAt(), claimed.permitIssuedAt());
                assertEquals("publishing", state);
                events.add("accepted");
                return CompletableFuture.completedFuture(null);
            }
            @Override public boolean report(RunResult result){reported.add(result);return reportAccepted;}};
    }
    // LiveSecrets is static and every case uses one run id: a leftover entry would let a case pass for another.
    @BeforeEach void noHeldSecrets(){LiveSecrets.forget(command.runId());}
    @AfterEach void close(){worker.launcher.stopStreams();LiveSecrets.forget(command.runId());LiveSecrets.forget(command.runId()+WorkRunWorker.PUBLICATION_SECRETS);}
    void execute(){worker.execute(Message.of((RunCommand)command,()->{events.add("ack-command");return CompletableFuture.completedFuture(null);}),command).toCompletableFuture().join();}
}
