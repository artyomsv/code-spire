package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.readmodel.ReadSnapshot;
import dev.codespire.orchestrator.web.PageParams;
import dev.codespire.orchestrator.web.SearchText;
import jakarta.ws.rs.ServiceUnavailableException;
import java.time.Duration;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WorkItemSearchSlotsTest {
    private final WorkItemSearchSlots slots = new WorkItemSearchSlots(Duration.ofMillis(20));

    @Test
    void oneMoreSearchThanTheLimitIsRefusedForNowAndDoesNotRun() {
        ServiceUnavailableException refused = assertThrows(ServiceUnavailableException.class,
                () -> whileRunning(WorkItemSearchSlots.SEARCHES, () -> slots.run(() -> {
                    throw new AssertionError("it has no slot");
                })));

        assertEquals(503, refused.getResponse().getStatus());
        assertEquals("3", refused.getResponse().getHeaderString("Retry-After"));
        assertEquals(WorkItemSearchSlots.BUSY, refused.getResponse().getEntity());
    }

    @Test
    void aSearchThatEndsOrFailsGivesItsSlotBack() {
        for (int n = 0; n <= WorkItemSearchSlots.SEARCHES; n++) {
            assertThrows(IllegalStateException.class, () -> slots.run(() -> {
                throw new IllegalStateException("TEST-failure");
            }));
        }

        assertEquals("TEST-found", whileRunning(WorkItemSearchSlots.SEARCHES - 1, () -> slots.run(() -> "TEST-found")));
    }

    /** The snapshot is what takes the connection. */
    @Test
    void aWaitingSearchHoldsNoConnectionAndThePlainListDoesNotWait() {
        WorkItemSnapshot snapshot = new WorkItemSnapshot();
        snapshot.searches = slots;
        snapshot.snapshots = new ReadSnapshot() {
            @Override
            public <T> T read(Work<T> work) {
                throw new IllegalStateException("TEST-connection taken");
            }
        };

        whileRunning(WorkItemSearchSlots.SEARCHES, () -> {
            assertThrows(ServiceUnavailableException.class, () -> snapshot.page(query("TEST-words")));
            IllegalStateException read = assertThrows(IllegalStateException.class, () -> snapshot.page(query(null)));
            assertEquals("TEST-connection taken", read.getMessage());
            return null;
        });
    }

    private static WorkItemSnapshot.Query query(String words) {
        return new WorkItemSnapshot.Query(PageParams.parse(null, null), null, null, SearchText.parse(words));
    }

    /** Runs {@code work} inside {@code count} searches, so each of them still has its slot. */
    private <T> T whileRunning(int count, Supplier<T> work) {
        return count == 0 ? work.get() : slots.run(() -> whileRunning(count - 1, work));
    }
}
