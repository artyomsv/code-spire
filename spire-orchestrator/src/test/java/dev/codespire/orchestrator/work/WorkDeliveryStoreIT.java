package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.contract.work.WorkPublicationPermit;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/** The row of a delivery whose build is in a build store: what it keeps, when it is looked at, and who may end it. */
@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = {"spire-viewer", "spire-admin"})
class WorkDeliveryStoreIT extends WorkBuildStoreCase {

    private UUID buildStore;
    private UUID attempt;

    private void aDeliveryFromAStore() throws Exception {
        buildStore = select("a");
        attempt = deliverable(dispatch(55), buildStore);
    }

    /** An admin who deletes the store deletes its keys, and this row stays. */
    @Test
    void theRowKeepsThePermitWithoutTheKeysOfTheStore() throws Exception {
        aDeliveryFromAStore();

        delivery.advance(attempt);

        assertNotNull(permits.getLast().store());
        RunCommand.PublishWorkRun kept = keptPermit();
        assertNull(kept.store());
        assertEquals(permits.getLast().permit(), kept.permit());
    }

    private RunCommand.PublishWorkRun keptPermit() throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT permit FROM work_delivery_effect WHERE attempt_id = ?")) {
            ps.setObject(1, attempt);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return mapper.readValue(encryption.decrypt(rs.getBytes(1), "work-delivery-permit:" + attempt),
                        RunCommand.PublishWorkRun.class);
            }
        }
    }

    /** A pass takes the oldest few. Deliveries that wait for a store must not take these places from the others. */
    @Test
    void aDeliveryThatWaitsStepsAsideForAMinute() throws Exception {
        aDeliveryFromAStore();
        delivery.drain();
        saga.on(unanswered());
        silent.add(buildStore);
        aMinuteLater();
        delivery.drain();
        assertEquals(1, permits.size(), "the store is still silent");
        assertEquals(1, effects(attempt, "not_before > now() AND not_before <= now() + INTERVAL '1 minute'"));
        silent.clear();

        delivery.drain();
        assertEquals(1, permits.size(), "it was looked at before its time");
        aMinuteLater();
        delivery.drain();

        assertEquals(2, permits.size());
        assertEquals(1, effects(attempt, "state = 'publishing' AND not_before IS NULL"));
    }

    private void aMinuteLater() throws Exception {
        execute("UPDATE work_delivery_effect SET not_before = now() WHERE attempt_id = ?", attempt);
    }

    @Test
    void aPermitThatWasTakenBackStepsAsideToo() throws Exception {
        aDeliveryFromAStore();
        delivery.advance(attempt);

        saga.on(unanswered());

        assertEquals(1, effects(attempt, "state = 'pending' AND not_before > now()"));
    }

    /** The store answered all the time, so another item that needs it must not wait, and this one asks it nothing. */
    @Test
    void aPublisherThatWasNotReadyIsTriedAgainAndTheStoreIsNotBlamed() throws Exception {
        aDeliveryFromAStore();
        delivery.advance(attempt);
        RunWorkStoreUnavailable unanswered = unanswered();
        asked.clear();

        saga.on(new RunWorkStoreUnavailable(unanswered.runId(), attempt, unanswered.permitIssuedAt(),
                RunWorkStoreUnavailable.PUBLISHER_NOT_READY));

        assertEquals(1, effects(attempt, "state = 'pending' AND reason = 'publisher_not_ready' AND not_before > now()"));
        assertTrue(silent.isEmpty(), "the store counts as silent");
        delivery.advance(attempt);
        assertEquals(2, permits.size());
        assertEquals(List.of(), asked);
        assertEquals(1, effects(attempt, "state = 'publishing' AND reason = 'publisher_not_ready'"));
        assertTrue(cancelled.isEmpty());
    }

    private RunWorkStoreUnavailable unanswered() {
        WorkPublicationPermit permit = permits.getLast().permit();
        return new RunWorkStoreUnavailable(permits.getLast().runId(), attempt, permit.issuedAt());
    }

    /** The message arrives after the pass read the row and before it stops the item. */
    @Test
    void aPermitThatWasTakenBackDoesNotExpire() throws Exception {
        aDeliveryFromAStore();
        delivery.advance(attempt);

        expireAfter(() -> saga.on(unanswered()));

        assertEquals(1, effects(attempt, "state = 'pending' AND reason = 'build_store_unavailable'"));
        assertTrue(cancelled.isEmpty());
        assertEquals("active", store.load(permits.getLast().permit().work().workItemId()).workflowStatus());
    }

    /** By then the delivery has another permit, and that one is still good. */
    @Test
    void aNewerPermitDoesNotExpireWithTheOldOne() throws Exception {
        aDeliveryFromAStore();
        delivery.advance(attempt);

        expireAfter(() -> execute("UPDATE work_delivery_effect SET permit_expires_at = permit_expires_at + INTERVAL '1 minute'"
                + " WHERE attempt_id = ?", attempt));

        assertEquals(1, effects(attempt, "state = 'publishing'"));
        assertTrue(cancelled.isEmpty());
    }

    /** One pass that finds the permit expired. The change happens after it read the row and before it stops the item. */
    private void expireAfter(Executable change) {
        Instant expiry = permits.getLast().permit().expiresAt();
        AtomicBoolean isChanged = new AtomicBoolean();
        QuarkusMock.installMockForType(new WorkClock() {
            @Override public Instant now() {
                if (isChanged.compareAndSet(false, true)) {
                    assertDoesNotThrow(change);
                }
                return expiry;
            }
        }, WorkClock.class);

        delivery.advance(attempt);

        assertTrue(isChanged.get());
    }
}
