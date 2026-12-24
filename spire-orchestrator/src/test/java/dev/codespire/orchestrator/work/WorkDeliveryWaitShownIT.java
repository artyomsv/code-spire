package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Duration;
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
