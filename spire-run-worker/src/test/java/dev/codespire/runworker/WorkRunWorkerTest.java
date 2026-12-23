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

class WorkRunWorkerTest extends WorkWorkerFixture {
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
