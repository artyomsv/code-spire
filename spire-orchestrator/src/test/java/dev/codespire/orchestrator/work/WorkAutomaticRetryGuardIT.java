package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** What keeps an automatic try from starting, and what moves between its first look and its locks (artyomsv/code-spire#754). */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkAutomaticRetryGuardIT extends WorkAutomaticRetryFixture {
    private static final long WAIT_SECONDS = 30;

    /** Runs {@code between} after the try was found and before it takes a lock: the last thing it asks there is the model. */
    private static void beforeTheLocks(Runnable between) {
        QuarkusMock.installMockForType(new WorkReviewFixModel() {
            @Override boolean sameModel(WorkItemEvent item) {
                between.run();
                return false;
            }
        }, WorkReviewFixModel.class);
    }

    private static void await(CyclicBarrier both) {
        try {
            both.await(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException | BrokenBarrierException | TimeoutException failure) {
            throw new IllegalStateException("the other watch did not find the try", failure);
        }
    }

    @Test void twoWatchesStartOneRepair() throws Exception {
        String id = checksLeft();
        conflictsNow(TIP);
        CyclicBarrier both = new CyclicBarrier(2);
        beforeTheLocks(() -> await(both));
        try (ExecutorService watches = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> one = watches.submit(watch::check);
            Future<?> two = watches.submit(watch::check);
            one.get(WAIT_SECONDS, TimeUnit.SECONDS);
            two.get(WAIT_SECONDS, TimeUnit.SECONDS);
        }
        assertFalse(both.isBroken(), "both found the try");
        repairOf(id, TIP);
        assertEquals(3, runCount(id));
    }

    @Test void aRerunAdmittedMeanwhileWritesNothing() throws Exception {
        String id = checksLeft();
        conflictsNow(TIP);
        beforeTheLocks(() -> {
            int next = events.load(review).size();
            events.append(review, next, List.of(EventEnvelope.domain(review, next, review, null, new DomainEvent.ReviewRequested(HEAD, "TEST"))));
        });
        int revision = store.history(id).size();
        watch.check();
        assertEquals(revision, store.history(id).size(), "its header is not projected yet, and it may find something else");
    }

    @Test void aPersonsPushAndAPersonsDraftAreLeftAlone() throws Exception {
        String id = checksLeft();
        conflictsNow(TIP);
        openAt(MOVED, "dirty", null);
        theWatchStartsNothing(id);

        checks(HEAD, null);
        ObjectNode draft = (ObjectNode) mapper.readTree(pullJson("open", false, HEAD, "dirty", null));
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(draft.put("draft", true).toString())));
        theWatchStartsNothing(id);
        forge.verify(0, postRequestedFor(urlEqualTo("/graphql")).withRequestBody(containing("markPullRequestReadyForReview")));

        // The same pull request, ready: what kept it was the draft.
        conflictsNow(TIP);
        watch.check();
        repairOf(id, TIP);
    }

    /** The tracker is asked between the watch's read and the locks, and no lock sees a change on the forge. */
    @Test void aDraftMadeMeanwhileStartsNothing() throws Exception {
        String id = checksLeft();
        conflictsNow(TIP);
        String draft = ((ObjectNode) mapper.readTree(pullJson("open", false, HEAD, "dirty", null))).put("draft", true).toString();
        beforeTheLocks(() -> forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(draft))));
        int revision = store.history(id).size();
        watch.check();
        assertEquals(revision, store.history(id).size());
    }

    /** The hand-off for a limit is written after requests to the forge too, and it ends what the item waited for. */
    @Test void aDraftMadeMeanwhileNamesNoLimit() throws Exception {
        String id = conflictLeft();
        costUsedUp(id);
        conflictsNow(MOVED_TIP);
        baseMoved(TIP, MOVED_TIP, SHARED_FILE);
        String ready = pullJson("open", false, HEAD, "dirty", null);
        String draft = ((ObjectNode) mapper.readTree(ready)).put("draft", true).toString();
        forge.stubFor(get(urlPathEqualTo(pulls())).inScenario("TEST-draft").whenScenarioStateIs(Scenario.STARTED).willSetStateTo("TEST-drafted")
                .willReturn(okJson(ready)));
        forge.stubFor(get(urlPathEqualTo(pulls())).inScenario("TEST-draft").whenScenarioStateIs("TEST-drafted").willReturn(okJson(draft)));
        theWatchStartsNothing(id);
        assertEquals("review_fix_conflict_left", store.load(id).reason());
    }

    /** The repair is refused after its mark is written, and the one try must not be spent on it. */
    @Test void aBuildThatThePolicyTurnedOffLeavesNoMark() throws Exception {
        String id = checksLeft();
        conflictsNow(TIP);
        LimitRaiseCalls.MappedLabel label = new LimitRaiseCalls.MappedLabel(policies, repository, "TEST-autonomous-land");
        WorkPolicyLimits limits = new WorkPolicyLimits(3600, 4, 20, 7200, 2_000_000, 40, Set.of("TEST-sensitive/**"));
        label.limitedTo(limits, Map.entry(WorkPolicy.Phase.BUILD, "off"));
        theWatchStartsNothing(id);
        assertEquals(List.of(), marks(id));

        label.limitedTo(limits, Map.entry(WorkPolicy.Phase.BUILD, "auto"));
        watch.check();
        repairOf(id, TIP);
    }

    @Test void aRunningManualFixIsWaitedFor() throws Exception {
        String id = checksLeft();
        String manual = queueManualFix();
        saga.on(new RunResult.RunStarted(manual, "TEST-unit"));
        conflictsNow(TIP);
        theWatchStartsNothing(id);
        runEnded(manual, "cancelled");
        watch.check();
        repairOf(id, TIP);
    }

    @Test void aRunningReviewIsWaitedFor() throws Exception {
        String id = checksLeft();
        conflictsNow(TIP);
        execute("UPDATE review_status SET status='reviewing' WHERE review_id=?", review);
        theWatchStartsNothing(id);
        execute("UPDATE review_status SET status='skipped' WHERE review_id=?", review);
        watch.check();
        repairOf(id, TIP);
    }

    enum Unstartable { TRACKER_FAILS, LABEL_GONE }

    @ParameterizedTest @EnumSource(Unstartable.class)
    void aTryThatCannotStartIsRememberedFor15Minutes(Unstartable cause) throws Exception {
        String id = checksLeft();
        conflictsNow(TIP);
        clockAt(Instant.now());
        switch (cause) {
            case TRACKER_FAILS -> forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/61")).willReturn(aResponse().withStatus(502)));
            case LABEL_GONE -> ticketLabels(61);
        }
        int before = ticketReads();
        int revision = store.history(id).size();
        watch.check();
        int asked = ticketReads();
        assertTrue(asked > before, "the ticket was asked");
        now.set(now.get().plus(WorkAutomaticRetryMemory.ASK_AGAIN_AFTER).minusSeconds(1));
        watch.check();
        assertEquals(asked, ticketReads());
        now.set(now.get().plusSeconds(1));
        watch.check();
        assertTrue(ticketReads() > asked, "asked again after 15 minutes");
        assertEquals(revision, store.history(id).size(), "no mark, or its one try would be spent");
    }

    @Test void theTryIsDecidedOnThePolicyOfNow() throws Exception {
        String id = checksLeft();
        conflictsNow(TIP);
        LimitRaiseCalls.MappedLabel label = new LimitRaiseCalls.MappedLabel(policies, repository, "TEST-autonomous-land");
        WorkPolicyLimits limits = new WorkPolicyLimits(3600, 4, 20, 7200, 2_000_000, 40, Set.of("TEST-sensitive/**"));
        label.limitedTo(limits, Map.entry(WorkPolicy.Phase.REVIEW, "approve"));
        theWatchStartsNothing(id);

        label.limitedTo(limits, Map.entry(WorkPolicy.Phase.REVIEW, "auto"));
        watch.check();
        repairOf(id, TIP);
        assertEquals(4, store.load(id).policy().limits().maxRunsPerItem());
        assertEquals(policies.get(repository).revision(), store.load(id).policyRevision());
    }

    enum NoLand { LAND_OFF, MERGE_STATE_UNKNOWN }

    @ParameterizedTest @EnumSource(NoLand.class)
    void landOffOrAnUnknownMergeStateStartsNothing(NoLand cause) throws Exception {
        String id = checksLeft(cause == NoLand.LAND_OFF ? "autonomous" : "autonomous-land");
        reviewedAt(id, HEAD);
        openAt(HEAD, cause == NoLand.LAND_OFF ? "clean" : "unknown", "success");
        theWatchStartsNothing(id);
        assertEquals(cause != NoLand.LAND_OFF, resource.get(id).automaticRetry().waitsFor().contains("review"), "the page promises what can happen");
    }
}
