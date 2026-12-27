package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.*;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** A land fix is a repair of the pull request: it has a count of its own, beside the builds of the plan (artyomsv/code-spire#767). */
@QuarkusTest
@TestSecurity(user="TEST-land-admin",roles="spire-admin")
class WorkLandRepairsIT extends WorkLandFixture {
    private RunCommand.ExecuteWorkRun dispatchedFix() {
        int before=heldCommands.size();drainFix();
        assertEquals(before+1,heldCommands.size(),"one fix run is dispatched");
        return heldCommands.getLast();
    }
    /** A land fix whose checks failed: the item asks whether to build again. */
    private WorkGate fixFailedItsChecks(String id) {
        openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),"f".repeat(40),List.of("TEST-file"),Map.of("INPUT",7L),9));
        verifier.drain();verifyResults.apply(failed(verifies.getLast()));
        assertEquals("verify_failed",store.load(id).reason());
        return store.load(id).gate();
    }

    /** A repair has a count of its own (artyomsv/code-spire#767), and the land view counts the repairs left, not the builds. */
    @Test void aPlanThatUsedAllItsBuildsStillGetsALandFix() throws Exception {
        String id=approved();
        buildsUsed(id);repairsUsed(id,WorkProgress.REPAIRS_PER_ITEM-2);
        assertEquals(2,resource.get(id).land().attemptsAllowed(),"two repairs left are fewer than the three attempts of the setting");
        openAt(HEAD,"unstable","failure");
        land.drain();
        assertEquals(1,fixes(id));
        WorkItemEvent fixing=store.load(id);
        assertEquals("build",fixing.phase());assertEquals("active",fixing.workflowStatus(),fixing.reason());
        assertEquals(fixing.policy().limits().maxRunsPerItem(),fixing.progress().runs(),"a land fix is no build of the plan");
        assertEquals(14,fixing.progress().repairs());
        assertEquals(2,resource.get(id).land().attemptsAllowed(),"the fix that runs, and the one repair that is left");
        dispatchedFix();
    }
    @Test void theLastRepairIsShownAsTheLastAttempt() throws Exception {
        String id=approved();repairsUsed(id,WorkProgress.REPAIRS_PER_ITEM-1);
        WorkItemResource.LandView before=resource.get(id).land();
        assertEquals(0,before.attempt());assertEquals(1,before.attemptsAllowed());
        openAt(HEAD,"unstable","failure");land.drain();
        assertEquals(WorkProgress.REPAIRS_PER_ITEM,store.load(id).progress().repairs());
        WorkItemResource.LandView during=resource.get(id).land();
        assertEquals(1,during.attempt());assertEquals(1,during.attemptsAllowed(),"attempt 1 of 1, although no repair is left");
    }
    /** The plan has no build left, so a retry that counted as one would be refused. */
    @Test void aRetryInsideALandFixIsOneMoreRepair() throws Exception {
        String id=approved();buildsUsed(id);
        fixFailedItsChecks(id);
        assertEquals(1,store.load(id).progress().repairs());
        approve(id);
        WorkItemEvent again=store.load(id);
        assertEquals("build",again.phase());assertEquals(2,again.progress().repairs());
        assertEquals(again.policy().limits().maxRunsPerItem(),again.progress().runs(),"no build of the plan");
        assertEquals(HEAD,dispatchedFix().execution().baseCommit());
        assertEquals(1,fixes(id),"the same land fix");
    }
    @Test void aRetryInsideALandFixWithNoRepairLeftIsHandedOver() throws Exception {
        String id=approved();repairsUsed(id,WorkProgress.REPAIRS_PER_ITEM-1);
        WorkGate gate=fixFailedItsChecks(id);int dispatched=heldCommands.size();
        WorkItemTransitions.Outcome retry=transitions.answer(gate.id(),gate.version(),"TEST-retry-"+UUID.randomUUID(),true,null,"TEST-land-admin");
        assertEquals(200,retry.status());assertEquals("land_fix_stopped",retry.reason());
        handed(id,"land_fix_stopped");assertEquals("policy_cap_reached",effect(id,"note"));
        assertEquals("maxRepairsPerItem",resource.get(id).limitStop().limit());
        WorkItemEvent item=store.load(id);
        assertEquals(HEAD,item.progress().execution().head(),"the approved head, never the fix's unpushed one");
        assertEquals(WorkProgress.REPAIRS_PER_ITEM,item.progress().repairs());
        assertEquals(1,item.progress().runs());assertTrue(item.policy().limits().maxRunsPerItem()>1,"the plan still has builds");
        dispatcher.drain();assertEquals(dispatched,heldCommands.size(),"no build is sent");
    }
}
