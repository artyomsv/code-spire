package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.*;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkAutomaticRetry;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.work.WorkAutomaticRetryView.AutomaticRetry;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/** The item page says what the watch does (artyomsv/code-spire#754). */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkAutomaticRetryViewIT extends WorkAutomaticRetryFixture {
    /** An item that waits for a person, and what its page says. */
    enum Waiting {
        CHECKS_LEFT("waiting", "conflict", "review"),
        CONFLICT_LEFT("waiting", "base_files", "review"),
        FINDINGS_LEFT("waiting", "review"),
        BLOCKERS_AFTER_A_RECHECK("waiting", "conflict"),
        LAND_FIX_FAILED("waiting", "base_files", "land"),
        REPAIR_MADE("used", "review"),
        FIX_CANCELLED("person"),
        LAND_BLOCKED("person");

        private final String state;
        private final List<String> waitsFor;

        Waiting(String state, String... waitsFor) {
            this.state = state;
            this.waitsFor = List.of(waitsFor);
        }
    }

    /** What happens outside of the item, and which values of {@code waitsFor} wait for it. */
    enum Happens {
        CONFLICT_AT_THE_FIRST_BASE("conflict"),
        CONFLICT_AT_A_BASE_THAT_TOUCHES("conflict", "base_files"),
        REVIEW_PASSES("review"),
        LAND_CLEARS("land");

        private final Set<String> values;

        Happens(String... values) {
            this.values = Set.of(values);
        }
    }

    static Stream<Arguments> everyStateAndChange() {
        return Arrays.stream(Waiting.values()).flatMap(waiting -> Arrays.stream(Happens.values()).map(what -> Arguments.of(waiting, what)));
    }

    private String itemAt(Waiting waiting) throws Exception {
        return switch (waiting) {
            case CHECKS_LEFT -> checksLeft();
            case CONFLICT_LEFT -> conflictLeft();
            case FINDINGS_LEFT -> findingsLeft();
            case BLOCKERS_AFTER_A_RECHECK -> blockersAfterARecheck();
            case LAND_FIX_FAILED -> landFixFailed();
            case REPAIR_MADE -> repairMade();
            case FIX_CANCELLED -> fixCancelled();
            case LAND_BLOCKED -> landBlocked();
        };
    }

    private String findingsLeft() throws Exception {
        String id = delivered(61);
        leftTheFirstTarget(firstBatch(id));
        handedAtReview(id, "review_fix_findings_left", HEAD);
        return id;
    }

    private String fixCancelled() throws Exception {
        String id = delivered(61);
        saga.on(failure(firstBatch(id).runId(), "CANCELLED"));
        handedAtReview(id, "review_fix_run_failed", HEAD);
        return id;
    }

    private String blockersAfterARecheck() throws Exception {
        String id = fixCancelled();
        openAt(HEAD, "blocked", null);
        recheck(id);
        observer.advance(id);
        assertEquals("review_blockers_open", store.load(id).reason());
        return id;
    }

    private String repairMade() throws Exception {
        String id = checksLeft();
        conflictsNow(TIP);
        watch.check();
        saga.on(failure(repairOf(id, TIP).runId(), "AGENT_FAILED"));
        handedAtReview(id, "review_fix_conflict_run_failed", HEAD);
        return id;
    }

    private String landBlocked() throws Exception {
        String id = approved();
        openAt(HEAD, "blocked", null);
        land.drain();
        handedAtLand(id, "land_blocked");
        return id;
    }

    private void happens(String id, Happens what) {
        switch (what) {
            case CONFLICT_AT_THE_FIRST_BASE -> conflictsNow(TIP);
            case CONFLICT_AT_A_BASE_THAT_TOUCHES -> {
                conflictsNow(MOVED_TIP);
                baseMoved(TIP, MOVED_TIP, SHARED_FILE);
            }
            case REVIEW_PASSES -> {
                reviewedAt(id, HEAD);
                // At land this state is not clear, so the review alone is what changed.
                openAt(HEAD, "blocked", "success");
            }
            case LAND_CLEARS -> openAt(HEAD, "clean", "success");
        }
    }

    @ParameterizedTest @MethodSource("everyStateAndChange")
    void theViewSaysWhatTheRuleDoes(Waiting waiting, Happens what) throws Exception {
        String id = itemAt(waiting);
        AutomaticRetry shown = resource.get(id).automaticRetry();
        assertEquals(waiting.state, shown.state());
        assertEquals(waiting.waitsFor, shown.waitsFor());
        namesTheRepairOnlyWhenUsed(id, shown);

        happens(id, what);
        int marksBefore = marks(id).size();
        watch.check();
        boolean isAwaited = waiting.waitsFor.stream().anyMatch(what.values::contains);
        assertEquals(marksBefore + (isAwaited ? 1 : 0), marks(id).size(), store.load(id).reason());
        if (isAwaited && WorkAutomaticRetry.landGate(store.load(id))) {
            AutomaticRetry gate = resource.get(id).automaticRetry();
            assertEquals(waiting == Waiting.REPAIR_MADE ? "used" : "person", gate.state());
            assertTrue(gate.waitsFor().isEmpty(), "this head already had a repair");
        } else if (isAwaited) assertNull(resource.get(id).automaticRetry());
        else assertEquals(shown, resource.get(id).automaticRetry());
    }

    private void namesTheRepairOnlyWhenUsed(String id, AutomaticRetry shown) {
        if (!"used".equals(shown.state())) {
            assertNull(shown.change());
            assertNull(shown.at());
            return;
        }
        assertEquals("retry_new_conflict", shown.change());
        EventEnvelope mark = store.history(id).stream()
                .filter(event -> WorkAutomaticRetry.AUTOMATIC_RETRY.equals(((WorkItemEvent) event.payload()).milestone())).findFirst().orElseThrow();
        assertEquals(mark.occurredAt(), shown.at());
    }

    /** With no repair left the review can still pass, because that starts none. */
    @ParameterizedTest @CsvSource({"maxCostMillicents,limit", "maxRepairsPerItem,waiting"})
    void aUsedUpLimitIsNotCalledWaiting(String limit, String before) throws Exception {
        String id = "maxRepairsPerItem".equals(limit) ? checksLeftWithNoRepair() : checksLeft();
        if ("maxCostMillicents".equals(limit)) costUsedUp(id);
        AutomaticRetry shown = resource.get(id).automaticRetry();
        assertEquals(before, shown.state());
        assertEquals("waiting".equals(before) ? List.of("review") : List.of(), shown.waitsFor());

        conflictsNow(TIP);
        watch.check();
        handedAtReview(id, "review_fix_conflict_limit_reached", HEAD);
        assertEquals(new AutomaticRetry("limit", List.of(), null, null, false), resource.get(id).automaticRetry());
        WorkItemResource.LimitStop stop = resource.get(id).limitStop();
        assertNotNull(stop);
        executeWith("UPDATE event_log SET payload = decode('00', 'hex') WHERE stream_id = ? AND sequence = 0", id);
        assertEquals(stop, listed(id).limitStop(), "the row names the limit too, from the newest event alone");
    }

    @Test void theListCarriesNoRetry() throws Exception {
        String id = checksLeft();
        assertNotNull(resource.get(id).automaticRetry());
        assertNull(listed(id).automaticRetry());
    }

    private WorkItemResource.View listed(String id) {
        WorkItemListParams params = new WorkItemListParams();
        params.repo = repository.toString();
        return resource.list(params).items().stream().filter(item -> item.id().equals(id)).findFirst().orElseThrow();
    }

    @Test void whatIsAtWorkIsNamed() throws Exception {
        String id = checksLeft();
        assertFalse(resource.get(id).automaticRetry().busy());
        String manual = queueManualFix();
        saga.on(new RunResult.RunStarted(manual, "TEST-unit"));
        AutomaticRetry shown = resource.get(id).automaticRetry();
        assertTrue(shown.busy());
        assertEquals("waiting", shown.state());
        runEnded(manual, "cancelled");
        assertFalse(resource.get(id).automaticRetry().busy());
    }

    @Test void anItemThatWaitsForNobodyHasNoRetry() throws Exception {
        assertNull(resource.get(delivered(61)).automaticRetry());
    }
}
