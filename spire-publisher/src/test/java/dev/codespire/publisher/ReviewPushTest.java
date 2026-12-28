package dev.codespire.publisher;

import dev.codespire.workspace.ChangeSet;
import dev.codespire.workspace.PushRefusedException;
import dev.codespire.workspace.PushRefusedException.Category;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.eclipse.jgit.api.errors.TransportException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReviewPushTest implements ReviewPush.Remote {
    static final String OLD = "b".repeat(40), NEW = "a".repeat(40), BRANCH = "spire/TEST";
    final FakeTime clock = new FakeTime();
    final ByteArrayOutputStream output = new ByteArrayOutputStream();
    final List<Long> waits = new ArrayList<>();
    final List<List<String>> updates = new ArrayList<>();
    int reads;
    int failures = 3;
    int expireAtRead;
    int unreadableAt;
    String after = OLD;
    Category category = Category.INTERNAL;
    boolean interrupt;

    public Optional<String> read(String branch) throws TransportException {
        assertEquals(BRANCH, branch);
        reads++;
        if (reads == unreadableAt) throw new TransportException("TEST-secret", null);
        if (reads == expireAtRead) clock.sleep(Duration.ofSeconds(30));
        return Optional.ofNullable(reads > failures ? after : OLD);
    }

    public void write(String head, String branch, String expected) throws TransportException {
        updates.add(List.of(head, branch, expected));
        if (category == null) throw new TransportException("TEST-secret", null);
        if (updates.size() <= failures) throw new PushRefusedException(category);
    }

    boolean deliver() {
        var policy = PublicationPolicy.permitted(NEW, Instant.EPOCH, Instant.EPOCH.plusSeconds(30), clock)
                .onExistingBranch(OLD, "c".repeat(40)).forReviewFix();
        return new ReviewPush(policy, BRANCH, this, millis -> {
            waits.add(millis);
            if (interrupt) throw new InterruptedException();
            clock.sleep(Duration.ofMillis(millis));
        }, new OutcomeWriter(new PrintStream(output))).deliver(new ChangeSet(List.of()));
    }

    @Test void retriesOnlyTheSameUpdate() {
        failures = 1;
        assertTrue(deliver());
        assertEquals(List.of(1000L), waits);
        assertEquals(2, reads);
        assertEquals(java.util.Collections.nCopies(2, List.of(NEW, BRANCH, OLD)), updates);
        assertEquals(1, output.toString().lines().count());
        assertTrue(output.toString().contains("pushed"));
    }

    @Test void exhaustsAfterThreeAndReconciles() {
        assertFalse(deliver());
        assertEquals(List.of(1000L, 2000L), waits);
        assertEquals(3, updates.size());
        assertEquals(4, reads);
        assertTrue(output.toString().contains("\"unchanged\":true"));
        assertTrue(output.toString().contains("PUSH_REJECTED"));
    }

    @Test void lastRefusalCanStillMeanDelivered() {
        after = NEW;
        assertTrue(deliver());
        assertEquals(4, reads);
        assertEquals(3, updates.size());
        assertEquals(1, output.toString().lines().count());
        assertTrue(output.toString().contains("pushed"));
    }

    @Test void anythingExceptTheOriginalHeadPreventsAnotherWrite() {
        for (int before : List.of(0, 1)) {
            for (String current : new String[]{NEW, "d".repeat(40), null}) {
                var attempt = new ReviewPushTest();
                attempt.failures = before;
                attempt.after = current;
                assertEquals(NEW.equals(current), attempt.deliver());
                assertEquals(before, attempt.updates.size());
            }
        }
    }

    @Test void noTimeForPauseStillReads() {
        clock.sleep(Duration.ofSeconds(29));
        assertFalse(deliver());
        assertTrue(waits.isEmpty());
        assertEquals(2, reads);
        assertEquals(1, updates.size());
    }

    @Test void expensiveReadConsumesAuthority() {
        for (int at : List.of(1, 2)) {
            var attempt = new ReviewPushTest();
            attempt.expireAtRead = at;
            assertFalse(attempt.deliver());
            assertEquals(at - 1, attempt.updates.size());
        }
    }

    @Test void interruptionPreservesTheFlagAndOnlyReconciles() {
        interrupt = true;
        try {
            assertFalse(deliver());
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, updates.size());
            assertEquals(2, reads);
        } finally {
            Thread.interrupted();
        }
    }

    @Test void failedReadsNeverProveNonDelivery() {
        for (int at : List.of(1, 2, 4)) {
            var attempt = new ReviewPushTest();
            attempt.unreadableAt = at;
            assertFalse(attempt.deliver());
            assertEquals(at - 1, attempt.updates.size());
            String line = attempt.output.toString();
            assertTrue(line.contains("UNRESOLVED"));
            assertFalse(line.contains("TEST-secret"));
        }
    }

    @Test void permanentRefusalsAndTransportNeverRetry() {
        for (Category other : new Category[]{Category.MOVED, Category.UNKNOWN, Category.ACCESS, Category.POLICY, null}) {
            var attempt = new ReviewPushTest();
            attempt.category = other;
            assertFalse(attempt.deliver());
            assertEquals(1, attempt.updates.size());
            assertTrue(attempt.waits.isEmpty());
            if (other == null || other == Category.POLICY || other == Category.ACCESS)
                assertTrue(attempt.output.toString().contains("\"unchanged\":true"));
            assertEquals(other == null, attempt.output.toString().contains("PUSH_TRANSPORT_FAILED"));
            assertFalse(attempt.output.toString().contains("TEST-secret"));
        }
    }
}
