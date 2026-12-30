package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.*;
import io.quarkus.test.junit.*;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.*;
import java.time.Instant;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;


@QuarkusTest
@TestSecurity(user="TEST-delivery-admin",roles="spire-admin")
class WorkStopDeliveryIT extends WorkDeliveryFixture {

    @Test void unresolvedPublicationsRotateWithoutOccupyingThePendingBatch() throws Exception {
        String held = buildForVerification("autonomous");
        UUID first = verify(held);
        delivery.advance(first);
        assertEquals(200, control.stopLand(new WorkItemControl.LandRequest(held,store.history(held).size(),"TEST-admin","TEST-stop")).status());
        // Twenty more observations of the same unfinished worker fill an entire sweep.
        execute("""
                WITH attempts AS (
                    INSERT INTO work_phase_attempt(id,work_item_id,generation,phase,state,started_at)
                    SELECT gen_random_uuid(),work_item_id,generation,'deliver','completed',now()
                    FROM work_delivery_effect,generate_series(1,20) WHERE attempt_id=?
                    RETURNING id,work_item_id
                )
                INSERT INTO work_delivery_effect(attempt_id,work_item_id,generation,run_id,state,permit,permit_expires_at)
                SELECT a.id,e.work_item_id,e.generation,e.run_id,e.state,e.permit,e.permit_expires_at
                FROM attempts a JOIN work_delivery_effect e ON a.work_item_id=e.work_item_id
                """, first);
        String active = buildForVerification("autonomous", 56);
        UUID next = verify(active);
        delivery.drain();
        assertEquals(next, permits.getLast().permit().deliveryAttemptId());
        assertEquals(20, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=? AND observed_at IS NOT NULL", held));
        delivery.drain();
        assertEquals(21, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=? AND observed_at IS NOT NULL", held));
    }

    @Test void stopWinsBetweenExpiryReadAndLockedRefusal() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        delivery.advance(attempt);
        var expiry = permits.getFirst().permit().expiresAt();
        QuarkusMock.installMockForType(new WorkClock() {
            boolean stopped;
            @Override public Instant now() {
                if (!stopped) {
                    stopped = true;
                    assertEquals(200, control.stopLand(new WorkItemControl.LandRequest(id,store.history(id).size(),"TEST-admin","TEST-stop")).status());
                }
                return expiry.plusSeconds(1);
            }
        }, WorkClock.class);
        delivery.advance(attempt);
        delivery.drain();
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND state='publishing' AND observed_at IS NOT NULL", attempt));
        publisherFinished(id);
        delivery.drain();
        assertTrue(resource.get(id).pushObservedAfterStop());
    }

    @Test void stopAfterPermitClaimPreventsPublicationEvenOnRecovery() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        stopBeforeSend(control, WorkDispatch.Kind.PUSH);
        delivery.advance(attempt);
        delivery.drain();
        assertEquals("stopped", store.load(id).workflowStatus());
        assertTrue(permits.isEmpty());
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND state='refused'", attempt));
        forge.verify(0, postRequestedFor(urlPathEqualTo(pulls())));
    }

    @Test void stopAfterProposalClaimPreventsThePost() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        delivery.advance(attempt);
        publisherFinished(id);
        stopBeforeSend(control, WorkDispatch.Kind.PROPOSE);
        delivery.advance(attempt);
        delivery.drain();
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals(1, permits.size());
        forge.verify(0, postRequestedFor(urlPathEqualTo(pulls())));
    }

    @Test void aPushFinishingAfterStopCannotOpenAPullRequest() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        delivery.advance(attempt);
        assertEquals(200, control.stopLand(new WorkItemControl.LandRequest(id,store.history(id).size(),"TEST-admin","TEST-stop")).status());
        assertEquals("readmission_publication_unconfirmed", transitions.resume(id,store.history(id).size(),true).reason());
        publisherFinished(id);
        delivery.drain();
        delivery.advance(attempt);
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND reason='push_observed_after_stop'", attempt));
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals(1, permits.size());
        forge.verify(0, postRequestedFor(urlPathEqualTo(pulls())));
    }

    @Test void anExpiredPermitCannotHideALatePublicationFailure() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        publicationOutcome = new RunLaunch.Uncertain(new IllegalStateException("TEST-missing reply"));
        delivery.advance(attempt);
        assertEquals(200, control.stopLand(new WorkItemControl.LandRequest(id,store.history(id).size(),"TEST-admin","TEST-stop")).status());
        var permit = permits.getFirst();
        QuarkusMock.installMockForType(new WorkClock() {
            @Override public Instant now() { return permit.permit().expiresAt().plusSeconds(1); }
        }, WorkClock.class);
        delivery.drain();
        assertEquals("readmission_publication_unconfirmed", transitions.resume(id,store.history(id).size(),true).reason());
        saga.on(new RunResult.RunFailed(permit.runId(),"AGENT_FAILED","TEST-failed",false,Map.of("INPUT",1L),List.of()));
        delivery.drain();
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND state='refused' AND reason='publication_failed'", attempt));
        assertEquals("work_item_stopped_by_operator", store.load(id).reason());
        assertEquals(1, permits.size());
        forge.verify(0, postRequestedFor(urlPathEqualTo(pulls())));
    }

    @Test void stopWhileOpeningRechecksTheReturnedNumberAfterAReadFailure() throws Exception {
        returnedProposal(true);
    }

    @Test void stopDuringCompletionObservesAnAlreadyClosedProposal() throws Exception {
        returnedProposal(false);
    }

    private void returnedProposal(boolean merged) throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        delivery.advance(attempt);
        publisherFinished(id);
        forge.stubFor(post(urlPathEqualTo(pulls())).willReturn(okJson(proposed(false))));
        String detail = pulls() + "/901";
        forge.stubFor(get(urlPathEqualTo(detail)).willReturn(aResponse().withStatus(503)));
        Runnable stop = () -> assertEquals(200, control.stopLand(new WorkItemControl.LandRequest(
                id, store.history(id).size(), "TEST-admin", "TEST-stop")).status());
        var target = io.quarkus.arc.ClientProxy.unwrap(delivery);
        var original = target.runs;
        if (merged) {
            WorkDispatch boundary = new WorkDispatch() {
                @Override boolean authorize(Coordinates send) {
                    boolean authorized = super.authorize(send);
                    if (authorized) stop.run();
                    return authorized;
                }
            };
            boundary.store = store;
            boundary.dataSource = dataSource;
            QuarkusMock.installMockForType(boundary, WorkDispatch.class);
        } else {
            target.runs = new FactoryRunProjection() {
                @Override public Optional<RunView> find(String run) { return original.find(run); }
                @Override public void pullRequestOpened(String run, long number, String url) {
                    original.pullRequestOpened(run, number, url);
                    stop.run();
                }
            };
        }
        try { delivery.advance(attempt); }
        finally { target.runs = original; }
        assertEquals(901, store.load(id).progress().execution().pullRequest().number());
        assertEquals("readmission_publication_unconfirmed", transitions.resume(id, store.history(id).size(), true).reason());
        assertFalse(externalClose(id));
        forge.verify(getRequestedFor(urlPathEqualTo(detail)));
        String response = proposed(false).replace("}", ",\"state\":\"closed\",\"merged\":" + merged
                + ",\"merge_commit_sha\":\"" + "d".repeat(40) + "\",\"merged_by\":{\"id\":123}}");
        forge.stubFor(get(urlPathEqualTo(detail)).willReturn(okJson(response)));
        delivery.drain();
        delivery.drain();
        var item = store.load(id);
        assertEquals("stopped", item.workflowStatus());
        assertEquals(merged ? "WORK_ITEM_LANDED" : "PULL_REQUEST_CLOSED", item.milestone());
        if (merged) assertEquals("readmission_landed", transitions.resume(id, store.history(id).size(), true).reason());
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND state='delivered'", attempt));
        forge.verify(1, postRequestedFor(urlPathEqualTo(pulls())));
        assertEquals(!merged, externalClose(id));
    }

    @Test void aLostProposalAnswerAfterStopIsObservedOnceAndBlocksReadmissionUntilKnown() throws Exception { recover("open"); }
    @Test void lostProposalAlreadyClosed() throws Exception { recover("closed"); }
    @Test void lostProposalAlreadyMerged() throws Exception { recover("merged"); }

    private void recover(String state) throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        delivery.advance(attempt);
        publisherFinished(id);
        forge.stubFor(post(urlPathEqualTo(pulls())).willReturn(aResponse().withStatus(503)));
        delivery.advance(attempt);
        assertEquals(200, control.stopLand(new WorkItemControl.LandRequest(id,store.history(id).size(),"TEST-admin","TEST-stop")).status());
        delivery.drain();
        assertEquals("readmission_publication_unconfirmed", transitions.resume(id,store.history(id).size(),true).reason());
        assertFalse(externalClose(id));
        String row = proposed(false).replace("}", ",\"state\":\"" + ("merged".equals(state) ? "closed" : state)
                + "\",\"body\":\"<!-- spire-delivery:" + attempt + " -->\",\"merged_at\":"
                + ("merged".equals(state) ? "\"TEST-time\"" : "null") + "}");
        forge.stubFor(get(urlPathEqualTo(pulls())).withQueryParam("state",equalTo("all"))
                .willReturn(okJson("[" + row.replace(attempt.toString(), "other").replace("901","902") + "," + row + "]")));
        forge.stubFor(get(urlPathEqualTo(pulls()+"/901")).willReturn(okJson(
                "{\"merged\":true,\"merge_commit_sha\":\"" + "d".repeat(40) + "\",\"merged_by\":{\"id\":123}}")));
        delivery.drain();
        delivery.drain();
        var item = store.load(id);
        assertEquals("stopped", item.workflowStatus());
        assertEquals("work_item_stopped_by_operator", item.reason());
        assertEquals(901, item.progress().execution().pullRequest().number());
        if ("merged".equals(state)) {
            assertEquals("123", item.progress().execution().landing().mergedBy());
            assertEquals("readmission_landed", transitions.resume(id,store.history(id).size(),true).reason());
        }
        if ("closed".equals(state)) assertEquals("PULL_REQUEST_CLOSED",item.milestone());
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND state='delivered'", attempt));
        assertEquals(1, permits.size());
        forge.verify(1, postRequestedFor(urlPathEqualTo(pulls())));
    }

}
