package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.port.PullRequestLander.Size;
import dev.codespire.orchestrator.work.WorkPullRequestStates.Checks;
import dev.codespire.orchestrator.work.WorkPullRequestStates.Read;
import dev.codespire.orchestrator.work.WorkPullRequestStates.State;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The periodic read of a delivered pull request is kept for the item page (V198). GitHub is the fixture's WireMock. */
@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkPullRequestStatesIT extends WorkLandFixture {
    private static final Duration QUIET = Duration.ofMillis(700);
    private static final long NUMBER = 901;
    @Inject WorkPullRequestWatch watch;
    @Inject WorkPullRequestStates states;

    private void pullRequest(boolean draft) throws Exception {
        pullRequest(draft, "TEST-title");
    }

    private void pullRequest(boolean draft, String title) throws Exception {
        ObjectNode pull = (ObjectNode) mapper.readTree(pullJson("open", false, HEAD, "clean", null));
        pull.put("draft", draft).put("title", title).put("additions", 12).put("deletions", 3).put("changed_files", 4).put("commits", 2)
                .put("created_at", "1970-01-01T00:00:00Z");
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pull.toString())));
        checks(HEAD, "success");
    }

    private State shown(String id) {
        return resource.get(id).pullRequestState();
    }

    private static LandState open(Boolean mergeable, String mergeableState) {
        return new LandState("open", false, null, null, HEAD, "TEST-head", "main", BASE, mergeable, mergeableState,
                new CheckSummary(PullRequestLander.Checks.PENDING, 3, 5, List.of(), 1), null);
    }

    @Test
    void thePageShowsWhatThePeriodicReadSaw() throws Exception {
        String id = atLandGate();
        assertNull(shown(id), "nothing is said before the first read");
        pullRequest(false);
        watch.check();
        State seen = shown(id);
        assertEquals(new State(NUMBER, "open", false, false, HEAD, "TEST-head", "main", false, new Checks("PASSED", 1, 1, 0, 0),
                new Size(12, 3, 4, 2, Instant.EPOCH), seen.readAt(), "TEST-title", null), seen);
        WorkItemListParams params = new WorkItemListParams();
        params.repo = repository.toString();
        List<WorkItemResource.View> listed = resource.list(params).items().stream().filter(item -> id.equals(item.id())).toList();
        assertEquals(1, listed.size());
        assertNull(listed.getFirst().pullRequestState(), "the list makes no extra read");
    }

    @Test
    void aDraftThatBecameReadyIsStoredAndToldOnce() throws Exception {
        String id = atLandGate();
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);
            pullRequest(true);
            watch.check();
            assertEquals(List.of(id), tap.drain(QUIET), "the first read");
            assertEquals(true, shown(id).draft());
            pullRequest(false);
            watch.check();
            assertEquals(List.of(id), tap.drain(QUIET), "the change");
            Instant before = shown(id).readAt();
            assertEquals(false, shown(id).draft());
            watch.check();
            assertEquals(List.of(), tap.drain(QUIET), "a new read time is no change");
            assertTrue(shown(id).readAt().isAfter(before), "and the page can still say when it was read");
        }
    }

    @Test
    void aNewTitleIsStoredAndTold() throws Exception {
        String id = atLandGate();
        try (NoticeTap tap = NoticeTap.listen()) {
            pullRequest(false);
            watch.check();
            tap.drain(QUIET);
            pullRequest(false, "TEST-renamed");
            watch.check();
            assertEquals(List.of(id), tap.drain(QUIET));
            assertEquals("TEST-renamed", shown(id).title());
        }
    }

    @Test
    void anOlderReadNeverReplacesANewerOne() throws Exception {
        String id = atLandGate();
        Instant newer = states.now();
        states.record(id, new Read(NUMBER, open(true, "clean"), newer));
        states.record(id, new Read(NUMBER, open(false, "dirty"), newer.minusSeconds(1)));
        assertEquals(false, shown(id).conflict());
        assertEquals(newer, shown(id).readAt());
    }

    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {"false,dirty,true", "null,dirty,true", "true,blocked,false", "null,unknown,null", "false,blocked,null"})
    void onlyAKnownConflictIsOne(Boolean mergeable, String mergeableState, Boolean expected) throws Exception {
        String id = atLandGate();
        states.record(id, new Read(NUMBER, open(mergeable, mergeableState), states.now()));
        State seen = shown(id);
        assertEquals(expected, seen.conflict());
        assertNull(seen.draft());
        assertNull(seen.size());
        assertEquals(new Checks("PENDING", 3, 5, 0, 1), seen.checks());
    }

    /** One read returns 100 statuses. The lander marks a longer list with a failed entry that is no check. */
    @Test
    void checksThatWereNotAllReadAreNoFailedCheck() throws Exception {
        String id = atLandGate();
        pullRequest(false);
        com.fasterxml.jackson.databind.node.ArrayNode green = mapper.createArrayNode();
        for (int i = 0; i < 100; i++) green.addObject().put("state", "success").put("context", "TEST-" + i);
        ObjectNode statuses = mapper.createObjectNode().put("state", "success").put("total_count", 101);
        statuses.set("statuses", green);
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/commits/" + HEAD + "/status")).willReturn(okJson(statuses.toString())));
        watch.check();
        assertEquals("INCOMPLETE", shown(id).checks().state());
        assertEquals(0, shown(id).checks().failed());
    }

    /** The table takes no state it does not know, so this read is not kept; the merge it reports still lands the item. */
    @Test
    void aFailedStoreDoesNotStopTheWatch() throws Exception {
        String id = atLandGate();
        branchAt(HEAD, 204);
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pullJson("TEST-odd", true, HEAD, "unknown", "900123"))));
        checks(HEAD, null);
        watch.check();
        landed(id);
        assertNull(shown(id));
    }

    @Test
    void aClockThatFailsDoesNotStopTheWatch() throws Exception {
        String id = atLandGate();
        branchAt(HEAD, 204);
        mergedBy("900123");
        QuarkusMock.installMockForType(new WorkPullRequestStates() {
            @Override
            Instant now() {
                return null;
            }
        }, WorkPullRequestStates.class);
        watch.check();
        landed(id);
        assertNull(shown(id));
    }

    @Test
    void aMergeByHandIsShownAsMerged() throws Exception {
        String id = atLandGate();
        branchAt(HEAD, 204);
        mergedBy("900123");
        watch.check();
        landed(id);
        assertNotNull(shown(id));
        assertTrue(shown(id).merged());
        assertFalse(shown(id).checks().total() > 0);
    }
}
