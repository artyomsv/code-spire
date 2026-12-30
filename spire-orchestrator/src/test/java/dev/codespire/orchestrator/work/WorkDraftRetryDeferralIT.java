package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkDraftRetryDeferralIT extends WorkDraftRetryFixture {
    private String pendingWithUnavailableHead() throws Exception {
        String id = started("spec-approve", 164);
        saga.on(failure(dispatched().runId()));
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/main")).willReturn(aResponse().withStatus(502)));
        return id;
    }

    @Test
    void aMissedReadMovesOnlyTheDeadlineAndAStaleSweepCannotMoveItAgain() throws Exception {
        String id = pendingWithUnavailableHead();
        WorkItemEvent parked = store.load(id);
        time = time.plusSeconds(60);
        WorkDraftRetries.Due due = retries.due(100).stream().filter(row -> id.equals(row.id())).findFirst().orElseThrow();
        retries.start(due);
        retries.start(due);
        assertState(store.load(id), "spec", "awaiting_input", "draft_retry_pending");
        assertEquals(time.plusSeconds(30), shown(id, "spec").earliestStart());
        assertEquals(0, shown(id, "spec").used());
        assertEquals(1, count("SELECT count(*) FROM work_prepare_effect WHERE attempt_id=? AND deferrals=1"
                + " AND reason='branch_head_unconfirmed'", due.attempt()));
        stubHead();
        advance(29);
        assertEquals(parked.progress(), store.load(id).progress());
        advance(1);
        assertState(store.load(id), "spec", "active", "phase_started");
        assertEquals(1, shown(id, "spec").used());
        dispatched();
        assertEquals(2, draftRuns.size());
    }

    @Test
    void repeatedMissesBackOffThenLeaveTheItemForManualRecovery() throws Exception {
        String id = pendingWithUnavailableHead();
        advance(60);
        for (int delay : new int[]{30, 60, 120, 240}) {
            assertEquals(time.plusSeconds(delay), shown(id, "spec").earliestStart());
            advance(delay);
        }
        assertState(store.load(id), "spec", "awaiting_input", "draft_run_failed");
        assertNull(shown(id, "spec").earliestStart());
        assertEquals(1, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=? AND deferrals=5"
                + " AND retry_at IS NULL AND reason='branch_head_unconfirmed'", id));
        assertEquals(1, draftRuns.size());
    }

    @Test
    void aRateLimitMovesThePlanRetryToTheReset() throws Exception {
        String id = running("plan");
        saga.on(failure(dispatched().runId()));
        Instant reset = time.plusSeconds(600);
        QuarkusMock.installMockForType(new WorkPrepareReads() {
            @Override Reads read(WorkItemEvent item, WorkItemTransitions.Observation observed) {
                return Reads.deferred("tracker_unavailable", reset);
            }
        }, WorkPrepareReads.class);
        advance(60);
        assertEquals(reset, shown(id, "plan").earliestStart());
        assertEquals(1, count("SELECT count(*) FROM work_prepare_effect WHERE work_item_id=? AND deferrals=1"
                + " AND reason='tracker_rate_limited'", id));
    }
}
