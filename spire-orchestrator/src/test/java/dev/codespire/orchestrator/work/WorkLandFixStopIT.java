package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.*;
import dev.codespire.contract.review.*;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.*;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.sql.*;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A code refusal at land is fixed on the same pull request (M4 land, spec §7.5, A6, A7, A9): the item rewinds to
 * build, the fix runs on the item branch from the approved head, verify runs, deliver pushes with the lease and keeps
 * the pull request, the reviewer looks again, and a new land gate opens on the new head. The sweep, the decider, the
 * assembly, the dispatcher, delivery and review are production; GitHub is WireMock and the run worker is the bus.
 */
@QuarkusTest
@TestSecurity(user="TEST-land-admin",roles="spire-admin")
class WorkLandFixStopIT extends WorkLandFixFixture {
    // --- a fix that stops short of its next land gate is handed, never wedged (review of slice 7b) ---
    @Test void aFixStoppedBeforeItsRunIsHandedAndCanLandAgain() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        // An assembly refusal stops the fix build before any run: the pull request stays open.
        execute("UPDATE llm_model SET pricing_mode='METERED' WHERE id=?",modelId);dispatcher.drain();
        handedAtLand(id,"land_fix_stopped");
        assertEquals("handed",latestEffect(id,"state"));assertEquals("land_fix_stopped",latestEffect(id,"reason"));
        assertTrue(latestEffect(id,"note").startsWith("model_pricing_incomplete"),"the land step names what stopped the fix");
        WorkItemEvent item=store.load(id);
        assertEquals(HEAD,item.progress().execution().head(),"handed on the head that was approved");
        assertNotNull(item.progress().execution().pullRequest());
        assertFalse(resource.get(id).land().fixInProgress());noAttemptLeftStarted(id);
        long generation=item.generation();
        WorkItemTransitions.Outcome readmit=transitions.resume(id,store.history(id).size(),true);
        assertEquals(409,readmit.status());assertEquals("readmission_land_pending",readmit.reason());
        assertEquals(generation,store.load(id).generation());
        // Recheck is refused there (amendment 3); Retry land opens a fresh gate on that head.
        WorkItemTransitions.Outcome recheck=transitions.resume(id,store.history(id).size(),false);
        assertEquals(409,recheck.status());assertEquals("retry_land_required",recheck.reason());
        WorkItemTransitions.Outcome retry=retryLand(id);
        assertEquals(200,retry.status(),retry.reason());
        WorkItemEvent gated=store.load(id);
        assertEquals("land",gated.phase());assertEquals("waiting_approval",gated.workflowStatus());assertEquals(HEAD,gated.gate().artifact());
        approve(id);
        assertEquals("land",store.load(id).phase());
    }
    @Test void rejectingVerifyEndsTheLandFixWithoutHandOff() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),FIXED,List.of("TEST-file"),Map.of("INPUT",7L),9));
        verifier.drain();verifyResults.apply(failed(verifies.getLast()));
        WorkGate gate=store.load(id).gate();
        WorkItemTransitions.Outcome stop=transitions.answer(gate.id(),gate.version(),"TEST-stop-"+UUID.randomUUID(),false,null,"TEST-land-admin");
        assertEquals(200,stop.status(),stop.reason());
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals("verify_stopped_by_operator", store.load(id).reason());
        assertEquals("refused", latestEffect(id, "state"));
        assertFalse(WorkItemLifecycle.landFixInProgress(WorkItemTransitions.facts(store.history(id))));
        assertEquals(1,count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='REJECTED'",gate.id()),"the operator's answer is kept");
        noAttemptLeftStarted(id);
    }
}
