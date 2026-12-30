package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkItemLifecycle;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user="TEST-land-admin", roles="spire-admin")
class WorkProposalBatchIT extends WorkLandFixture {
    @Test void oversizedHistoryLeavesTheScanAndFinishesInBoundedRetries() throws Exception {
        String id = delivered(61);
        assertEquals(200, landTransitions.closedByHuman(id, "TEST-close", 901).status());
        var stopped = store.load(id);
        var registered = sources.get(source).orElseThrow();
        int size = WorkScanWaits.scanShare(registered.type()) + 1;
        int limit = WorkProposalBatch.limit(registered);
        String issues = "/repos/" + scope + "/issues";
        var closed = ticket().put("id", 50061).put("number", 61)
                .put("html_url", stopped.issue().link().toString()).put("state", "closed");
        forge.stubFor(get(urlEqualTo(issues + "/61")).willReturn(okJson(closed.toString())));
        forge.stubFor(get(urlPathEqualTo(issues)).willReturn(okJson("[]")));
        for (int number = 901; number < 901 + size; number++) {
            String url = "https://forge.example.test/TEST-pull/" + number;
            forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/pulls/" + number)).willReturn(okJson("""
                    {"number":%d,"html_url":"%s","state":"closed","merged":false}
                    """.formatted(number, url))));
            if (number == 901) continue;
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
        for (int checked = 0; checked < size; checked += limit) {
            assertEquals("stopped", store.load(id).workflowStatus());
            execute("UPDATE work_source SET scan_spent_since=now()-interval '6 minutes',scan_resume_at=NULL WHERE id=?", source);
            assertTrue(scanner.scan(source));
            assertEquals(Math.min(size, checked + limit), proposals());
        }
        assertEquals("completed", store.load(id).workflowStatus());
        assertEquals(0, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", id));
    }

    private int proposals() {
        return forge.findAll(getRequestedFor(urlPathMatching(".*/pulls/[0-9]+"))).size();
    }
}
