package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.*;

import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkLimitRaise;
import dev.codespire.contract.work.WorkProgress;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Raise limits on an item that land handed over because it had no build left for a land fix (artyomsv/code-spire#755). */
@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkLimitRaiseLandIT extends WorkLandFixture {
    private static final WorkLimitRaise.Numbers TEN_RUNS = new WorkLimitRaise.Numbers(3600, 10, 20, 7200, 2_000_000, 40);

    /** An approved land whose checks failed when all five runs were used. */
    private String handedAtTheRunLimit() throws Exception {
        String id = approved();
        WorkItemEvent item = store.load(id);
        WorkProgress p = item.progress();
        append(id, WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), "TEST_RUNS_USED", item.gate(),
                new WorkProgress(p.attemptId(), p.attemptPhase(), p.attemptState(), p.reserved(), p.startedAt(),
                        item.policy().limits().maxRunsPerItem(), p.steps(), p.wallSeconds(), p.costMillicents(), p.calls(),
                        p.usageUnknown(), p.execution())));
        openAt(HEAD, "unstable", "failure");
        land.drain();
        handedOver(id);
        return id;
    }

    private void handedOver(String id) {
        WorkItemEvent item = store.load(id);
        assertEquals("land", item.phase());
        assertEquals("awaiting_input", item.workflowStatus());
        assertEquals("land_item_limit_reached", item.reason());
    }

    private List<WorkItemResource.Milestone> milestones(String id, String type) {
        return WorkItemMilestones.of(store.history(id)).stream().filter(entry -> type.equals(entry.type())).toList();
    }

    @Test void landOpensANewDecision() throws Exception {
        String id = handedAtTheRunLimit();
        assertEquals("maxRunsPerItem", resource.get(id).limitStop().limit());

        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.moreBuilds(5, TEN_RUNS)).statusCode(200);

        WorkItemEvent item = store.load(id);
        assertEquals("land", item.phase());
        assertEquals("waiting_approval", item.workflowStatus(), item.reason());
        assertEquals("OPEN", item.gate().state());
        assertEquals(HEAD, item.gate().artifact());
        assertEquals(10, item.policy().limits().maxRunsPerItem());
        assertEquals(1, milestones(id, "LAND_RETRY_REQUESTED").size());
        assertEquals(1, heldCommands.size(), "a person decides before anything is built");
        assertNull(resource.get(id).limitStop());
    }

    @Test void eachLandEventNamesItsOwnOperator() throws Exception {
        String id = handedAtTheRunLimit();
        assertEquals(200, control.retryLand(new WorkItemControl.LandRequest(id, store.history(id).size(), "TEST-operator-a", "TEST-note-a")).status());
        approve(id);
        land.drain();
        handedOver(id);

        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.moreBuilds(5, TEN_RUNS)).statusCode(200);

        List<WorkItemResource.Milestone> retries = milestones(id, "LAND_RETRY_REQUESTED");
        assertEquals(List.of("TEST-operator-a", "TEST-land-admin"), retries.stream().map(WorkItemResource.Milestone::operator).toList());
        assertEquals(List.of("TEST-note-a", LimitRaiseCalls.NOTE), retries.stream().map(WorkItemResource.Milestone::note).toList());
        WorkItemResource.Milestone raise = milestones(id, "LIMITS_RAISED").getFirst();
        assertEquals("TEST-land-admin", raise.operator());
        assertEquals(LimitRaiseCalls.NOTE, raise.note());
    }

    @Test void aMovedHeadRecordsNothing() throws Exception {
        String id = handedAtTheRunLimit();
        openAt(MOVED, "clean", null);
        int before = store.history(id).size();

        LimitRaiseCalls.post(id, before, LimitRaiseCalls.Raise.moreBuilds(5, TEN_RUNS)).statusCode(409)
                .body("reason", equalTo("land_head_moved"));

        assertEquals(before, store.history(id).size());
        handedOver(id);
    }

    /** A person closed or merged it after the hand-over; a new land decision would have nothing to land. */
    @Test void aPullRequestThatIsNotOpenRecordsNothing() throws Exception {
        String id = handedAtTheRunLimit();
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pullJson("closed", false, HEAD, "unknown", null))));
        refusedAtLand(id);
        mergedBy(FACTORY_ID);
        refusedAtLand(id);
    }

    private void refusedAtLand(String id) {
        int before = store.history(id).size();
        LimitRaiseCalls.post(id, before, LimitRaiseCalls.Raise.moreBuilds(5, TEN_RUNS)).statusCode(409)
                .body("reason", equalTo("retry_land_unavailable"));
        assertEquals(before, store.history(id).size());
        handedOver(id);
    }
}
