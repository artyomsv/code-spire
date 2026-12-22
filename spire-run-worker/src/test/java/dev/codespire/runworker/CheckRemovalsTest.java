package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

class CheckRemovalsTest {

    private final UUID attempt = UUID.randomUUID();

    private final CheckRemovals removals = new CheckRemovals();

    @Test
    void onlyARemovalThatSucceededEndedTheCheck() {
        assertFalse(removals.ended(attempt), "nobody removed it");

        removals.during(attempt, () -> false);
        assertFalse(removals.ended(attempt));

        removals.during(attempt, () -> true);
        removals.during(attempt, () -> false);
        assertTrue(removals.ended(attempt), "the later removal had nothing left to remove");
    }

    @Test
    void aRemovalThatThrewEndedNothing() {
        assertThrows(IllegalStateException.class, () -> removals.during(attempt, () -> {
            throw new IllegalStateException("TEST refused");
        }));

        assertFalse(removals.ended(attempt));
    }

    @Test
    void whatWasGivenUpIsForgotten() {
        removals.during(attempt, () -> true);

        removals.forget(attempt);

        assertFalse(removals.ended(attempt));
    }

    /** The check ends before the call that removed it returns. */
    @Test
    void aCheckWaitsForARemovalThatIsUnderWay() throws Exception {
        CountDownLatch began = new CountDownLatch(1);
        CountDownLatch ends = new CountDownLatch(1);
        CompletableFuture<Boolean> removal = CompletableFuture.supplyAsync(() -> removals.during(attempt, () -> {
            began.countDown();
            HeldBuildFixture.await(ends);
            return true;
        }));
        HeldBuildFixture.await(began);
        CompletableFuture<Boolean> asked = CompletableFuture.supplyAsync(() -> removals.ended(attempt));
        assertThrows(TimeoutException.class, () -> asked.get(200, TimeUnit.MILLISECONDS));

        ends.countDown();

        assertTrue(asked.get(30, TimeUnit.SECONDS));
        assertTrue(removal.get(30, TimeUnit.SECONDS));
    }
}
