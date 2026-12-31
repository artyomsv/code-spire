package dev.codespire.orchestrator.work;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemEvent.ClosureDelivery;
import dev.codespire.contract.work.WorkItemLifecycle;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user="TEST-land-admin", roles="spire-admin")
class WorkClosureRetryIT extends WorkLandFixture {
    private static final String EARLIER = "https://forge.example.test/TEST-pull/900";
    private static final String CURRENT = "https://forge.example.test/TEST-pull/901";

    private enum History { CONSISTENT, CONFLICTING_URL }
    private enum Outcome { OPEN, CLOSED, MERGED }

    private record Pending(WorkItemEvent item, List<EventEnvelope> history) {}

    private Pending waitingAtLand(History history) throws Exception {
        String id = delivered(61);
        var current = store.load(id);
        // Restore the actual delivery before review so the land gate binds the current revision.
        var progress = current.progress();
        var earlier = progress.execution().delivered(new PullRequestRef(900, EARLIER));
        append(id, WorkItemLifecycle.state(current, "active", current.reason(), "TEST_HISTORY", null,
                progress.withExecution(earlier)));
        if (history == History.CONFLICTING_URL) {
            var conflict = earlier.delivered(new PullRequestRef(900, "https://forge.example.test/other/900"));
            append(id, WorkItemLifecycle.state(current, "active", current.reason(), "TEST_HISTORY", null,
                    progress.withExecution(conflict)));
        }
        append(id, WorkItemLifecycle.state(current, "active", current.reason(), "TEST_HISTORY", null, progress));
        reviewResult(id);
        observer.advance(id);
        var waiting = store.load(id);
        assertEquals("land", waiting.phase());
        assertEquals("waiting_approval", waiting.workflowStatus());
        assertEquals("OPEN", waiting.gate().state());
        assertTrue(waiting.progress().reserved());
        forge.resetRequests();
        return new Pending(waiting, store.history(id));
    }

    private void stillPending(Pending pending) throws Exception {
        var item = pending.item();
        String id = item.workItemId();
        assertEquals(pending.history(), store.history(id));
        var unchanged = store.load(id);
        assertEquals(item, unchanged);
        assertTrue(unchanged.closureDeliveries().isEmpty());
        assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND slot_reserved AND revision=?",
                id, pending.history().size()));
        assertEquals(item.gate(), transitions.gateFromHistory(id, item.gate().id()));
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE id=? AND version=? AND state='OPEN'",
                item.gate().id(), item.gate().version()));
        assertEquals(1, count("SELECT count(*) FROM work_closure_recheck WHERE source_id=? AND work_item_id=? AND generation=?",
                source, id, item.generation()));
    }

    private String earlierPath() { return "/repos/" + scope + "/pulls/900"; }

    private ResponseDefinitionBuilder proposal(int number, String url, Outcome outcome) {
        return okJson(mapper.createObjectNode().put("number", number).put("html_url", url)
                .put("state", outcome == Outcome.OPEN ? "open" : "closed")
                .put("merged", outcome == Outcome.MERGED).toString());
    }

    enum Refusal { OPEN, MISSING, FAILED, WRONG_NUMBER, WRONG_URL }

    @ParameterizedTest
    @EnumSource(Refusal.class)
    void mergedDeliveryCannotCoverAnUnconfirmedDelivery(Refusal refusal) throws Exception {
        var pending = waitingAtLand(History.CONSISTENT);
        forge.stubFor(get(urlPathEqualTo(earlierPath())).willReturn(proposal(900, EARLIER, Outcome.MERGED)));
        ResponseDefinitionBuilder response = switch (refusal) {
            case OPEN -> proposal(901, CURRENT, Outcome.OPEN);
            case MISSING -> aResponse().withStatus(404);
            case FAILED -> aResponse().withStatus(503);
            case WRONG_NUMBER -> proposal(902, CURRENT, Outcome.MERGED);
            case WRONG_URL -> proposal(901, "https://forge.example.test/other/901", Outcome.MERGED);
        };
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(response));
        assertFalse(externalClose(pending.item().workItemId()));
        assertReads(0, 1, 1);
        stillPending(pending);
    }

    @Test void conflictingHistoricalUrlsBlockClosureBeforeProposalReads() throws Exception {
        var pending = waitingAtLand(History.CONFLICTING_URL);
        forge.stubFor(get(urlPathEqualTo(earlierPath())).willReturn(proposal(900, EARLIER, Outcome.MERGED)));
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(proposal(901, CURRENT, Outcome.CLOSED)));
        assertFalse(externalClose(pending.item().workItemId()));
        assertReads(0, 0, 0);
        stillPending(pending);
    }

    private String issuePath() { return "/repos/" + scope + "/issues/61"; }

    private void assertReads(int tickets, int earlier, int current) {
        assertEquals(tickets, forge.findAll(getRequestedFor(urlEqualTo(issuePath()))).size());
        assertEquals(earlier, forge.findAll(getRequestedFor(urlPathEqualTo(earlierPath()))).size());
        assertEquals(current, pullReads());
        forge.resetRequests();
    }

    @Test void incrementalRetriesNeedOneFreshTicketAndAllDeliveriesTogether() throws Exception {
        var pending = waitingAtLand(History.CONSISTENT);
        refuseFailedReads(pending);
        confirmAfterReopen(pending);
    }

    private void refuseFailedReads(Pending pending) throws Exception {
        var item = pending.item();
        var closed = ticket().put("id", 50061).put("number", 61)
                .put("html_url", item.issue().link().toString()).put("state", "closed");
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/issues")).willReturn(okJson("[]")));
        forge.stubFor(get(urlEqualTo(issuePath())).willReturn(okJson(closed.toString())));
        forge.stubFor(get(urlPathEqualTo(earlierPath())).willReturn(proposal(900, EARLIER, Outcome.CLOSED)));
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(aResponse().withStatus(503)));
        assertTrue(scanner.scan(source));
        assertReads(1, 1, 1);
        stillPending(pending);

        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(proposal(901, CURRENT, Outcome.MERGED)));
        forge.stubFor(get(urlEqualTo(issuePath())).willReturn(aResponse().withStatus(503)));
        assertFalse(scanner.scan(source));
        assertReads(1, 0, 0);
        stillPending(pending);

        var other = closed.deepCopy().put("id", 50062);
        forge.stubFor(get(urlEqualTo(issuePath())).willReturn(okJson(other.toString())));
        assertFalse(scanner.scan(source));
        assertReads(1, 0, 0);
        stillPending(pending);

        refuseReopenedPull(pending, closed.toString());
    }

    private void refuseReopenedPull(Pending pending, String closedTicket) throws Exception {
        // The unavailable pull has merged, but the earlier pull reopened without an item event.
        forge.stubFor(get(urlEqualTo(issuePath())).willReturn(okJson(closedTicket)));
        forge.stubFor(get(urlPathEqualTo(earlierPath())).willReturn(proposal(900, EARLIER, Outcome.OPEN)));
        assertTrue(scanner.scan(source));
        assertReads(1, 1, 0);
        stillPending(pending);
    }

    private void confirmAfterReopen(Pending pending) throws Exception {
        var item = pending.item();
        String id = item.workItemId();
        forge.stubFor(get(urlPathEqualTo(earlierPath())).willReturn(proposal(900, EARLIER, Outcome.CLOSED)));
        assertTrue(scanner.scan(source));
        assertEquals(1, forge.findAll(getRequestedFor(urlPathEqualTo("/repos/" + scope + "/issues"))
                .withQueryParam("since", matching(".+"))).size());
        assertReads(1, 1, 1);
        var history = store.history(id);
        assertEquals(pending.history().size() + 1, history.size());
        assertEquals(pending.history(), history.subList(0, pending.history().size()));
        var done = store.load(id);
        assertEquals("TICKET_CLOSED_EXTERNALLY", done.milestone());
        assertEquals(List.of(new ClosureDelivery(900, EARLIER, false), new ClosureDelivery(901, CURRENT, true)),
                done.closureDeliveries());
        assertEquals("SUPERSEDED", transitions.gateFromHistory(id, item.gate().id()).state());
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='SUPERSEDED'", item.gate().id()));
        assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND NOT slot_reserved", id));
        assertEquals(0, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", id));
    }
}
