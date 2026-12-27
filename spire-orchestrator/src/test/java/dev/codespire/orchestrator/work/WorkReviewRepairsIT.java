package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.*;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** A review fix is a repair of the pull request: it has a count of its own, beside the builds of the plan (artyomsv/code-spire#767). */
@QuarkusTest
@TestSecurity(user="TEST-review-fix-admin",roles="spire-admin")
class WorkReviewRepairsIT extends WorkReviewFixFixture {
    private static final String RESUMED="OPERATOR_RESUMED";
    private static final int REPAIRS_USED=3;

    /** The first batch, whose checks failed: the item asks whether to build again. */
    private WorkGate fixFailedItsChecks(String id) {
        RunCommand.ExecuteWorkRun fix=firstBatch(id);
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),FIXED,List.of("TEST-file"),Map.of("INPUT",7L),9)
                .withStepSummary(new StepSummary(List.of(),List.of(),List.of())));
        verifier.drain();verifyResults.apply(failed(verifies.getLast()));
        assertEquals("verify_failed",store.load(id).reason());
        return store.load(id).gate();
    }

    /** A long plan leaves its pull request as many repairs as a short one (artyomsv/code-spire#767). */
    @Test void aPlanThatUsedAllItsBuildsStillGetsItsRepair() throws Exception {
        String id=delivered(61,"autonomous-two-runs");buildsUsed(id);
        RunCommand.ExecuteWorkRun fix=firstBatch(id);pushed(id,fix,built(id,fix,FIXED));
        WorkItemEvent item=store.load(id);
        assertEquals("review",item.phase());assertEquals("active",item.workflowStatus(),item.reason());
        assertEquals(FIXED,item.progress().execution().head());
        assertEquals(2,item.progress().runs(),"a repair is no build of the plan");assertEquals(1,item.progress().repairs());
    }

    /** A new generation spends the same repairs, so the total of an item stays bounded, whoever starts it again. */
    @Test void aResumedItemKeepsTheRepairsItUsed() throws Exception {
        String id=delivered(61);repairsUsed(id,REPAIRS_USED);
        control.suspend(id,"scm","TEST-person-push-"+UUID.randomUUID(),"900123",FIXED);
        assertEquals("suspended",store.load(id).workflowStatus());
        var resumed=transitions.resumeControlled(id,store.history(id).size(),transitions.observe(store.load(id)),"TEST-operator","TEST-note",HEAD);
        assertEquals(200,resumed.status(),resumed.reason());
        WorkItemEvent item=store.load(id);
        assertEquals(2,item.generation());assertNull(item.progress().execution());assertEquals(REPAIRS_USED,item.progress().repairs());
        // The next build drops the old one too, so the resume itself says whether it started clean.
        WorkItemEvent resume=store.history(id).stream().map(event->(WorkItemEvent)event.payload())
                .filter(event->RESUMED.equals(event.milestone())).findFirst()
                .orElseThrow(()->new AssertionError("no "+RESUMED+" event on "+id));
        assertNull(resume.progress().execution());assertNull(resume.progress().attemptId());
        assertEquals(REPAIRS_USED,resume.progress().repairs());assertEquals(1,resume.progress().runs());
    }

    /** The plan has no build left, so a retry that counted as one would be refused. */
    @Test void aRetryInsideAReviewFixIsOneMoreRepair() throws Exception {
        String id=delivered(61,"autonomous-two-runs");buildsUsed(id);
        fixFailedItsChecks(id);
        assertEquals(1,store.load(id).progress().repairs());
        approve(id);
        WorkItemEvent again=store.load(id);
        assertEquals("build",again.phase());assertEquals(2,again.progress().repairs());
        assertEquals(2,again.progress().runs(),"no build of the plan");
        assertEquals(HEAD,dispatchedFix().execution().baseCommit());
        assertEquals(1,count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?",id),"the same batch");
    }
    @Test void aRetryInsideAReviewFixWithNoRepairLeftIsHandedOver() throws Exception {
        String id=delivered(61);repairsUsed(id,WorkProgress.REPAIRS_PER_ITEM-1);
        WorkGate gate=fixFailedItsChecks(id);int dispatched=heldCommands.size();
        WorkItemTransitions.Outcome retry=transitions.answer(gate.id(),gate.version(),"TEST-retry-"+UUID.randomUUID(),true,null,"TEST-review-fix-admin");
        assertEquals(200,retry.status());assertEquals("review_fix_stopped",retry.reason());
        handedAtReview(id,"review_fix_stopped",HEAD);
        assertEquals("handed",batchColumn(id,1,"state"));assertEquals("policy_cap_reached",batchColumn(id,1,"note"));
        assertEquals("maxRepairsPerItem",resource.get(id).limitStop().limit());
        WorkItemEvent item=store.load(id);
        assertEquals(WorkProgress.REPAIRS_PER_ITEM,item.progress().repairs());
        assertEquals(1,item.progress().runs());assertTrue(item.policy().limits().maxRunsPerItem()>1,"the plan still has builds");
        dispatcher.drain();assertEquals(dispatched,heldCommands.size(),"no build is sent");
    }
}
