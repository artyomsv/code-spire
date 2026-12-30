package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.port.CheckReruns.Answer;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkCheckRerunHistoryIT extends WorkCheckRerunFixture {
    @Test void oldTriesCountAcrossRecheckOnlyForTheirRecordedPullRequest() throws Exception {
        String id = failedDownload();
        WorkItemEvent original = store.load(id);
        legacy(original.progress().attemptId(), id);
        theForgeHadTimeToAnswer(id);
        observer.advance(id);
        handedAtReview(id, "review_fix_checks_unlocated", HEAD);
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        WorkItemEvent current = store.load(id);
        assertNotEquals(original.progress().attemptId(), current.progress().attemptId());
        assertEquals(2, reruns.of(current).claims().size());
        assertTrue(reruns.of(at(current, 902, HEAD)).claims().isEmpty());
        assertTrue(reruns.of(at(current, 901, FIXED)).claims().isEmpty());
        freshObserver().advance(id);
        handedAtReview(id, "review_fix_checks_unlocated", HEAD);
        sent(0);
    }

    @Test void missingOrContradictoryHistoryCannotRestoreAnAllowance() throws Exception {
        String id = failedDownload();
        WorkItemEvent item = store.load(id);
        WorkItemEvent other = at(item, 903, HEAD);
        UUID attempt = item.progress().attemptId();
        List<EventEnvelope> history = new ArrayList<>(store.history(id));
        assertTrue(WorkCheckRerunHistory.counts(history, UUID.randomUUID(), other));
        assertFalse(WorkCheckRerunHistory.counts(history, attempt, other));
        history.add(EventEnvelope.domain(id, history.size(), "TEST-history", null, at(item, 902, HEAD)));
        assertTrue(WorkCheckRerunHistory.counts(history, attempt, other));
    }

    @Test void latePartialRefusalCannotChangeTheNextHeadsClaim() throws Exception {
        String id = failedDownload();
        WorkItemEvent item = store.load(id);
        WorkItemEvent next = at(item, 901, FIXED);
        try (Connection c = dataSource.getConnection()) {
            assertTrue(reruns.claim(c, item, new WorkCheckReruns.Request(reruns.of(item), List.of())));
            assertTrue(reruns.claim(c, next, new WorkCheckReruns.Request(reruns.of(next), List.of())));
            WorkItemEvent other = at(item, 902, HEAD);
            assertTrue(reruns.claim(c, other, new WorkCheckReruns.Request(reruns.of(other), List.of())));
        }
        reruns.record(item.progress().attemptId(), 1, Answer.PARTLY_REFUSED);
        assertTrue(reruns.of(item).fresh());
        assertTrue(reruns.of(item).refused(item.progress().attemptId()));
        assertFalse(reruns.of(next).refused(item.progress().attemptId()));
        assertFalse(reruns.of(at(item, 902, HEAD)).refused(item.progress().attemptId()));
        assertEquals("asked", reruns.of(next).claims().getFirst().state());
        observer.advance(id);
        handedAfterPause(id);
    }

    private void handedAfterPause(String id) throws Exception {
        assertEquals("active", store.load(id).workflowStatus());
        theForgeHadTimeToAnswer(id);
        observer.advance(id);
        handedAtReview(id, "review_fix_checks_rerun_refused", HEAD);
        sent(0);
    }

    private WorkItemEvent at(WorkItemEvent item, long number, String head) {
        WorkExecution old = item.progress().execution();
        PullRequestRef pr = new PullRequestRef(number, "https://example.invalid/pull/" + number);
        WorkExecution changed = new WorkExecution(old.runId(), old.build(), head, old.verificationAttempt(), pr, null);
        return WorkItemLifecycle.state(item, "active", item.reason(), item.milestone(), item.gate(),
                item.progress().withExecution(changed));
    }
}
