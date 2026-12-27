package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Which rows of {@code work_delivery_effect} the item page reads as "waits for the build store", and that an open page is
 * told. {@link WorkBuildStoreIT} runs the whole wait; here the rows are changed by hand, one column at a time.
 */
@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = {"spire-viewer", "spire-admin"})
class WorkDeliveryWaitShownIT extends WorkBuildStoreCase {
    private static final Duration QUIET = Duration.ofMillis(500);

    private RunCommand.ExecuteWorkRun command;
    private UUID attempt;

    @BeforeEach
    void aDeliveryThatWaitsForTheStore() throws Exception {
        UUID store = select("a");
        command = dispatch(55);
        attempt = deliverable(command, store);
        delivery.advance(attempt);
        saga.on(new RunWorkStoreUnavailable(command.runId(), attempt, permits.getLast().permit().issuedAt()));
        assertEquals(1, effects(attempt, "state = 'pending' AND reason = 'build_store_unavailable'"));
        shownOnItem(command, "build_store_unavailable");
    }

    /**
     * Production writes no such row today: each end replaces the reason. The table allows it, and the page must not say
     * that an ended delivery waits. A proposed or delivered row needs a request, so each row gets one.
     */
    @ParameterizedTest
    @ValueSource(strings = {"pushed", "proposing", "delivered", "refused"})
    void aDeliveryThatNoLongerWaitsIsNotShownAsWaitingWhateverItsReason(String state) throws Exception {
        execute("UPDATE work_delivery_effect SET state = '" + state + "', request = decode('00', 'hex') WHERE attempt_id = ?", attempt);
        assertEquals(1, effects(attempt, "reason = 'build_store_unavailable'"));

        shownOnItem(command, null);
    }

    /** Production writes this row when the broker refused the permit. It is no wait for a store. */
    @Test
    void aDeliveryThatWaitsForAnotherReasonIsNotShownAsWaitingForTheStore() throws Exception {
        execute("UPDATE work_delivery_effect SET reason = 'publication_dispatch_missed' WHERE attempt_id = ?", attempt);
        assertEquals(1, effects(attempt, "state = 'pending'"));

        shownOnItem(command, null);
    }

    /** The run worker on Kubernetes gives a permit back also when it could not make the network of its publisher. */
    @Test
    void aBuildOnItsDiskIsNotShownAsWaitingForAStore() throws Exception {
        execute("UPDATE factory_run SET held_in = 'DISK', held_store_id = NULL WHERE run_id = ?", command.runId());
        assertEquals(1, effects(attempt, "state = 'pending' AND reason = 'build_store_unavailable'"));

        shownOnItem(command, null);
        assertEquals(List.of(), bell());
    }

    /** Also for a build on its disk, which waits for no store. The bell names the item and no store. */
    @Test
    void aPublisherThatWasNotReadyIsShownAndTheStoreIsNotBlamed() throws Exception {
        execute("UPDATE factory_run SET held_in = 'DISK', held_store_id = NULL WHERE run_id = ?", command.runId());
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);

            execute("UPDATE work_delivery_effect SET reason = 'publisher_not_ready' WHERE attempt_id = ?", attempt);

            assertTrue(tap.drain(QUIET).contains(itemOf(command)), "an open page is not told of the other reason");
        }
        shownOnItem(command, "publisher_not_ready");
        assertEquals(List.of(), bell());
        assertEquals(List.of("/work-items/" + itemOf(command)), notReadyRows());
        execute("UPDATE work_delivery_effect SET state = 'pushed', request = decode('00', 'hex') WHERE attempt_id = ?", attempt);
        assertEquals(List.of(), notReadyRows());
    }

    /**
     * From no reason at all. In the test above the row leaves the wait for the store, and that alone is a notice, so it
     * does not show that the trigger knows this reason too.
     */
    @Test
    void anOpenPageIsToldOfAPublisherThatWasNotReadyAlsoWithNoReasonBefore() throws Exception {
        execute("UPDATE work_delivery_effect SET reason = NULL WHERE attempt_id = ?", attempt);
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);

            execute("UPDATE work_delivery_effect SET reason = 'publisher_not_ready' WHERE attempt_id = ?", attempt);

            assertTrue(tap.drain(QUIET).contains(itemOf(command)), "the trigger does not know publisher_not_ready");
        }
        assertEquals(1, effects(attempt, "state = 'pending'"));
    }

    /** From no reason too, for the same cause. The build is on a disk, and the item page says that its host is away. */
    @Test
    void anOpenPageIsToldThatTheHostIsAway() throws Exception {
        execute("UPDATE factory_run SET held_in = 'DISK', held_store_id = NULL WHERE run_id = ?", command.runId());
        execute("UPDATE work_delivery_effect SET reason = NULL WHERE attempt_id = ?", attempt);
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);

            execute("UPDATE work_delivery_effect SET reason = 'build_host_away' WHERE attempt_id = ?", attempt);

            assertTrue(tap.drain(QUIET).contains(itemOf(command)), "the trigger does not know build_host_away");
        }
        shownOnItem(command, "build_host_away");
    }

    private List<String> notReadyRows() {
        return bell.collect().stream().filter(row -> WorkAttentionRows.PUBLISHER_NOT_READY.equals(row.code()))
                .map(AttentionView::action).toList();
    }

    /** Each next permit does this, and the page goes on to say the same. */
    @Test
    void anOpenPageIsNotToldOfANextTry() throws Exception {
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);

            execute("UPDATE work_delivery_effect SET state = 'publishing' WHERE attempt_id = ?", attempt);

            assertFalse(tap.drain(QUIET).contains(itemOf(command)));
        }
        shownOnItem(command, "build_store_unavailable");
    }

    /** The page does not show another reason, so a change between two of them is no news. */
    @Test
    void anOpenPageIsNotToldOfAReasonThatItDoesNotShow() throws Exception {
        execute("UPDATE work_delivery_effect SET reason = 'publication_dispatch_missed' WHERE attempt_id = ?", attempt);
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);

            execute("UPDATE work_delivery_effect SET state = 'publishing', reason = NULL WHERE attempt_id = ?", attempt);

            assertFalse(tap.drain(QUIET).contains(itemOf(command)));
        }
    }

    /** The push ends the wait, with the reason still on the row or not. */
    @Test
    void anOpenPageIsToldThatTheWaitIsOver() throws Exception {
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);

            execute("UPDATE work_delivery_effect SET state = 'pushed' WHERE attempt_id = ?", attempt);

            assertTrue(tap.drain(QUIET).contains(itemOf(command)));
        }
    }

    /** A page reads this for each build, and the table keeps every delivery. The planner may still scan a small table. The filter is that of {@link WorkItemSnapshot}. */
    @Test
    void theReadOfAPageHasAnIndex() throws Exception {
        assertEquals(1, count("SELECT count(*) FROM pg_indexes WHERE tablename = 'work_delivery_effect' AND indexname = ?"
                + " AND indexdef LIKE '%(run_id, generation) WHERE (state = ANY (ARRAY[''pending''::text, ''publishing''::text]))'",
                "work_delivery_open_run"));
    }

    /**
     * Production changes the state with each new reason today, so only a hand-made change shows this. The page shows the
     * reason, so a later writer of the reason alone must not leave an open page behind.
     */
    @Test
    void anOpenPageIsToldOfAChangeOfTheReasonAlone() throws Exception {
        try (NoticeTap tap = NoticeTap.listen()) {
            tap.drain(QUIET);

            execute("UPDATE work_delivery_effect SET reason = 'publication_dispatch_missed' WHERE attempt_id = ?", attempt);

            assertTrue(tap.drain(QUIET).contains(itemOf(command)));
        }
        assertEquals(1, effects(attempt, "state = 'pending'"));
    }
}
