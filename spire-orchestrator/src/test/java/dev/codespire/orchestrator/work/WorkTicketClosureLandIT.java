package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemEvent.ClosureDelivery;
import dev.codespire.contract.work.WorkAutomaticRetry;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkExternalClosure;
import dev.codespire.orchestrator.factory.LandSettings;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user="TEST-land-admin", roles="spire-admin")
class WorkTicketClosureLandIT extends WorkLandFixture {
    private void proposal(String state, boolean merged) {
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson("""
                {"number":901,"html_url":"https://forge.example.test/TEST-pull/901","state":"%s","merged":%s}
                """.formatted(state, merged))));
    }

    @Test void proposalLimitPausesWithoutLosingTheCandidate() throws Exception {
        String id = atLandGate();
        var waiting = store.load(id);
        var location = waiting.issue();
        String issues = "/repos/" + scope + "/issues";
        var closed = ticket().put("id", Long.parseLong(location.ref().issueId()))
                .put("number", Integer.parseInt(location.issueKey())).put("html_url", location.link().toString())
                .put("state", "closed");
        forge.stubFor(get(urlEqualTo(issues + "/" + location.issueKey())).willReturn(okJson(closed.toString())));
        forge.stubFor(get(urlPathEqualTo(issues)).willReturn(okJson("[]")));
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(aResponse().withStatus(429).withHeader("Retry-After", "120")));
        forge.resetRequests();
        assertFalse(scanner.scan(source));
        assertEquals(forge.getAllServeEvents().size(), count("SELECT scan_spent FROM work_source WHERE id=?", source));
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND failures=0", source));
        assertEquals(WorkRateWait.REASON, sources.get(source).orElseThrow().health());
        assertFalse(scanner.scan(source));
        assertEquals(waiting, store.load(id));
        execute("UPDATE work_source SET scan_resume_at=NULL WHERE id=?", source);
        proposal("closed", false);
        assertTrue(scanner.scan(source));
        assertEquals(WorkExternalClosure.EXTERNAL_CLOSURE, store.load(id).reason());
        assertEquals(2, forge.findAll(getRequestedFor(urlPathEqualTo(pulls()))).size());
    }

    @Test void stoppedReviewFinishesWhenThePullClosesWithoutAnotherTicketChange() throws Exception {
        String id = delivered(61);
        assertEquals(200, landTransitions.closedByHuman(id, "TEST-close", 901).status());
        var stopped = store.load(id);
        String issues = "/repos/" + scope + "/issues";
        var closed = ticket().put("id", 50061).put("number", 61)
                .put("html_url", stopped.issue().link().toString()).put("state", "closed");
        forge.stubFor(get(urlEqualTo(issues + "/61")).willReturn(okJson(closed.toString())));
        forge.stubFor(get(urlPathEqualTo(issues)).withQueryParam("state", equalTo("open")).willReturn(okJson("[]")));
        proposal("open", false);
        assertTrue(scanner.scan(source));
        assertEquals(stopped, store.load(id));
        assertEquals(1, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", id));

        forge.stubFor(get(urlPathEqualTo(issues)).withQueryParam("state", equalTo("all"))
                .withQueryParam("since", matching(".+")).willReturn(okJson("[]")));
        forge.resetRequests();
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(aResponse().withStatus(503)));
        assertTrue(scanner.scan(source));
        assertEquals(stopped, store.load(id));
        proposal("closed", false);
        assertTrue(scanner.scan(source));
        assertEquals(2, forge.findAll(getRequestedFor(urlEqualTo(issues + "/61"))).size());
        assertEquals(WorkExternalClosure.EXTERNAL_CLOSURE, store.load(id).reason());
        assertEquals(0, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", id));
        WorkClosureAssertions.finished(repository, id, "review");
        assertEquals(0, landings(id));
        assertEquals(0, merges());
    }

    @Test void manualMergeWithoutCommitCompletesOnceAndPreventsReadmission() throws Exception {
        String id = delivered(61);
        assertEquals(200, landTransitions.closedByHuman(id, "TEST-close", 901).status());
        WorkItemEvent stopped = store.load(id);
        int revision = store.history(id).size();
        proposal("closed", true);
        forge.resetRequests();
        assertTrue(externalClose(id));
        assertFalse(externalClose(id));
        assertEquals(1, pullReads());
        WorkItemEvent done = store.load(id);
        assertEquals("completed", done.workflowStatus());
        assertEquals(WorkExternalClosure.TICKET_CLOSED, done.milestone());
        assertEquals(WorkExternalClosure.EXTERNAL_CLOSURE, done.reason());
        assertEquals(stopped.progress(), done.progress());
        assertEquals(List.of(new ClosureDelivery(901, "https://forge.example.test/TEST-pull/901", true)),
                done.closureDeliveries());
        assertEquals("readmission_unavailable", transitions.resume(id, revision + 1, true).reason());
        assertEquals(2, pullReads());
        assertEquals(revision + 1, store.history(id).size());
        assertEquals(0, landings(id));
        assertEquals(0, merges());
    }

    @Test void stoppedReviewRequiresFreshEvidenceEvenAfterACloseEvent() throws Exception {
        String id = delivered(61);
        assertFalse(externalClose(id));
        assertEquals(200, landTransitions.closedByHuman(id, "TEST-closed", 901).status());
        var stopped = store.load(id);
        assertEquals("review", stopped.phase());
        assertEquals("pr_closed_by_human", stopped.reason());
        proposal("open", false);
        assertFalse(externalClose(id));
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(aResponse().withStatus(503)));
        assertFalse(externalClose(id));
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson("""
                {"number":902,"html_url":"https://forge.example.test/TEST-pull/902","state":"closed","merged":false}
                """)));
        assertFalse(externalClose(id));
        assertEquals(stopped, store.load(id));
        proposal("closed", false);
        assertTrue(externalClose(id));
        assertFalse(externalClose(id));
        assertEquals(stopped.progress(), store.load(id).progress());
        assertEquals(List.of(new ClosureDelivery(901, "https://forge.example.test/TEST-pull/901", false)),
                store.load(id).closureDeliveries());
        assertEquals(WorkExternalClosure.EXTERNAL_CLOSURE, store.load(id).reason());
        assertTrue(WorkAutomaticRetry.allowed(store.load(id), new WorkAutomaticRetry.Ended(null, false, false)).isEmpty());
        var completed = store.history(id);
        proposal("open", false);
        assertEquals("readmission_unavailable", transitions.resume(id, completed.size(), true).reason());
        proposal("closed", true);
        assertEquals("readmission_unavailable", transitions.resume(id, completed.size(), true).reason());
        assertEquals(completed, store.history(id));
        assertEquals(0, landings(id));
        assertEquals(0, merges());
        assertEquals(0, count("SELECT count(*) FROM work_tracker_outbox WHERE work_item_id=? AND effect_class='post_land'", id));
    }

    @Test void sameNumberAtAnotherUrlCannotConfirmTheDelivery() throws Exception {
        String id = atLandGate();
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson("""
                {"number":901,"html_url":"https://forge.example.test/other/901","state":"closed","merged":false}
                """)));
        assertFalse(externalClose(id));
        proposal("closed", false);
        assertTrue(externalClose(id));
    }

    @Test void idleLandRepairIsSettledWithTheTicket() throws Exception {
        String id = approved();
        var item = store.load(id);
        execute("UPDATE work_land_effect SET state='fixing' WHERE work_item_id=?", id);
        append(id, WorkItemLifecycle.landFixRequested(item, "land_checks_failed"));
        proposal("closed", false);
        assertTrue(externalClose(id));
        assertEquals("closed", effect(id, "state"));
        assertFalse(WorkItemLifecycle.landFixInProgress(WorkItemTransitions.facts(store.history(id))));
    }

    @Test void clearedExecutionCannotHideAnOpenDelivery() throws Exception {
        String id = atLandGate();
        var item = store.load(id);
        append(id, WorkItemLifecycle.state(item, "stopped", "gate_expired", "WORK_ITEM_REFUSED",
                null, item.progress().usageOnly()));
        proposal("open", false);
        assertFalse(externalClose(id));
        proposal("closed", false);
        assertTrue(externalClose(id));
    }

    private void scanClosure(ObjectNode closed) {
        String issues = "/repos/" + scope + "/issues";
        forge.stubFor(get(urlPathEqualTo(issues)).withQueryParam("state", equalTo("open")).willReturn(okJson("[]")));
        assertTrue(scanner.scan(source));
        forge.stubFor(get(urlPathEqualTo(issues)).withQueryParam("state", equalTo("all"))
                .withQueryParam("since", matching(".+"))
                .willReturn(okJson(mapper.createArrayNode().add(closed).toString())));
        assertTrue(scanner.scan(source));
    }

    @ParameterizedTest
    @ValueSource(booleans={true, false})
    void ticketCloseOnEitherSideOfLandKeepsOneMergeAndOnePairOfEffects(boolean closeFirst) throws Exception {
        landSettings.save(repository, new LandSettings.Input(0, "squash", "close", 3), "TEST-land-admin");
        String id = atLandGate();
        var gate = store.load(id).gate();
        if (closeFirst) {
            proposal("open", false);
            assertFalse(externalClose(id));
            assertEquals(gate, store.load(id).gate());
        }
        approve(id);
        openAt(HEAD, "clean", null);
        merge(merged());
        branchAt(HEAD, 204);
        land.drain();
        var result = store.load(id);
        var location = result.issue();
        var closed = ticket().put("id", Long.parseLong(location.ref().issueId()))
                .put("number", Integer.parseInt(location.issueKey())).put("html_url", location.link().toString())
                .put("state", "closed");
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/" + location.issueKey()))
                .willReturn(okJson(closed.toString())));
        assertEquals(id, intake.accept(signed(FACTORY_ID, closed, "closed")));
        scanClosure(closed);
        land.drain();
        landed(id);
        assertEquals(0, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", id));
        assertEquals(result, store.load(id));
        assertEquals(1, merges());
        assertEquals(1, landings(id));
        assertEquals(2, count("SELECT count(*) FROM work_tracker_outbox WHERE work_item_id=? AND effect_class='post_land'", id));
    }
}
