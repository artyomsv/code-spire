package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** An outage stops an item with work behind it, and the scan's next good read moves it on with no person (artyomsv/code-spire#638). */
@QuarkusTest
@TestSecurity(user = "TEST-prepared-admin", roles = "spire-admin")
class WorkScanRecoveryIT extends WorkPreparedFixture {
    private static final int NUMBER = 91;

    @Inject RunResultSaga saga;

    private String endpoint() { return "/repos/" + scope + "/issues/" + NUMBER; }

    /** An item whose build ended while its ticket could not be read. The ticket answers again, and no list names it. */
    private String stoppedAtVerify() throws Exception {
        String id = admit("autonomous", NUMBER);
        register(id);
        dispatcher.drain();
        RunCommand.ExecuteWorkRun command = heldCommands.getLast();
        var outage = forge.stubFor(get(urlEqualTo(endpoint())).willReturn(aResponse().withStatus(503)));
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), "b".repeat(40), List.of("TEST-file"), Map.of("INPUT", 7L), 9));
        forge.removeStub(outage);
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/issues")).willReturn(okJson("[]")));
        WorkItemEvent stopped = store.load(id);
        assertEquals("verify", stopped.phase());
        assertEquals("awaiting_input", stopped.workflowStatus());
        assertEquals("tracker_unavailable", stopped.reason());
        return id;
    }

    @Test
    void closedTicketCannotRestartVerification() throws Exception {
        String id = stoppedAtVerify();
        // An unsettled build blocks completion. The same read must never fall through to recovery.
        executeWith("UPDATE work_run_effect SET state='uncertain' WHERE work_item_id=?", id);
        var prior = store.load(id);
        var location = prior.issue();
        var closed = ticket().put("id", Long.parseLong(location.ref().issueId())).put("number", NUMBER)
                .put("html_url", location.link().toString()).put("state", "closed");
        forge.stubFor(get(urlEqualTo(endpoint())).willReturn(okJson(closed.toString())));
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals(prior, store.load(id));
        assertEquals(0, count("SELECT count(*) FROM work_verify_effect WHERE work_item_id=?", id));
        assertEquals(1, forge.findAll(getRequestedFor(urlEqualTo(endpoint()))).size());
        assertTrue(forge.findAll(getRequestedFor(urlPathEqualTo(endpoint() + "/timeline"))).isEmpty());
        assertEquals(0, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
    }

    @Test
    void anOpenReadCannotResumeANewerStop() throws Exception {
        String id = stoppedAtVerify();
        AtomicBoolean intervened = new AtomicBoolean();
        forge.addMockServiceRequestListener((request, response) -> {
            if (!request.getUrl().equals(endpoint()) || !intervened.compareAndSet(false, true)) return;
            selections.underLock(id, (c, history, item) -> {
                WorkItemEvent newer = WorkItemLifecycle.state(item, "awaiting_input",
                        "tracker_changed_during_read", "AUTHORITY_UNAVAILABLE", item.gate(), item.progress());
                store.appendDecision(c, history, newer, "TEST-concurrent-stop");
                return new WorkItemTransitions.Outcome(200, newer.reason(), newer);
            });
        });

        assertTrue(scanner.scan(source));
        assertEquals("tracker_changed_during_read", store.load(id).reason());
        assertEquals(0, count("SELECT count(*) FROM work_verify_effect WHERE work_item_id=?", id));

        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals("active", store.load(id).workflowStatus());
        assertEquals(2, forge.findAll(getRequestedFor(urlEqualTo(endpoint()))).size());
        assertEquals(1, forge.findAll(getRequestedFor(urlPathEqualTo(endpoint() + "/timeline"))).size());
    }

    @Test
    void aGoodReadGoesOnWithTheItem() throws Exception {
        String id = stoppedAtVerify();
        expectFullPass();
        forge.resetRequests();

        assertTrue(scanner.scan(source));

        forge.verify(2, getRequestedFor(urlEqualTo(endpoint())));
        forge.verify(1, getRequestedFor(urlPathEqualTo(endpoint() + "/timeline")));
        WorkItemEvent item = store.load(id);
        assertEquals("verify", item.phase());
        assertEquals("active", item.workflowStatus());
        assertEquals(1, count("SELECT count(*) FROM work_verify_effect WHERE work_item_id=? AND state='pending'", id));
        long decisions = store.history(id).size();
        assertTrue(scanner.scan(source));
        assertEquals(decisions, store.history(id).size(), "an item that goes on is left alone");
    }

    /** The texts that its approval binds are tickets too. Without them the read decides nothing. */
    @Test
    void anItemWhosePlanCannotBeReadWaitsForTheNextPass() throws Exception {
        String id = stoppedAtVerify();
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/72")).willReturn(aResponse().withStatus(503)));
        assertTrue(scanner.scan(source));
        assertEquals("tracker_unavailable", store.load(id).reason());

        stubArtifact(72, 57002, plan);
        assertTrue(scanner.scan(source));
        assertEquals("active", store.load(id).workflowStatus());
    }

    /** The limit is on the account, so it ends the scan for every ticket and not only for the item that met it. */
    @Test
    void aLimitOnItsPlanPausesTheScanUntilTheReset() throws Exception {
        String id = stoppedAtVerify();
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/72")).willReturn(aResponse().withStatus(429).withHeader("Retry-After", "1200")));

        assertFalse(scanner.scan(source));

        assertEquals("tracker_unavailable", store.load(id).reason());
        assertEquals("tracker_rate_limited", sources.get(source).orElseThrow().health());
        assertEquals(1, count("SELECT count(*) FROM work_source WHERE id=? AND scan_requested"
                + " AND scan_resume_at BETWEEN now()+interval '19 minutes' AND now()+interval '21 minutes'", source));
        forge.resetRequests();
        assertFalse(scanner.scan(source));
        assertEquals(0, forge.getAllServeEvents().size(), "nothing is sent before the reset");

        stubArtifact(72, 57002, plan);
        execute("UPDATE work_source SET scan_resume_at=NULL WHERE id=?", source);
        assertTrue(scanner.scan(source));
        assertEquals("active", store.load(id).workflowStatus());
    }

    /** Another read of a history that is too long gives the same answer, so the item names that and is not read again. */
    @Test
    void anItemWhoseHistoryIsTooLongSaysSoOnce() throws Exception {
        String id = stoppedAtVerify();
        String timeline = endpoint() + "/timeline?per_page=100&page=";
        for (int page = 1; page <= 20; page++)
            forge.stubFor(get(urlEqualTo(timeline + page)).willReturn(okJson("[]")
                    .withHeader("Link", "<" + forge.baseUrl() + timeline + (page + 1) + ">; rel=\"next\"")));

        assertTrue(scanner.scan(source));

        assertEquals("label_audit_too_long", store.load(id).reason());
        assertEquals("healthy", sources.get(source).orElseThrow().health());
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals(1, forge.findAll(getRequestedFor(urlEqualTo(endpoint()))).size(), "only its title is checked");
        assertEquals(0, forge.findAll(getRequestedFor(urlPathEqualTo(endpoint() + "/timeline"))).size());
    }
}
