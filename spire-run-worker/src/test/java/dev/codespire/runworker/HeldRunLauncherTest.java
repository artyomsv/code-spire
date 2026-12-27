package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.harness.*;
import dev.codespire.runtime.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.function.*;
import static org.junit.jupiter.api.Assertions.*;

class HeldRunLauncherTest {
    static final String HEAD="a".repeat(40);
    static final RunCommand.ExecuteWorkRun COMMAND=new RunCommand.ExecuteWorkRun(new RunCommand.ExecuteRun(
            "run::github:TEST-work/app:TEST-held:1",new RepoRef("TEST-work","app"),"https://forge.example.test/TEST-work/app.git",
            "main","b".repeat(40),"spire/TEST-held","TEST instruction","TEST-harness","TEST-model","TEST-image",List.of(),60,"TEST-scm","TEST-harness"),
            new WorkRunBinding("TEST-work",1,UUID.randomUUID(),"c".repeat(64)));
    static final String CHECKPOINT="{\"event\":\"checkpoint\",\"head\":\""+HEAD+"\",\"changed\":[{\"path\":\"TEST-file\",\"kind\":\"MODIFIED\"}]}";
    static class HeldRuntime extends RunLauncherTest.FakeRuntime implements PublicationRuntime {
        PublicationKey binding;
        RunUnitSpec created;
        @Override public RunHandle createHeld(RunUnitSpec unit,PublicationKey key){binding=key;created=unit;lifecycle.add("create-held");return new RunHandle(COMMAND.runId(),"TEST-unit");}
        @Override public boolean publicationHeld(RunHandle run){return binding!=null;}
        // Builds never verify; a call here would be a launcher bug.
        @Override public dev.codespire.runtime.VerifyRun verifyHeld(RunHandle run,PublicationKey key,dev.codespire.runtime.VerifyUnitSpec spec,java.util.function.BooleanSupplier mayContinue){throw new AssertionError("a build launch must not verify");}
        @Override public void removeVerify(RunHandle run,java.util.UUID attempt){throw new AssertionError("a build launch must not verify");}
        @Override public Finalization publishHeld(RunHandle run,PublicationKey key,UUID permit,RunUnitSpec unit,Consumer<String> lines,BooleanSupplier mayStart){throw new UnsupportedOperationException("TEST does not publish");}
        @Override public void destroyHeld(RunHandle run,PublicationKey key){throw new UnsupportedOperationException("TEST must retain");}
    }
    final HeldRuntime runtime=new HeldRuntime();
    final RunLauncherTest.FakeAdapter adapter=new RunLauncherTest.FakeAdapter();
    final RunLauncher launcher=RunLauncherTest.launcher(runtime,adapter);
    @BeforeEach void fixture(){
        adapter.usage=UsageReport.of(Map.of(TokenBucket.INPUT,7L));runtime.publisherLines=List.of(CHECKPOINT);
        launcher.builder=new RunUnitBuilder(){
            @Override BuiltUnit builtRun(RunCommand.ExecuteRun command,HarnessAdapter harness){throw new AssertionError("Held work cannot use automatic topology");}
            @Override BuiltUnit builtHeld(RunCommand.ExecuteWorkRun command,HarnessAdapter harness){return BuiltUnit.direct(null); /* TEST runtime reads no topology; real builder is covered by delivery IT. */}
        };
    }
    @AfterEach void threads(){launcher.stopStreams();}
    RunResult launch(){return launcher.launchHeld(COMMAND,RunObserver.IGNORING,unit->{});}
    @Test void anObservedCheckpointBecomesReadinessWithMeasuredUsage(){
        var ready=assertInstanceOf(RunResult.RunWorkReady.class,launch());
        assertEquals(COMMAND.work(),ready.work());assertEquals(HEAD,ready.head());assertEquals(List.of("TEST-file"),ready.changedPaths());
        assertEquals(Map.of("INPUT",7L),ready.tokenUsage());assertTrue(ready.activeWallSeconds()>0);
    }
    @Test void theReadyResultCarriesTheSummary(){
        // The summary is scrubbed in the worker: the agent ran with the model key and can quote it into the file (A9).
        runtime.publisherLines=List.of(CHECKPOINT,"{\"event\":\"step_summary\",\"json\":\"{\\\"decisions\\\":[\\\"TEST-decision "+RunLauncherTest.MODEL_KEY+"\\\"]}\"}");
        var ready=assertInstanceOf(RunResult.RunWorkReady.class,launch());
        assertNotNull(ready.stepSummary());var decision=ready.stepSummary().decisions().getFirst();
        assertTrue(decision.startsWith("TEST-decision "),decision);assertFalse(decision.contains(RunLauncherTest.MODEL_KEY),"the model key reached the summary");
    }
    /** A held build's ready carries what its egress proxy saw, refused hosts included: the build still checkpointed. */
    @Test void theReadyResultCarriesTheEgress(){
        runtime.egress=List.of(new EgressAttempt("api.openai.com",443,true),new EgressAttempt("TEST-undeclared.example.test",443,false));
        var ready=assertInstanceOf(RunResult.RunWorkReady.class,launch());
        assertEquals(List.of(new RunResult.EgressAttempt("api.openai.com",443,true),new RunResult.EgressAttempt("TEST-undeclared.example.test",443,false)),ready.egress());
    }
    @Test void noSummaryLineMeansNull(){assertNull(assertInstanceOf(RunResult.RunWorkReady.class,launch()).stepSummary());}
    @Test void aFinishedHeldBuildRetainsItsUnit(){assertInstanceOf(RunResult.RunWorkReady.class,launch());assertTrue(runtime.destroyed.isEmpty());}
    @Test void anAlreadyStoppedHeldBuildNeedsNoCancellation(){assertInstanceOf(RunResult.RunWorkReady.class,launch());assertTrue(runtime.cancelled.isEmpty());}
    @Test void heldCreationUsesTheFullPublicationBinding(){launch();assertEquals(new PublicationKey(COMMAND.work().publicationKey()),runtime.binding);}
    @Test void durableTopologyPrecedesResourceCreation(){
        launcher.launchHeld(COMMAND,RunObserver.IGNORING,unit->{assertNull(runtime.binding);runtime.lifecycle.add("persist-topology");});
        assertEquals(List.of("persist-topology","create-held","salvage"),runtime.lifecycle);
    }
    @Test void aTopologyWriteFailureCreatesNoResource(){
        var result=assertInstanceOf(RunResult.RunFailed.class,launcher.launchHeld(COMMAND,RunObserver.IGNORING,unit->{throw new IllegalStateException("TEST database unavailable");}));
        assertEquals("RUNTIME_UNAVAILABLE",result.cause());assertNull(runtime.binding);
    }
    /** What is added for the start, a link to the build store, must be in no saved unit. */
    @Test void theUnitThatIsStartedIsAskedForAfterTheSave(){
        RunUnitSpec topology=HeldBuildFixture.unit(COMMAND.runId()),withALink=topology.withFetchHosts(Set.of("test-store.example"));
        launcher.builder=new RunUnitBuilder(){@Override BuiltUnit builtHeld(RunCommand.ExecuteWorkRun command,HarnessAdapter harness){return BuiltUnit.direct(topology);}};
        List<RunUnitSpec> saved=new ArrayList<>();
        RunObserver observer=new NoOpRunObserver(){@Override public RunUnitSpec startUnit(RunUnitSpec unit){assertEquals(List.of(topology),saved);assertEquals(topology,unit);return withALink;}};
        launcher.launchHeld(COMMAND,observer,saved::add);
        assertEquals(List.of(topology),saved);assertEquals(withALink,runtime.created);
    }
    @Test void aLinkThatCannotBeMadeCreatesNothingAndMayBeTriedAgain(){
        RunObserver observer=new NoOpRunObserver(){@Override public RunUnitSpec startUnit(RunUnitSpec unit){throw UnitNotStartedException.runtime("the build store's link could not be made (tls)");}};
        var result=assertInstanceOf(RunResult.RunFailed.class,launcher.launchHeld(COMMAND,observer,unit->{}));
        assertEquals("RUNTIME_UNAVAILABLE",result.cause());assertTrue(result.retryable());assertNull(runtime.binding);
        assertTrue(result.detail().contains("the build store's link could not be made (tls)"),result.detail());
    }
    /** The arm says it with the clone's own line. The build that it starts from is not touched. */
    @Test void aCloneWhoseStoreWasSilentMayBeTriedAgain(){
        launcher.runtime=new HeldRuntime(){@Override public RunHandle createHeld(RunUnitSpec unit,PublicationKey key){throw new IllegalStateException("init container failed with exit 1 for run TEST: STORE_UNAVAILABLE: no_time");}};
        var result=assertInstanceOf(RunResult.RunFailed.class,launch());
        assertEquals("RUNTIME_UNAVAILABLE",result.cause());assertTrue(result.retryable());
        assertTrue(result.detail().contains("STORE_UNAVAILABLE"),result.detail());
    }
    @Test void aRuntimeWithoutRetentionCannotLaunch(){
        var ordinary=new RunLauncherTest.FakeRuntime();launcher.runtime=ordinary;
        var result=assertInstanceOf(RunResult.RunFailed.class,launch());assertEquals("BAD_COMMAND",result.cause());
        assertTrue(result.detail().contains("cannot retain publication"));assertTrue(ordinary.lifecycle.isEmpty());
    }
    @Test void anEscapedPushCannotBecomeReadiness(){
        runtime.publisherLines=List.of(CHECKPOINT,"{\"event\":\"pushed\",\"ref\":\"refs/heads/spire/TEST-held\"}");
        var failure=assertInstanceOf(RunResult.RunFailed.class,launch());assertEquals("PUBLISHER_FAILED",failure.cause());
        assertTrue(failure.detail().contains("escaped the initial hold"));assertEquals(Map.of("INPUT",7L),failure.tokenUsage());
    }
    @Test void noCheckpointCannotBecomeReadiness(){
        runtime.publisherLines=List.of();var result=assertInstanceOf(RunResult.RunFailed.class,launch());
        assertEquals("PUBLISHER_FAILED",result.cause());assertTrue(result.detail().contains("no observed checkpoint"));assertEquals(Map.of("INPUT",7L),result.tokenUsage());
    }
    /** A held build's publisher has no permit, so its silence settles the push, which an ordinary run's does not. */
    @Test void aFailedHeldBuildWithASilentPublisherPushedNothing(){
        runtime.publisherLines=List.of();runtime.finalization=Finalization.salvaged(3,"TEST exit");
        assertEquals(false,assertInstanceOf(RunResult.RunFailed.class,launch()).facts().pushed());
    }
    /** The held publisher's empty checkpoint at the base (M4 slice 3, §6.7). */
    static final String EMPTY_CHECKPOINT="{\"event\":\"checkpoint\",\"head\":\""+"b".repeat(40)+"\",\"changed\":[],\"empty\":true}";
    @Test void anEmptyCheckpointIsReady(){
        runtime.publisherLines=List.of(EMPTY_CHECKPOINT);
        var ready=assertInstanceOf(RunResult.RunWorkReady.class,launcher.launchHeld(COMMAND.allowingEmpty(),RunObserver.IGNORING,unit->{}));
        assertTrue(ready.empty());assertEquals("b".repeat(40),ready.head());assertNull(ready.startFromHead());
        assertEquals(Map.of("INPUT",7L),ready.tokenUsage());
    }
    /** Only a plan step may finish empty (decision 14): a forged or misrouted empty line fails as today's idle build. */
    @Test void anEmptyCheckpointWithoutTheAllowanceFails(){
        runtime.publisherLines=List.of(EMPTY_CHECKPOINT);
        var result=assertInstanceOf(RunResult.RunFailed.class,launch());
        assertEquals("PUBLISHER_FAILED",result.cause());assertTrue(result.detail().contains("no observed checkpoint"));
        assertEquals(Map.of("INPUT",7L),result.tokenUsage());
    }
    /** A run started from a checkpoint always bundles its start (amendment 3): an empty line from one is never a ready. */
    @Test void anEmptyCheckpointFromACheckpointStartFails(){
        runtime.publisherLines=List.of(EMPTY_CHECKPOINT);
        var fromCheckpoint=new RunCommand.ExecuteWorkRun(COMMAND.execution().fromCheckpoint("TEST-previous","b".repeat(40)),COMMAND.work()).allowingEmpty();
        var result=assertInstanceOf(RunResult.RunFailed.class,launcher.launchHeld(fromCheckpoint,RunObserver.IGNORING,unit->{}));
        assertEquals("PUBLISHER_FAILED",result.cause());assertTrue(result.detail().contains("no observed checkpoint"));
    }
    @Test void anOrdinaryCheckpointIsNeverEmpty(){
        assertFalse(assertInstanceOf(RunResult.RunWorkReady.class,launcher.launchHeld(COMMAND.allowingEmpty(),RunObserver.IGNORING,unit->{})).empty());
    }
    @Test void aRefusedCheckpointCannotBecomeReadiness(){
        runtime.publisherLines=List.of(CHECKPOINT,"{\"event\":\"gate_refused\",\"blocked\":[{\"path\":\"TEST-file\",\"kind\":\"MODIFIED\"}]}");
        assertTrue(assertInstanceOf(RunResult.RunFinished.class,launch()).refused());
    }
    static final String SUMMARY="{\"event\":\"step_summary\",\"json\":\"{\\\"deviations\\\":[\\\"LEFT T1: TEST-reason\\\"]}\"}";
    static final String MARKS_LEFT="{\"event\":\"failed\",\"cause\":\"MERGE_UNRESOLVED\",\"detail\":\"TEST-file\"}";
    /** What the agent left explains a build nobody publishes, so it travels with the refusal (artyomsv/code-spire#694). */
    @Test void aRefusedBuildCarriesTheSummary(){
        runtime.publisherLines=List.of(SUMMARY,"{\"event\":\"gate_refused\",\"blocked\":[{\"path\":\"TEST-file\",\"kind\":\"MODIFIED\"}]}");
        assertEquals(List.of("LEFT T1: TEST-reason"),assertInstanceOf(RunResult.RunFinished.class,launch()).stepSummary().deviations());
    }
    @Test void anUnfinishedMergeFailsWithTheSummary(){
        runtime.publisherLines=List.of(SUMMARY,MARKS_LEFT);
        RunResult.RunFailed result=assertInstanceOf(RunResult.RunFailed.class,launch());
        assertEquals("MERGE_UNRESOLVED",result.cause());assertEquals(List.of("LEFT T1: TEST-reason"),result.stepSummary().deviations());
    }
    /** An agent nobody saw end can still have said what it left. */
    @Test void aLostAgentsBuildCarriesTheSummary(){
        runtime.publisherLines=List.of(SUMMARY);runtime.salvageFails=new IllegalStateException("TEST daemon went away");
        RunResult.RunFailed result=assertInstanceOf(RunResult.RunFailed.class,launch());
        assertEquals("SALVAGE_FAILED",result.cause());assertEquals(List.of("LEFT T1: TEST-reason"),result.stepSummary().deviations());
    }
    /** The marks were there before the agent started, so they never hide why the agent itself failed. */
    @Test void anAgentThatFailedKeepsItsCauseWhenMarksAreLeft(){
        runtime.finalization=Finalization.salvaged(3,"TEST exit");runtime.publisherLines=List.of(MARKS_LEFT);
        assertEquals("HARNESS_EXIT_NONZERO",assertInstanceOf(RunResult.RunFailed.class,launch()).cause());
        runtime.finalization=Finalization.faulted("TEST unknown agent");
        assertEquals("SALVAGE_FAILED",assertInstanceOf(RunResult.RunFailed.class,launch()).cause());
    }
    @Test void anUnobservedAgentCannotBecomeReadiness(){
        runtime.finalization=Finalization.faulted("TEST unknown agent");
        assertFalse(launch() instanceof RunResult.RunWorkReady);assertFalse(runtime.cancelled.isEmpty());
    }
    @Test void anUnobservedPushRetainsItsUncertainOutcome(){
        runtime.finalization=Finalization.faulted("TEST unknown agent");
        runtime.publisherLines=List.of(CHECKPOINT,"{\"event\":\"pushed\",\"ref\":\"refs/heads/spire/TEST-held\"}");
        var result=assertInstanceOf(RunResult.RunFinished.class,launch());
        assertTrue(result.agentUnobserved());assertEquals("refs/heads/spire/TEST-held",result.pushedRef());
        assertEquals(Map.of("INPUT",7L),result.tokenUsage());assertFalse(runtime.cancelled.isEmpty());
    }
}
