package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import dev.codespire.worksource.WorkSourceType;
import java.net.URI;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

/** The review sweep never waits for a check read, and one red head is not read on every sweep. */
@Timeout(30)
class WorkReviewCheckQueueTest {
    private Instant now = Instant.EPOCH;
    private final CountDownLatch release = new CountDownLatch(1);
    private final Semaphore started = new Semaphore(0);
    private final WorkReviewCheckQueue queue = new WorkReviewCheckQueue();

    @BeforeEach void workersThatWaitForTheTest() {
        queue.clock = new WorkClock() { @Override public Instant now() { return now; } };
        // The only method the queue reaches, so no other one can open a database.
        queue.repairs = new WorkReviewCheckRepairs() {
            @Override void repair(Skip skip) {
                started.release();
                try { release.await(); } catch (InterruptedException ended) { Thread.currentThread().interrupt(); }
                throw new IllegalStateException("TEST-a failed repair must give its worker back");
            }
        };
    }

    @AfterEach void letTheWorkersEnd() { release.countDown(); }

    @Test void theSweepIsNeverHeldAndTheWorkersAreBounded() throws Exception {
        assertTrue(queue.offer(skip(1)));
        assertTrue(queue.offer(skip(1)));
        assertFalse(queue.offer(skip(1)), "a third item waits for a later sweep");
        assertTrue(started.tryAcquire(WorkReviewCheckQueue.WORKERS, 10, TimeUnit.SECONDS));
        assertEquals(0, started.availablePermits());
    }

    @Test void oneSkipIsReadOnceAtATimeAndAgainOnlyAfterTheInterval() throws Exception {
        WorkReviewCheckRepairs.Skip skip = skip(1);
        assertTrue(queue.offer(skip));
        assertFalse(queue.offer(skip));
        now = now.plus(WorkReviewCheckQueue.RETRY);
        assertFalse(queue.offer(skip), "its first read has not ended");
        release.countDown();
        assertTrue(eventually(skip), "a failed repair is tried again");
        assertFalse(queue.offer(skip), "and then waits for the interval again");
    }

    @Test void aNewRoundOfTheSameItemIsNotHeldByTheIntervalOfTheOldOne() {
        WorkReviewCheckRepairs.Skip first = skip(1);
        assertTrue(queue.offer(first));
        assertTrue(queue.offer(new WorkReviewCheckRepairs.Skip(first.item(), observed(2))));
    }

    private boolean eventually(WorkReviewCheckRepairs.Skip skip) throws InterruptedException {
        for (int i = 0; i < 1_000; i++) {
            if (queue.offer(skip)) return true;
            Thread.sleep(10);
        }
        return false;
    }

    private static WorkReviewCheckRepairs.Skip skip(int round) {
        return new WorkReviewCheckRepairs.Skip(atReview(), observed(round));
    }

    private static WorkReviewStatusReader.Observation observed(int round) {
        return new WorkReviewStatusReader.Observation("TEST-review", "TEST-owner", "TEST-repo", "review_skipped", "TEST-token", round, true, null);
    }

    private static WorkItemEvent atReview() {
        EnumMap<WorkPolicy.Phase, String> modes = new EnumMap<>(WorkPolicy.Phase.class);
        for (WorkPolicy.Phase phase : WorkPolicy.Phase.values()) modes.put(phase, "auto");
        modes.put(WorkPolicy.Phase.DELIVER, "pr");
        modes.put(WorkPolicy.Phase.LAND, "approve");
        var profile = new WorkPolicy.Profile(UUID.randomUUID(), "TEST-policy", 1, 1, modes,
                new WorkPolicyLimits(60, 5, 20, 7200, 2_000_000, 40, Set.of()));
        var selection = new WorkPolicy.Selection(profile, profile.modes(), List.of(), "policy_selected", List.of(), profile, profile.limits());
        var issue = new WorkIssueLocation(new WorkIssueRef(WorkSourceType.GITHUB, "https://tracker.example.test", "TEST-project", "TEST-issue"),
                "TEST-42", URI.create("https://tracker.example.test/TEST-42"));
        var item = new WorkItemEvent("TEST-item", UUID.randomUUID(), UUID.randomUUID(), issue, 1, 1, profile, profile.modes(),
                new WorkItemEvent.Authority(UUID.randomUUID(), 1, 1, 1), selection, "review", "active", "phase_started");
        var execution = new WorkExecution("TEST-run", new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "a".repeat(64)),
                "b".repeat(40), null, null, new PullRequestRef(42, "https://forge.example.test/TEST/42", false), null);
        var progress = WorkProgress.empty().start(UUID.randomUUID(), "build", Instant.EPOCH).finish(0, 0, 0)
                .start(UUID.randomUUID(), "review", Instant.EPOCH).withExecution(execution);
        return item.decision(1, item.authority(), selection, "review", "active", "phase_started", "PHASE_STARTED", null, progress);
    }
}
