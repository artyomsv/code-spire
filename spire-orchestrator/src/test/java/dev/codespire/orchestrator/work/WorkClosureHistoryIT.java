package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.port.PullRequestSink.ProposalState;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkItemEvent.ClosureDelivery;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkExternalClosure;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user="TEST-land-admin", roles="spire-admin")
class WorkClosureHistoryIT extends WorkLandFixture {
    private static final String LATER_URL = "https://forge.example.test/TEST-pull/902";

    private void proposal(ProposalState state) {
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson("""
                {"number":901,"html_url":"https://forge.example.test/TEST-pull/901","state":"closed","merged":%s}
                """.formatted(state == ProposalState.MERGED))));
    }

    private String clearedHistory() throws Exception {
        String id = delivered(61);
        assertEquals(200, landTransitions.closedByHuman(id, "TEST-close", 901).status());
        WorkItemEvent stopped = store.load(id);
        WorkExecution later = stopped.progress().execution().delivered(new PullRequestRef(902, LATER_URL));
        append(id, WorkItemLifecycle.state(stopped, "stopped", stopped.reason(), "TEST_HISTORY", null,
                stopped.progress().withExecution(later)));
        append(id, WorkItemLifecycle.state(stopped, "stopped", stopped.reason(), "TEST_CLEARED", null,
                stopped.progress().usageOnly()));
        assertNull(store.load(id).progress().execution());
        return id;
    }

    private void scanClosedTicket(WorkItemEvent stopped) {
        String issues = "/repos/" + scope + "/issues";
        ObjectNode closed = ticket().put("id", 50061).put("number", 61)
                .put("html_url", stopped.issue().link().toString()).put("state", "closed");
        forge.stubFor(get(urlEqualTo(issues + "/61")).willReturn(okJson(closed.toString())));
        forge.stubFor(get(urlPathEqualTo(issues)).willReturn(okJson("[]")));
        assertTrue(scanner.scan(source));
    }

    @ParameterizedTest
    @CsvSource({"DIRECT,MERGED", "SCAN,MERGED", "DIRECT,CLOSED", "SCAN,CLOSED"})
    void closedDeliveriesSurviveClearedExecution(WorkTicketClosure.Origin origin, ProposalState earlier) throws Exception {
        String id = clearedHistory();
        int revision = store.history(id).size();
        proposal(earlier);
        String laterPath = "/repos/" + scope + "/pulls/902";
        forge.stubFor(get(urlPathEqualTo(laterPath)).willReturn(okJson("""
                {"number":902,"html_url":"%s","state":"closed","merged":false}
                """.formatted(LATER_URL))));
        forge.resetRequests();
        if (origin == WorkTicketClosure.Origin.SCAN) scanClosedTicket(store.load(id));
        else assertTrue(externalClose(id));
        assertFalse(externalClose(id));
        assertEquals(revision + 1, store.history(id).size());
        assertEquals(1, pullReads());
        assertEquals(1, forge.findAll(getRequestedFor(urlPathEqualTo(laterPath))).size());
        WorkItemEvent done = store.load(id);
        assertEquals("completed", done.workflowStatus());
        assertEquals(WorkExternalClosure.TICKET_CLOSED, done.milestone());
        assertEquals(List.of(new ClosureDelivery(901, "https://forge.example.test/TEST-pull/901", earlier == ProposalState.MERGED),
                new ClosureDelivery(902, LATER_URL, false)), done.closureDeliveries());
        var detail = io.restassured.RestAssured.given().get("/api/work-items/" + id)
                .then().statusCode(200).extract().jsonPath();
        assertNull(detail.get("progress.execution"));
        assertEquals(902, detail.getInt("pullRequest.number"));
        assertEquals(List.of(901, 902), detail.getList("closureDeliveries.number"));
        assertEquals(List.of("https://forge.example.test/TEST-pull/901", LATER_URL),
                detail.getList("closureDeliveries.url"));
        assertEquals(List.of(earlier == ProposalState.MERGED, false), detail.getList("closureDeliveries.merged"));
        assertEquals(1, pullReads());
        assertEquals(1, forge.findAll(getRequestedFor(urlPathEqualTo(laterPath))).size());
        assertEquals(0, landings(id));
        assertEquals(0, merges());
    }

    @Test void legacyCompletionDoesNotInferOutcomesFromDeliveryHistory() throws Exception {
        String id = clearedHistory();
        WorkItemEvent stopped = store.load(id);
        append(id, WorkItemLifecycle.state(stopped, "completed", WorkExternalClosure.EXTERNAL_CLOSURE,
                WorkExternalClosure.TICKET_CLOSED, null, stopped.progress().reserve(false)));
        forge.resetRequests();
        var detail = resource.get(id);
        assertEquals(902, detail.pullRequest().number());
        assertTrue(detail.closureDeliveries().isEmpty());
        assertTrue(forge.getAllServeEvents().isEmpty());
    }

    @Test void conflictingHistoricalUrlsCannotConfirmTheDelivery() throws Exception {
        String id = atLandGate();
        WorkItemEvent item = store.load(id);
        WorkExecution conflicting = item.progress().execution().delivered(
                new PullRequestRef(901, "https://forge.example.test/other/901"));
        append(id, WorkItemLifecycle.state(item, "stopped", "gate_expired", "WORK_ITEM_REFUSED",
                null, item.progress().withExecution(conflicting)));
        proposal(ProposalState.MERGED);
        forge.resetRequests();
        assertFalse(externalClose(id));
        assertEquals(0, pullReads());
        assertEquals("stopped", store.load(id).workflowStatus());
    }
}
