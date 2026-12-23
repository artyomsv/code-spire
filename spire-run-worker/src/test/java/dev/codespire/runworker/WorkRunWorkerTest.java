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
class WorkRunWorkerTest {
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
        @Override public void checked(Held row, boolean available) {
            if (events.contains("checked") && available) return;
            events.add("checked");
            pending.add(new dev.codespire.contract.event.RunPublicationParked(command.runId(), command.work(),
                    permit.permit().deliveryAttemptId(), ready.head(), permit.permit().expectedRemoteHead(), available));
        }
        @Override public void dropParked(Held row, RunResult result) { terminal(result); }
        @Override public List<RunResult> pendingResults(){return List.copyOf(pending);}
        @Override public void acknowledged(RunResult result){events.add("ack-result");pending.remove(result);}
        @Override public void released(String id){events.add("released");}
        @Override public List<Held> unfinished(){return List.of(find(command.runId()).orElseThrow());}
        @Override public List<Held> awaitingRelease(){return awaiting;}
        @Override public boolean claimPublicationRecovery(String id,Instant stale){return permitAllowed;}
        @Override public void abandonBuild(RunResult.RunFailed result){terminal(result);}
        // Answered here: a launch that creates a unit records it, and the parent would open a database.
        @Override public void recordUnit(String id,String unitId){events.add("record-unit");}
        // Answered for the same reason: a launch saves its topology just before creating.
        @Override public void saveUnit(String id,RunUnitSpec unit){if(saveFails)throw new IllegalStateException("TEST save failed");events.add("save-unit");}
        // Answered for the same reason: a ready retried build retires the run it started from (M4).
        @Override public boolean retire(String id,RunResult.RunFailed result){retired=id;terminal=result;return true;}
    };
    final WorkspaceLeases leases=new WorkspaceLeases(){
        @Override public boolean take(String id){return leaseAvailable;}
        @Override public void preserve(String id){events.add("preserve");}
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
        @Override public List<RunHandle> discoverUnits(){
            List<RunHandle> units=new ArrayList<>();
            if(present)units.add(new RunHandle(command.runId(),"TEST-unit"));
            if(alsoPresent!=null)units.add(new RunHandle(alsoPresent,"TEST-previous-unit"));
            return units;
        }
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
            if(!allowed.getAsBoolean())lines.accept("{\"event\":\"failed\",\"cause\":\"PUBLICATION_CANCELLED\"}");else WorkRunWorkerTest.this.publisherLines.forEach(lines);
            if(lateCancel)WorkRunWorkerTest.this.cancelled=true;
            return WorkRunWorkerTest.this.finalization;
        }
        @Override public void reconcileHeld(RunHandle run, PublicationKey key, UUID attempt, RunUnitSpec spec, Consumer<String> lines) {
            assertEquals(command.work().publicationKey(), key.value());
            assertEquals(permit.permit().deliveryAttemptId(), attempt);
            assertEquals(ready.head(), spec.publisher().environment().get("SPIRE_OBSERVE_HEAD"));
            assertFalse(spec.publisher().environment().containsKey("SPIRE_PERMITTED_HEAD"));
            probes++;
            observationLines.forEach(lines);
        }
        @Override public void destroyHeld(RunHandle run,PublicationKey key){events.add("destroy");assertNotNull(terminal,"Record final evidence before deleting the workspace");deletions++;present=false;}
    }
    final Runtime runtime=new Runtime();
    final WorkRunWorker worker=new WorkRunWorker();
    RunResult buildResult=ready;
    @BeforeEach void wire(){
        // No check runs in these cases; HeldBuildUsersTest and HeldBuildClaimsTest prove the rule on a real database.
        worker.users=new HeldBuildUsers(){@Override boolean endChecks(String id,Duration limit){return true;}};
        worker.publications=new WorkPublicationClaims(){@Override public boolean claim(RunCommand.PublishWorkRun request){publicationClaims++;if(permitAllowed)state="publishing";return permitAllowed;}};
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
        worker.results=new RunResultReporter(){@Override public boolean report(RunResult result){reported.add(result);return reportAccepted;}};
    }
    // LiveSecrets is static and every case uses one run id: a leftover entry would let a case pass for another.
    @BeforeEach void noHeldSecrets(){LiveSecrets.forget(command.runId());}
    @AfterEach void close(){worker.launcher.stopStreams();LiveSecrets.forget(command.runId());LiveSecrets.forget(command.runId()+WorkRunWorker.PUBLICATION_SECRETS);}
    void execute(){worker.execute(Message.of((RunCommand)command,()->{events.add("ack-command");return CompletableFuture.completedFuture(null);}),command).toCompletableFuture().join();}
    @Test void aCheckpointStartRetiresThePreviousHeldRunOnceReady(){
        alsoPresent="TEST-previous";
        var retry=new RunCommand.ExecuteWorkRun(command.execution().fromCheckpoint("TEST-previous",ready.head()),command.work());
        worker.execute(Message.of((RunCommand)retry,()->CompletableFuture.completedFuture(null)),retry).toCompletableFuture().join();
        assertEquals("TEST-previous",retired);assertEquals(1,deletions,"the superseded workspace is released");
        assertTrue(events.contains("released"),"the removal is owed until it happened");
    }
    /** Review of PR #184 (M-3): a superseded workspace whose removal failed is removed by a later recovery. */
    @Test void recoveryRemovesARetiredWorkspaceThatWasNotRemoved(){
        terminal=new RunResult.RunFailed(command.runId(),"CANCELLED","TEST superseded",false,null, List.of());state="finished";
        awaiting=List.of(new WorkRunStore.Held(command,null,"TEST-unit","finished",ready,terminal,null,Instant.now()));
        worker.recover();
        assertEquals(1,deletions,"the retired workspace is removed");assertTrue(events.contains("released"));
    }
    /** Review of PR #184 (M-3, round 2): volumes that outlived their containers are still removed, and only then is the removal recorded. */
    @Test void recoveryRemovesARetiredWorkspacesSurvivingVolumes(){
        terminal=new RunResult.RunFailed(command.runId(),"CANCELLED","TEST superseded",false,null, List.of());state="finished";
        awaiting=List.of(new WorkRunStore.Held(command,null,"TEST-unit","finished",ready,terminal,null,Instant.now()));
        present=false;volumesSurvive=true;
        worker.recover();
        assertEquals(1,deletions,"held volumes with no container are still owed a removal");
        assertTrue(events.indexOf("destroy")<events.indexOf("released"),"the removal is recorded only after it happened");
    }
    /** A held build's start names its payer too, also when the build falls back to the base. */
    @Test void aHeldBuildsStartReturnsThePayerOfItsCommand(){
        var payer=new dev.codespire.contract.work.HarnessPayer("TEST-member-id",3);
        var paid=new RunCommand.ExecuteWorkRun(command.execution().fromCheckpoint("TEST-gone",ready.head()).paidWith(payer),command.work());
        worker.execute(Message.of((RunCommand)paid,()->CompletableFuture.completedFuture(null)),paid).toCompletableFuture().join();
        assertEquals(payer,reported.stream().filter(RunResult.RunStarted.class::isInstance).map(RunResult.RunStarted.class::cast).findFirst().orElseThrow().payer());
        assertEquals(payer,assertInstanceOf(RunResult.RunWorkReady.class,reported.getLast()).payer(),"the result is charged, and the start may never arrive");
    }
    /** The publisher's result is charged like the build's, so it names the payer of the build it publishes. */
    @Test void aPublishedBuildsResultNamesThePayerOfItsCommand(){
        var payer=new dev.codespire.contract.work.HarnessPayer("TEST-member-id",3);
        stored=new RunCommand.ExecuteWorkRun(command.execution().paidWith(payer),command.work());
        worker.publish(permit);
        assertEquals(payer,assertInstanceOf(RunResult.RunFinished.class,terminal).payer());
    }
    @Test void aRetryWhoseCheckpointUnitIsGoneStartsFromTheBase(){
        var retry=new RunCommand.ExecuteWorkRun(command.execution().fromCheckpoint("TEST-gone",ready.head()),command.work());
        worker.execute(Message.of((RunCommand)retry,()->CompletableFuture.completedFuture(null)),retry).toCompletableFuture().join();
        assertNull(launched.execution().startFromRunId(),"a vanished checkpoint must not refuse the whole build");
        // Review of PR #184 (I4): its prompt said it continues from the last commit; it must say otherwise now.
        assertTrue(launched.execution().prompt().endsWith(WorkRunWorker.BASE_FALLBACK_NOTE));
        assertTrue(launched.execution().prompt().startsWith(retry.execution().prompt()));
    }
    /** A plan step's start is required (M4 slice 3, A2): a vanished checkpoint fails the step, never rebases it on the base. */
    @Test void aPlanStepNeverFallsBackToTheBase(){
        var step=new RunCommand.ExecuteWorkRun(command.execution().fromCheckpoint("TEST-gone",ready.head()),command.work()).requiringCheckpoint();
        worker.execute(Message.of((RunCommand)step,()->CompletableFuture.completedFuture(null)),step).toCompletableFuture().join();
        assertEquals(0,launches,"nothing is launched from a start that is gone");
        assertEquals("CHECKPOINT_MISSING",assertInstanceOf(RunResult.RunFailed.class,terminal).cause());
        assertNull(retired,"a step that never ran retires nothing");
    }
    /** A required start gone after the pre-check is still never replaced by the base (M4 slice 3, A2): the launch fails instead. */
    @Test void aRequiredStartIsNeverReplacedByTheBase(){
        var step=new RunCommand.ExecuteWorkRun(command.execution().fromCheckpoint("TEST-gone",ready.head()),command.work()).requiringCheckpoint();
        var started=worker.readableStart(step);
        assertEquals("TEST-gone",started.execution().startFromRunId());
        assertEquals(step.execution().prompt(),started.execution().prompt(),"no base fallback note");
    }
    /** Outside a plan the retry keeps starting from the base when its checkpoint is gone (review of PR #184). */
    @Test void aRetryOutsideAPlanStillFallsBack(){
        var retry=new RunCommand.ExecuteWorkRun(command.execution().fromCheckpoint("TEST-gone",ready.head()),command.work());
        worker.execute(Message.of((RunCommand)retry,()->CompletableFuture.completedFuture(null)),retry).toCompletableFuture().join();
        assertEquals(1,launches);
        assertNull(launched.execution().startFromRunId());
    }
    /** A land fix's base tip is the orchestrator's, not the checkpoint's: starting from the base again keeps it. */
    @Test void aRetryStartingFromTheBaseKeepsItsLandFixBaseTip(){
        var e=command.execution();
        var onItemBranch=new RunCommand.ExecuteRun(e.runId(),e.repo(),e.remoteUri(),"spire/work-TEST",e.baseCommit(),"spire/work-TEST",e.prompt(),e.harness(),e.model(),
                e.agentImage(),e.protectedPaths(),e.maxWallClockSeconds(),e.scmCredential(),e.harnessCredential()).onExistingBranch("TEST-main");
        var retry=new RunCommand.ExecuteWorkRun(onItemBranch.fromCheckpoint("TEST-gone",ready.head()),command.work()).withMergedBaseTip("e".repeat(40));
        var started=worker.readableStart(retry);
        assertNull(started.execution().startFromRunId(),"the fixture's checkpoint is gone");
        assertEquals("e".repeat(40),started.mergedBaseTip());
    }
    @Test void aRetryWhoseCheckpointUnitIsHereKeepsIt(){
        alsoPresent="TEST-previous";
        var retry=new RunCommand.ExecuteWorkRun(command.execution().fromCheckpoint("TEST-previous",ready.head()),command.work());
        worker.execute(Message.of((RunCommand)retry,()->CompletableFuture.completedFuture(null)),retry).toCompletableFuture().join();
        assertEquals("TEST-previous",launched.execution().startFromRunId());
    }
    /** An empty step from the base holds no bundle (M4 slice 3, §6.7): nothing can start from it or publish it, so it is released. */
    @Test void anEmptyBaseStepReleasesItsUnit(){
        buildResult=ready.withEmpty(true);
        execute();
        assertEquals(command.runId(),retired,"the empty unit is closed locally");
        assertEquals(1,deletions,"and its workspace released, not held until the watchdog");
        assertTrue(events.contains("released"));assertTrue(events.contains("release-lease"));
        assertTrue(reported.contains(buildResult),"the empty ready itself is still sent");
    }
    /**
     * An empty ready holds no bundle (amendment 3), so it never supersedes the run it started from: that run's workspace
     * is the only copy of the chain's commits. Only its own unit is released.
     */
    @Test void anEmptyReadyNeverRetiresTheRunItStartedFrom(){
        alsoPresent="TEST-previous";
        var retry=new RunCommand.ExecuteWorkRun(command.execution().fromCheckpoint("TEST-previous",ready.head()),command.work());
        buildResult=ready.withStartFromHead(ready.head()).withEmpty(true);
        worker.execute(Message.of((RunCommand)retry,()->CompletableFuture.completedFuture(null)),retry).toCompletableFuture().join();
        assertEquals(command.runId(),retired,"only its own unit is closed");
        assertEquals(1,deletions,"the predecessor's workspace is kept");
    }
    @Test void aFirstBuildRetiresNothing(){
        execute();
        assertNull(retired);assertEquals(0,deletions);
    }
    /** A held build's secrets are scrubbed from logs until its workspace is released (review of PR #178). */
    @Test void aHeldBuildsSecretsAreScrubbedUntilItsWorkspaceIsReleased(){
        try {
            assertFalse(LiveSecrets.holds(command.runId()));
            execute();
            assertTrue(LiveSecrets.holds(command.runId()),"the retained unit's publisher can still log");
            worker.publish(permit);
            assertFalse(LiveSecrets.holds(command.runId()),"a released workspace logs nothing more");
        } finally {LiveSecrets.forget(command.runId());}
    }
    /** A build refused before it starts creates nothing, so nothing holds its secrets (review of PR #178). */
    @Test void aBuildCancelledBeforeItStartsHoldsNoSecrets(){
        cancelled=true;execute();
        assertFalse(LiveSecrets.holds(command.runId()));
    }
    /** A launch refused before creation was attempted created nothing, so its secrets are let go. */
    @Test void aLaunchRefusedBeforeCreationLetsItsSecretsGo(){
        attemptsCreation=false;createsUnit=false;execute();
        assertEquals(1,launches);
        assertFalse(LiveSecrets.holds(command.runId()));
    }
    /** A topology save that failed stopped the launch before creation, so nothing holds the secrets. */
    @Test void aFailedTopologySaveLetsItsSecretsGo(){
        saveFails=true;createsUnit=false;execute();
        assertFalse(events.contains("save-unit"));
        assertFalse(LiveSecrets.holds(command.runId()));
    }
    /** A creation that failed part-way may have left containers, so their secrets stay scrubbed. */
    @Test void aCreationThatFailedPartWayKeepsItsSecretsScrubbed(){
        attemptsCreation=true;createsUnit=false;execute();
        assertTrue(LiveSecrets.holds(command.runId()));
    }
    /** A publisher runs with its permit's forge credential, which may be a rotated one the build never saw. */
    @Test void aRotatedPublisherCredentialIsScrubbedFromLogsWhileItPublishes(){
        publicationFailureCredentials(false);
        try {
            worker.publish(permit);
            assertNotNull(cleanedDuringPublish);
            assertFalse(cleanedDuringPublish.contains("TEST-current-publisher-secret"),cleanedDuringPublish);
        } finally {LiveSecrets.forget(command.runId()+WorkRunWorker.PUBLICATION_SECRETS);}
    }
    @Test void aFailedClaimCannotAcknowledgeTheCommand(){claimFails=true;assertThrows(IllegalStateException.class,this::execute);assertEquals(List.of("claim"),events);}
    @Test void anExecuteRedeliveryCannotRunTheHarnessAgain(){claim=false;execute();assertEquals(0,launches);assertTrue(reported.isEmpty());assertEquals(List.of("claim","ack-command"),events);}
    @Test void cancellationBeforeBuildBuysNoHarnessCall(){cancelled=true;execute();assertEquals(0,launches);assertEquals("CANCELLED",assertInstanceOf(RunResult.RunFailed.class,terminal).cause());}
    @Test void durableHoldBeforeBuildBuysNoHarnessCallWithoutM1Cancel(){revoked=true;assertFalse(cancelled);execute();assertEquals(0,launches);assertEquals("CANCELLED",assertInstanceOf(RunResult.RunFailed.class,terminal).cause());}
    @Test void durableHoldIsCheckedAgainAtPublisherStart(){revoked=true;assertFalse(cancelled);worker.publish(permit);assertEquals("CANCELLED",assertInstanceOf(RunResult.RunFailed.class,terminal).cause());assertEquals(0,deletions);}
    @Test void durableHoldRecoversReadyRunWithoutM1Cancel(){revoked=true;assertFalse(cancelled);worker.recover();assertEquals("CANCELLED",assertInstanceOf(RunResult.RunFailed.class,terminal).cause());assertEquals(0,publications);assertEquals(1,runtime.cancelled.size());}
    @Test void aFailedLeaseBuysNoHarnessCall(){leaseAvailable=false;execute();assertEquals(0,launches);assertEquals("WORKER_FAILED",assertInstanceOf(RunResult.RunFailed.class,terminal).cause());}
    @Test void cancellationAfterTheBuildRetainsItsMeasuredUsage(){lateCancel=true;execute();var failure=assertInstanceOf(RunResult.RunFailed.class,terminal);assertEquals("CANCELLED",failure.cause());assertEquals(ready.tokenUsage(),failure.tokenUsage());}
    @Test void aBrokerRefusalKeepsTheResultPending(){reportAccepted=false;execute();assertEquals(List.of(ready),pending);assertFalse(events.contains("ack-result"));}
    @Test void anotherDaemonCannotClaimPublication(){present=false;assertDoesNotThrow(()->worker.publish(permit));assertEquals(0,publicationClaims);assertEquals(0,publications);}
    @Test void anUnheldUnitCannotClaimPublication(){held=false;worker.publish(permit);assertEquals(0,publicationClaims);assertEquals(0,publications);}
    @Test void aRefusedPermitCannotReachThePublisher(){permitAllowed=false;worker.publish(permit);assertEquals(1,publicationClaims);assertEquals(0,publications);assertNull(terminal);}
    @Test void aSuccessfulPublicationPersistsBeforeDeletingAndReporting(){worker.publish(permit);assertEquals(1,publications);assertEquals(1,deletions);var finished=assertInstanceOf(RunResult.RunFinished.class,terminal);assertEquals(ready.tokenUsage(),finished.tokenUsage());assertEquals("refs/heads/spire/TEST-held",finished.pushedRef());assertTrue(events.indexOf("terminal")<events.indexOf("destroy"));assertTrue(events.contains("released"));assertTrue(events.contains("release-lease"));assertEquals(List.of(finished),reported);}
    private void unresolvedRepair() throws Exception {
        var fixture = new HeldRunUnitBuilderTest();
        stored = new RunCommand.ExecuteWorkRun(fixture.landFix(command.runId()).execution(), command.work());
        retained = fixture.builder.builtHeld(stored, new dev.codespire.harness.codex.CodexAdapter()).unit();
        worker.successors = fixture.successors;
        permit = new RunCommand.PublishWorkRun(command.runId(), permit.permit()
                .onExistingBranch(stored.execution().baseCommit(), null).forReviewFix(),
                fixture.scm(command.runId(), "TEST-current-secret"));
        publisherLines = List.of("""
                {"event":"failed","cause":"REFUSAL_UNRESOLVED","detail":"INTERNAL"}""", """
                {"event":"failed","cause":"PERMITTED_HEAD_UNAVAILABLE"}""");
    }

    @Test void aDelayedClaimantCannotStartTheWriterOfAnotherAttempt() throws Exception {
        unresolvedRepair();
        var delayed = permit;
        permit = new RunCommand.PublishWorkRun(command.runId(), new WorkPublicationPermit(command.work(),
                UUID.randomUUID(), ready.head(), Instant.now(), Instant.now().plusSeconds(60), List.of())
                .onExistingBranch(stored.execution().baseCommit(), null).forReviewFix()
                .afterParking(delayed.permit().deliveryAttemptId()), delayed.scmCredential());
        // The fake claim succeeds, but the durable read already names the next attempt.
        worker.publish(delayed);
        assertEquals(1, publicationClaims);
        assertEquals(0, publications);
        assertNull(terminal);
    }

    @Test void anUnchangedProbeRecoversTheRefusalAndUsage() throws Exception {
        unresolvedRepair();
        worker.publish(permit);
        observationLines = List.of("""
                {"event":"failed","cause":"REMOTE_HEAD_UNCHANGED"}""");
        worker.recover();
        assertNull(terminal);
        var result = assertInstanceOf(dev.codespire.contract.event.RunPublicationParked.class, reported.getFirst());
        assertTrue(result.available());
        assertEquals(permit.permit().deliveryAttemptId(), result.deliveryAttemptId());
        assertEquals(ready.head(), result.head());
        assertEquals("parked", state);
        assertEquals(0, deletions);
        assertEquals(0, launches);
    }

    @Test void anInternalCategoryAloneIsNotProofOfNonDelivery() throws Exception {
        unresolvedRepair();
        publisherLines = List.of("""
                {"event":"failed","cause":"PUSH_REJECTED","detail":"INTERNAL"}""");
        worker.publish(permit);
        worker.recover();
        assertEquals("publishing", state);
        assertTrue(reported.isEmpty());
        assertEquals(1, probes);
        assertEquals(0, deletions);
    }

    @Test void exhaustedRepairSurvivesAFailedSendUntilStop() throws Exception {
        unresolvedRepair();
        publisherLines = List.of("""
                {"event":"failed","cause":"PUSH_REJECTED","detail":"INTERNAL","unchanged":true}""");
        reportAccepted = false;
        worker.publish(permit);
        assertEquals("parked", state);
        assertTrue(events.indexOf("park") < events.indexOf("checked"));
        reportAccepted = true;
        worker.recover();
        assertEquals(2, reported.size());
        assertEquals(reported.getFirst(), reported.getLast());
        assertNull(terminal);
        assertEquals(0, deletions);
        revoked = true;
        worker.recover();
        assertEquals("CANCELLED", assertInstanceOf(RunResult.RunFailed.class, terminal).cause());
        assertEquals(1, publications);
        assertEquals(0, launches);
    }

    @Test void lostStorageWithdrawsAvailabilityWithoutRunningAnotherPublisher() throws Exception {
        unresolvedRepair();
        publisherLines = List.of("""
                {"event":"failed","cause":"PUSH_REJECTED","detail":"INTERNAL","unchanged":true}""");
        worker.publish(permit);
        present = false;
        worker.recover();
        assertFalse(assertInstanceOf(dev.codespire.contract.event.RunPublicationParked.class, reported.getLast()).available());
        assertEquals(1, publications);
    }

    @Test void anUnresolvedRepairIsObservedReadOnlyUntilDeliveryIsKnown() throws Exception {
        unresolvedRepair();
        worker.publish(permit);
        assertEquals("publishing", state);
        assertNull(terminal);
        worker.recover();
        assertNull(terminal);
        assertEquals(0, deletions);
        observationLines = List.of("""
                {"event":"pushed","ref":"refs/heads/spire/work-TEST"}""", """
                {"event":"failed","cause":"PUBLISHER_FAILED"}""");
        worker.recover();
        worker.recover();
        assertEquals(2, probes);
        var finished = assertInstanceOf(RunResult.RunFinished.class, terminal);
        assertEquals("refs/heads/spire/work-TEST", finished.pushedRef());
        assertEquals(ready.tokenUsage(), finished.tokenUsage());
        assertEquals(List.of(finished), reported);
        assertEquals(1, deletions);
        assertEquals(0, launches);
    }

    @Test void anUnobservedPublisherRemainsRecoverable(){publisherLines=List.of();finalization=Finalization.faulted("TEST daemon unavailable");worker.publish(permit);assertEquals(1,publications);assertNull(terminal);assertEquals("publishing",state);assertEquals(0,deletions);assertTrue(reported.isEmpty());}
    @Test void aLateCancelCannotEraseAnObservedPush(){lateCancel=true;worker.publish(permit);assertEquals("refs/heads/spire/TEST-held",assertInstanceOf(RunResult.RunFinished.class,terminal).pushedRef());assertEquals(1,deletions);}
    @Test void aCancelledPermitRetainsTheWorkspaceAndUsage(){cancelled=true;worker.publish(permit);assertEquals("CANCELLED",assertInstanceOf(RunResult.RunFailed.class,terminal).cause());assertEquals(ready.tokenUsage(),((RunResult.RunFailed)terminal).tokenUsage());assertEquals(0,deletions);}
    @Test void aRefusedPublisherRetainsItsBlockedPaths(){publisherLines=List.of("{\"event\":\"gate_refused\",\"blocked\":[{\"path\":\"TEST-file\",\"kind\":\"MODIFY\"}]}");worker.publish(permit);var finished=assertInstanceOf(RunResult.RunFinished.class,terminal);assertTrue(finished.refused());assertEquals(List.of(new RunResult.BlockedChange("TEST-file","MODIFY")),finished.blocked());assertEquals(0,deletions);}
    @Test void aCancelledReadyRunIsRecoveredWithoutPublishing(){cancelled=true;worker.recover();assertEquals("CANCELLED",assertInstanceOf(RunResult.RunFailed.class,terminal).cause());assertEquals(ready.tokenUsage(),((RunResult.RunFailed)terminal).tokenUsage());assertEquals(0,publications);assertEquals(0,deletions);assertEquals(1,runtime.cancelled.size());}
    @Test void anAbandonedBuildIsNeverRebuilt(){state="building";worker.recover();assertEquals("SALVAGE_FAILED",assertInstanceOf(RunResult.RunFailed.class,terminal).cause());assertNull(((RunResult.RunFailed)terminal).tokenUsage());assertEquals(0,launches);assertEquals(0,publications);assertEquals(0,deletions);assertEquals(1,runtime.cancelled.size());}
    @Test void anExecutingRunIsNotRecoveredAsAnOrphan(){state="building";worker.registry.register(command.runId(),"TEST-harness",new RunHandle(command.runId(),"TEST-unit"),RunNotes.IGNORING);worker.recover();assertNull(terminal);assertTrue(runtime.cancelled.isEmpty());}
    @Test void publisherFailuresRedactTheRotatedCredentialBeforeReporting(){
        publicationFailureCredentials(false);worker.publish(permit);
        var failure=assertInstanceOf(RunResult.RunFailed.class,terminal);assertEquals("PUSH_TRANSPORT_FAILED",failure.cause());
        assertFalse(failure.detail().contains("TEST-current-publisher-secret"));assertFalse(failure.detail().contains("TEST push failed"));
        assertEquals(ready.tokenUsage(),failure.tokenUsage());assertEquals(List.of(failure),reported);assertEquals(0,deletions);
    }
    @Test void unreadablePublicationCredentialsKeepTheErrorTextInsideRecovery(){
        publicationFailureCredentials(true);worker.publish(permit);
        assertEquals(1,publications);assertNull(terminal);assertEquals("publishing",state);assertTrue(reported.isEmpty());assertEquals(0,deletions);
    }
    void publicationFailureCredentials(boolean unreadable){
        assertNotEquals(command.execution().scmCredential(),permit.scmCredential(),"The old scrub must not accidentally contain the rotated credential");
        publisherLines=List.of("{\"event\":\"failed\",\"cause\":\"PUSH_FAILED\",\"detail\":\"TEST push failed: TEST-current-publisher-secret\"}");
        worker.failures=new RunFailures();worker.failures.enterprise=RunLauncherTest.noCorporateEnvironment();
        worker.failures.credentials=new Credentials(){
            @Override public Scm scm(String id,String packed){
                if(permit.scmCredential().equals(packed)){if(unreadable)throw new IllegalStateException("TEST key unavailable");return new Scm("TEST-bot","TEST-current-publisher-secret","TEST-bot","TEST-current-publisher-secret");}
                return new Scm("TEST-bot","TEST-original-secret","TEST-bot","TEST-original-secret");
            }
            @Override public Map<String,String> harnessEnv(String id,String packed){return Map.of();}
        };
    }
}
