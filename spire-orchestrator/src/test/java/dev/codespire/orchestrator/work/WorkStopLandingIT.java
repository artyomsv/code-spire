package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.*;
import dev.codespire.contract.review.*;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.*;
import io.quarkus.test.junit.*;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;


@QuarkusTest
@TestSecurity(user="TEST-land-admin",roles="spire-admin")
class WorkStopLandingIT extends WorkLandFixture {
    @Test void stopLandEndsALandStillWaitingForChecks() throws Exception {
        String id=approved();Instant start=Instant.now();clockAt(start);
        openAt(HEAD,"unstable","pending");merge(merged());
        land.drain();assertEquals("waiting_checks",effect(id,"state"));
        WorkItemResource.LandView view=resource.get(id).land();
        assertTrue(view.stoppable());assertFalse(view.handedOver());
        WorkItemTransitions.Outcome stop=control.stopLand(new WorkItemControl.LandRequest(id,store.history(id).size(),"TEST-land-admin","TEST-stop before the merge"));
        assertEquals(200,stop.status(),stop.reason());
        assertEquals("stopped",store.load(id).workflowStatus());assertEquals("land_stopped_by_operator",store.load(id).reason());
        assertEquals("refused",effect(id,"state"));assertEquals("land_stopped_by_operator",effect(id,"reason"));
        assertEquals(0,count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND state='started'",id),"the land attempt is finished");
        openAt(HEAD,"clean",null);now.set(start.plusSeconds(120));land.drain();
        assertEquals(0,merges());assertEquals("refused",effect(id,"state"));
    }
    @Test void recoveredMergeRejectsThePreviousSender() throws Exception {
        approved();
        openAt(HEAD, "clean", null);
        merge(merged());
        branchAt(HEAD, 204);
        interruptFirstClaim(WorkDispatch.Kind.MERGE);
        assertThrows(IllegalStateException.class, land::drain);
        land.drain();
        assertEquals(1, merges());
    }

    @Test void stopAfterTheLandClaimWinsBeforeTheMergeCall() throws Exception {
        String id = approved();
        openAt(HEAD, "clean", null);
        stopBeforeSend(control, WorkDispatch.Kind.MERGE);
        land.drain();
        land.drain();
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals("refused", effect(id, "state"));
        assertEquals("land_stopped_by_operator", effect(id, "reason"));
        assertEquals(0, merges());
    }

    @Test void stopAfterSendRecordsTheMergeWithoutCompletingOrCleaning() throws Exception {
        stopAfterSend(() -> {});
    }

    @Test void stopAfterOpenReadCancelsRetryButStillObservesOriginalMerge() throws Exception {
        stopAfterSend(land::drain);
    }

    @jakarta.inject.Inject WorkLandEffects effects;
    @jakarta.inject.Inject WorkMergeRecovery recovery;

    @Test void aLateRetryConflictCannotSettleTheFirstSend() throws Exception {
        String id = approved();
        openAt(HEAD, "clean", null);
        merge(aResponse().withStatus(502));
        land.drain();
        land.drain();
        var retry = effects.read(store.load(id).progress().attemptId());
        assertTrue(retry.priorMergePending());
        land.drain();
        assertEquals(2, merges());
        control.stopLand(new WorkItemControl.LandRequest(id, store.history(id).size(), "TEST-admin", "TEST-stop"));
        recovery.recheck(effects.read(retry.id()), null, WorkMergeRecovery.Read.CONFLICT);
        assertEquals("uncertain", effect(id, "state"));
        assertEquals("readmission_merge_unconfirmed", transitions.resume(id, store.history(id).size(), true).reason());
    }

    private void stopAfterSend(Runnable beforeStop) throws Exception {
        factoryIdentity(FACTORY_ID);
        String id=approved();openAt(HEAD,"clean",null);merge(aResponse().withStatus(502));
        Instant start = Instant.now();
        clockAt(start);
        land.drain();assertEquals("uncertain",effect(id,"state"));
        beforeStop.run();
        assertTrue(resource.get(id).land().stoppable());
        WorkItemTransitions.Outcome stop=control.stopLand(new WorkItemControl.LandRequest(id,store.history(id).size(),"TEST-land-admin","TEST-stop after the merge"));
        assertEquals(200, stop.status());
        assertEquals("uncertain", effect(id, "state"));
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals("readmission_merge_unconfirmed", transitions.resume(id, store.history(id).size(), true).reason());
        land.drain();
        now.set(start.plusSeconds(7 * 3600));
        land.drain();
        assertEquals("uncertain", effect(id, "state"));
        assertEquals(1, merges());
        mergedBy(FACTORY_ID);
        now.set(now.get().plusSeconds(120));
        land.drain();
        land.drain();
        var stopped = store.load(id);
        assertEquals("stopped", stopped.workflowStatus());
        assertEquals("land_stopped_by_operator", stopped.reason());
        assertEquals("TEST-stop after the merge", stopped.control().note());
        assertEquals(MERGED, resource.get(id).progress().execution().landing().mergeCommit());
        assertEquals(WorkLanding.FACTORY, stopped.progress().execution().landing().mergedBy());
        assertEquals("readmission_landed", transitions.resume(id, store.history(id).size(), true).reason());
        assertEquals(1, landings(id));
        assertEquals(1, merges());
        assertEquals(0, deletes());
        assertEquals("done", effect(id, "state"));
        assertFalse(resource.get(id).land().stoppable());
    }

    // --- a lost merge on an item taken over keeps reading (review of the branch) ---
    // GitHub can finish a merge after its edge gave up (A5), and the factory's own merged webhook is left to this row.
    @Test void aTakeoverDuringAnUncertainMergeKeepsReadingAnOpenPullRequest() throws Exception {
        factoryIdentity(FACTORY_ID);
        String id=approved();Instant start=Instant.now();clockAt(start);
        openAt(HEAD,"clean",null);merge(aResponse().withStatus(502));branchAt(HEAD,204);
        land.drain();assertEquals("uncertain",effect(id,"state"));
        control.suspend(id,"github","TEST-land-push-4","900555",HEAD);
        land.drain();
        assertEquals("uncertain",effect(id,"state"),"an open pull request does not prove the sent merge will not finish");
        assertEquals(1,merges(),"and the row only reads");
        WorkItemTransitions.Outcome resume=control.resume(id,"TEST-operator",new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE,store.history(id).size(),"TEST-binding","TEST-note"));
        assertEquals(409,resume.status());assertEquals("readmission_merge_unconfirmed",resume.reason());
        mergedBy(FACTORY_ID);now.set(start.plusSeconds(120));land.drain();
        assertEquals(1,merges());assertEquals(1,landings(id));landed(id);
    }
    @Test void aHeldMergeStillOpenAfterTheBoundIsRefused() throws Exception {
        String id=approved();Instant start=Instant.now();clockAt(start);
        openAt(HEAD,"clean",null);merge(aResponse().withStatus(502));
        land.drain();control.suspend(id,"github","TEST-land-push-5","900555",HEAD);
        land.drain();assertEquals("uncertain",effect(id,"state"));
        now.set(start.plus(java.time.Duration.ofHours(6)).plusSeconds(1));land.drain();
        assertEquals("refused",effect(id,"state"));assertEquals("publication_held_by_human",effect(id,"reason"));
        assertEquals(1,merges());
    }

}
