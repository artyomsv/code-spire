package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.port.CheckReruns.Answer;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.orchestrator.review.checks.ChecksReader;
import dev.codespire.orchestrator.review.checks.ChecksVerdict;
import dev.codespire.orchestrator.review.checks.ChecksWait;
import io.quarkus.arc.ClientProxy;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkCheckRerunRaceIT extends WorkCheckRerunFixture {
    private WorkReview onRead(int number, Runnable change) {
        WorkReview sweep = freshObserver();
        WorkReviewCheckRepairs repairs = repairsReading(ClientProxy.unwrap(checkRepairs).checks);
        ChecksReader reader = repairs.gate;
        AtomicInteger reads = new AtomicInteger();
        repairs.gate = new ChecksReader() {
            @Override public ChecksVerdict read(ChecksWait wait) {
                if (reads.incrementAndGet() == number) change.run();
                return reader.read(wait);
            }
        };
        sweep.checkRepairs = repairs;
        return sweep;
    }

    @Test void independentSweepsReadTheSameAllowanceAndOnlyOneCommitsAndSends() throws Exception {
        String id = failedDownload();
        CyclicBarrier both = new CyclicBarrier(2);
        Runnable meet = () -> assertDoesNotThrow(() -> both.await(30, TimeUnit.SECONDS));
        WorkReview first = onRead(1, meet);
        WorkReview second = onRead(1, meet);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> a = pool.submit(() -> first.advance(id));
            Future<?> b = pool.submit(() -> second.advance(id));
            a.get(60, TimeUnit.SECONDS);
            b.get(60, TimeUnit.SECONDS);
        }
        runsAgain(id);
        assertEquals(1, count("SELECT count(*) FROM work_check_rerun WHERE work_item_id=? AND state='started'", id));
        assertEquals(1, WorkItemTransitions.facts(store.history(id)).stream()
                .filter(item -> WorkCheckReruns.RUNNING.equals(item.reason())).count());
        sent(1);
    }

    @Test void rollbackOfTheWaitAlsoRollsBackTheClaimAndSendsNothing() throws Exception {
        String id = failedDownload();
        int before = store.history(id).size();
        WorkReview sweep = freshObserver();
        sweep.checkRepairs = repairsReading(ClientProxy.unwrap(checkRepairs).checks);
        sweep.checkRepairs.store = new WorkItemStore() {
            @Override void appendDecision(Connection c, List<EventEnvelope> history, WorkItemEvent next, String cause)
                    throws SQLException, IOException {
                WorkCheckRerunRaceIT.this.store.appendDecision(c, history, next, cause);
                throw new IOException("TEST rollback after wait");
            }
        };
        assertThrows(RuntimeException.class, () -> sweep.advance(id));
        assertEquals(before, store.history(id).size());
        assertEquals(0, count("SELECT count(*) FROM work_check_rerun WHERE work_item_id=?", id));
        sent(0);
        observer.advance(id);
        sent(1);
    }

    @Test void aLateRefusalDuringTheGateReadInvalidatesTheDecision() throws Exception {
        String id = failedDownload();
        WorkItemEvent item = store.load(id);
        try (Connection c = dataSource.getConnection()) {
            assertTrue(reruns.claim(c, item, reruns.of(item)));
        }
        theForgeHadTimeToAnswer(id);
        onRead(1, () -> reruns.record(item.progress().attemptId(), 1, Answer.REFUSED)).advance(id);
        assertEquals(item, store.load(id));
        freshObserver().advance(id);
        handedAtReview(id, "review_fix_checks_rerun_refused", HEAD);
        sent(0);
    }

    @Test void settingChangedDuringTheGateReadStopsTheClaim() throws Exception {
        String id = failedDownload();
        int facts = store.history(id).size();
        onRead(1, this::skippedReviewsStay).advance(id);
        assertEquals(facts, store.history(id).size());
        sent(0);
    }

    @Test void changedEffectiveScopeAfterCommitStopsDispatchEvenWithTheSameFailures() throws Exception {
        String id = failedDownload();
        onRead(2, () -> requires("TEST-types")).advance(id);
        runsAgain(id);
        sent(0);
    }

    @Test void settingChangedAfterCommitStopsDispatch() throws Exception {
        String id = failedDownload();
        onRead(2, this::skippedReviewsStay).advance(id);
        runsAgain(id);
        sent(0);
    }

    @Test void movedForgeHeadAfterCommitStopsDispatch() throws Exception {
        String id = failedDownload();
        onRead(2, () -> forge.stubFor(get(urlPathEqualTo(pulls()))
                .willReturn(okJson(pullJson("open", false, FIXED, "clean", null))))).advance(id);
        runsAgain(id);
        sent(0);
    }

    @Test void anotherAttemptAfterCommitCannotSendTheOldClaimOrBuyAnother() throws Exception {
        String id = failedDownload();
        onRead(2, () -> replaceAttempt(id)).advance(id);
        sent(0);
        theForgeHadTimeToAnswer(id);
        freshObserver().advance(id);
        handedAtReview(id, "review_fix_checks_unlocated", HEAD);
        sent(0);
    }

    private void replaceAttempt(String id) {
        WorkItemEvent item = store.load(id);
        WorkItemEvent ended = WorkItemLifecycle.state(item, "active", item.reason(), "PHASE_COMPLETED",
                item.gate(), item.progress().finish(0, 0, 0));
        append(id, ended);
        append(id, WorkItemLifecycle.state(ended, "active", ended.reason(), "PHASE_STARTED",
                ended.gate(), ended.progress().start(UUID.randomUUID(), "review", Instant.now())));
    }
}
