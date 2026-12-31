package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkItemEvent.ClosureDelivery;
import dev.codespire.contract.work.WorkItemLifecycle;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user="TEST-land-admin", roles="spire-admin")
class WorkProposalBatchIT extends WorkLandFixture {
    private enum History { ALL_UNMERGED, MIXED }
    private record Batch(int start, int end, String firstState) {}

    @Test void retryRechecksEarlierPullsAfterASecondBatchRateLimit() throws Exception {
        retryAfterRateLimit(History.ALL_UNMERGED);
    }

    @Test void mixedRetrySavesMergedIdentitiesFromBothBatches() throws Exception {
        retryAfterRateLimit(History.MIXED);
    }

    private void retryAfterRateLimit(History history) throws Exception {
        String id = delivered(61);
        assertEquals(200, landTransitions.closedByHuman(id, "TEST-close", 901).status());
        int size = WorkScanWaits.scanShare(sources.get(source).orElseThrow().type()) + 1;
        deferLargeHistory(id, size);
        pauseOnSecondBatch(id, history);
        refuseReopenedPull(id, size, history);
        confirmEntireHistory(id, size, history);
    }

    private void deferLargeHistory(String id, int size) throws Exception {
        var stopped = store.load(id);
        String issues = "/repos/" + scope + "/issues";
        var closed = ticket().put("id", 50061).put("number", 61)
                .put("html_url", stopped.issue().link().toString()).put("state", "closed");
        forge.stubFor(get(urlEqualTo(issues + "/61")).willReturn(okJson(closed.toString())));
        forge.stubFor(get(urlPathEqualTo(issues)).willReturn(okJson("[]")));
        for (int number = 902; number < 901 + size; number++) {
            String url = "https://forge.example.test/TEST-pull/" + number;
            var execution = stopped.progress().execution().delivered(new PullRequestRef(number, url));
            append(id, WorkItemLifecycle.state(stopped, "stopped", stopped.reason(), "TEST_HISTORY", null,
                    stopped.progress().withExecution(execution)));
        }
        String later = admit("autonomous-land", 62);
        var next = store.load(later);
        append(later, WorkItemLifecycle.state(next, "stopped", "gate_expired", "WORK_ITEM_REFUSED", null,
                next.progress().reserve(false)));
        var other = closed.deepCopy().put("id", 50062).put("number", 62)
                .put("html_url", next.issue().link().toString());
        forge.stubFor(get(urlEqualTo(issues + "/62")).willReturn(okJson(other.toString())));
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals(0, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
        assertEquals(1, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", id));
        assertEquals("completed", store.load(later).workflowStatus());
        assertEquals(0, proposals());
    }

    private void pauseOnSecondBatch(String id, History history) throws Exception {
        // Keep 901 reopenable even when another proposal in the first batch was merged.
        batch(new Batch(901, 951, "CLOSED"), history);
        forge.stubFor(post(urlPathEqualTo("/graphql")).withRequestBody(containing("p951:"))
                .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "120")));
        nextWindow();
        assertFalse(scanner.scan(source));
        assertEquals(2, proposals());
        assertEquals(WorkRateWait.REASON, sources.get(source).orElseThrow().health());
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND failures=0", source));
    }

    private void refuseReopenedPull(String id, int size, History history) throws Exception {
        // No item event accompanies the reopen. A saved prefix would now authorize completion.
        batch(new Batch(901, 951, "OPEN"), history);
        batch(new Batch(951, 901 + size, "CLOSED"), history);
        nextWindow();
        assertTrue(scanner.scan(source));
        assertEquals(3, proposals());
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals(1, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", id));
    }

    private void confirmEntireHistory(String id, int size, History history) throws Exception {
        batch(new Batch(901, 951, "CLOSED"), history);
        nextWindow();
        assertTrue(scanner.scan(source));
        assertEquals(5, proposals());
        var done = store.load(id);
        assertEquals("completed", done.workflowStatus());
        assertEquals(size, done.closureDeliveries().size());
        for (int i = 0; i < size; i++) {
            int number = 901 + i;
            boolean merged = history == History.MIXED && (number == 902 || number == 952);
            assertEquals(new ClosureDelivery(number, "https://forge.example.test/TEST-pull/" + number, merged),
                    done.closureDeliveries().get(i));
        }
        assertEquals(0, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", id));
    }

    private void nextWindow() throws Exception {
        execute("UPDATE work_source SET scan_spent_since=now()-interval '6 minutes',scan_resume_at=NULL WHERE id=?", source);
    }

    private void batch(Batch range, History history) {
        var response = mapper.createObjectNode();
        var repository = response.putObject("data").putObject("repository");
        var request = post(urlPathEqualTo("/graphql"));
        for (int number = range.start(); number < range.end(); number++) {
            request.withRequestBody(containing("p" + number + ":pullRequest(number:" + number + ")"));
            boolean merged = history == History.MIXED && number == range.start() + 1;
            String state = number == range.start() ? range.firstState() : "CLOSED";
            repository.putObject("p" + number).put("number", number)
                    .put("url", "https://forge.example.test/TEST-pull/" + number)
                    .put("state", merged ? "MERGED" : state).put("merged", merged);
        }
        forge.stubFor(request.willReturn(okJson(response.toString())));
    }

    private int proposals() {
        return forge.findAll(postRequestedFor(urlPathEqualTo("/graphql"))).size();
    }
}
