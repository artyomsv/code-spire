package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.arc.ClientProxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

abstract class WorkReviewRaceFixture extends WorkReviewRecheckFixture {
    @FunctionalInterface
    interface Change { void commit() throws Exception; }

    // Freeze only the observers under test. A competing observer can still take the real locks and commit.
    void afterEvidence(String id, int readers, Change change) throws Exception {
        CountDownLatch arrived = new CountDownLatch(readers);
        CountDownLatch release = new CountDownLatch(1);
        WorkReview sweep = freshObserver();
        WorkReviewChecks provider = ClientProxy.unwrap(checkRepairs).checks;
        sweep.checkRepairs = repairsReading(new WorkReviewChecks() {
            @Override Evidence read(WorkItemEvent item, List<FailedCheck> red, CheckScope scope) {
                Evidence evidence = provider.read(item, red, scope);
                assertEquals(Outcome.READY, evidence.outcome());
                arrived.countDown();
                assertTrue(assertDoesNotThrow(() -> release.await(30, TimeUnit.SECONDS)), "decision barrier timed out");
                return evidence;
            }
        });
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> sweeps = new ArrayList<>();
            for (int i = 0; i < readers; i++) sweeps.add(pool.submit(() -> sweep.advance(id)));
            try {
                assertTrue(arrived.await(30, TimeUnit.SECONDS), "observers did not reach the decision barrier");
                change.commit();
            } finally {
                release.countDown();
            }
            for (Future<?> future : sweeps) future.get(30, TimeUnit.SECONDS);
        }
    }
}
