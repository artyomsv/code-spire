package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.*;
import io.quarkus.test.junit.*;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.time.Instant;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;


@QuarkusTest
@TestSecurity(user="TEST-delivery-admin",roles="spire-admin")
class WorkStopDeliveryIT extends WorkDeliveryFixture {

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

    @Test void lostProposalStillOpen() throws Exception { recover("open"); }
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
