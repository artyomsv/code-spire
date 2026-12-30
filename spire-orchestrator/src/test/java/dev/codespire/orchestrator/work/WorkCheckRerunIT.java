package dev.codespire.orchestrator.work;

import com.github.tomakehurst.wiremock.http.Fault;
import dev.codespire.contract.port.CheckReruns;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** Failed checks that name no place in the code run again before the item goes to a person (artyomsv/code-spire#788). */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkCheckRerunIT extends WorkCheckRerunFixture {
    @Test void theChecksRunAgainOnceEvenAfterRestartAndRecheck() throws Exception {
        String id = failedDownload();
        observer.advance(id);
        runsAgain(id);
        sent(1);
        observer.advance(id);
        sent(1);

        theForgeHadTimeToAnswer(id);
        freshObserver().advance(id);
        handedAtReview(id, "review_fix_checks_unlocated", HEAD);
        WorkItemEvent before = store.load(id);
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        assertNotEquals(before.progress().attemptId(), store.load(id).progress().attemptId());
        freshObserver().advance(id);
        handedAtReview(id, "review_fix_checks_unlocated", HEAD);
        sent(1);
        dispatcher.drain();
        assertEquals(1, heldCommands.size(), "a check that ran again starts no build");
        assertEquals(0, store.load(id).progress().repairs());
    }

    @Test void checksThatRunNowAreWaitedFor() throws Exception {
        String id = failedDownload();
        observer.advance(id);
        theForgeHadTimeToAnswer(id);
        checkRuns(HEAD, """
                {"id":12,"name":"TEST-types","status":"in_progress","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/12"}""");
        observer.advance(id);
        runsAgain(id);
        sent(1);
    }

    @Test void aRefusalGoesToAPersonAtTheNextLook() throws Exception {
        String id = failedDownload();
        forge.stubFor(post(urlEqualTo(again())).willReturn(aResponse().withStatus(403)
                .withBody("{\"message\":\"Resource not accessible by personal access token\"}")));
        observer.advance(id);
        observer.advance(id);
        handedAtReview(id, "review_fix_checks_rerun_refused", HEAD);
        sent(1);
        assertTrue(fixResource.get(id).stoppable());
        assertTrue(WorkReviewRecheckHistory.candidate(store.load(id)), "a Recheck treats it as checks without a batch");
    }

    @Test void anAccountThatMayNotReadTheJobsIsNamedToo() throws Exception {
        String id = failedDownload();
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/actions/jobs/11")).willReturn(aResponse().withStatus(403)));
        observer.advance(id);
        handedAtReview(id, "review_fix_checks_rerun_refused", HEAD);
        sent(0);
    }

    @Test void nothingRunsAgainWhileSkippedReviewsDoNotRestart() throws Exception {
        String id = failedDownload();
        skippedReviewsStay();
        observer.advance(id);
        handedAtReview(id, "review_fix_checks_unlocated", HEAD);
        sent(0);
    }

    @Test void aSettingSavedDuringTheReadsAsksForANewLook() throws Exception {
        String id = failedDownload();
        int facts = store.history(id).size();
        WorkReview late = freshObserver();
        late.checkRepairs = repairsReading(new WorkReviewChecks() {
            @Override Evidence read(WorkItemEvent item, List<FailedCheck> red, CheckScope scope) {
                skippedReviewsStay();
                return new Evidence(Outcome.UNLOCATED);
            }
        });
        late.advance(id);
        sent(0);
        assertEquals(facts, store.history(id).size());
    }

    /** Another worker's try is committed between this worker's reads and its locks. */
    @ParameterizedTest
    @EnumSource(value = WorkReviewChecks.Outcome.class, names = {"READY", "UNLOCATED"})
    void aTryOfAnotherWorkerAnswersThisLookToo(WorkReviewChecks.Outcome outcome) throws Exception {
        String id = failedDownload();
        WorkReview late = freshObserver();
        late.checkRepairs = repairsReading(new WorkReviewChecks() {
            @Override Evidence read(WorkItemEvent item, List<FailedCheck> red, CheckScope scope) {
                observer.advance(id);
                return outcome == Outcome.UNLOCATED ? new Evidence(outcome) : new Evidence(outcome, List.of(
                        new WorkReviewFixPrompt.Target(1, "check:1", "BLOCKER", "TEST-types", "TEST-place", null, true)));
            }
        });
        late.advance(id);
        runsAgain(id);
        sent(1);
        assertEquals(1, count("SELECT count(*) FROM work_check_rerun WHERE work_item_id=?", id));
        assertTrue(fixResource.get(id).rounds().isEmpty());
    }

    @Test void aLateAnswerBelongsToItsOwnTry() throws Exception {
        String id = failedDownload();
        WorkItemEvent item = store.load(id);
        legacy(item.progress().attemptId(), id);
        reruns.record(item.progress().attemptId(), 1, CheckReruns.Answer.STARTED);
        reruns.record(item.progress().attemptId(), 1, CheckReruns.Answer.REFUSED);
        assertEquals(1, count("SELECT count(*) FROM work_check_rerun WHERE work_item_id=? AND try=1 AND state='started'", id));
        assertEquals(1, count("SELECT count(*) FROM work_check_rerun WHERE work_item_id=? AND try=2 AND state='asked'", id));
    }

    @Test void aLostAnswerCountsAsATry() throws Exception {
        String id = failedDownload();
        forge.stubFor(post(urlEqualTo(again())).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        observer.advance(id);
        runsAgain(id);
        assertEquals(1, count("SELECT count(*) FROM work_check_rerun WHERE work_item_id=? AND state='asked'", id));
        theForgeHadTimeToAnswer(id);
        freshObserver().advance(id);
        handedAtReview(id, "review_fix_checks_unlocated", HEAD);
        sent(1);
    }

    @Test void aRunWithOtherJobsAtWorkIsStartedAgainAfterThem() throws Exception {
        String id = failedDownload("in_progress", "exit code 1");
        int facts = store.history(id).size();
        observer.advance(id);
        assertEquals(facts, store.history(id).size());
        sent(0);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/actions/runs/1")).willReturn(okJson("""
                {"id":1,"run_attempt":1,"status":"completed","conclusion":"failure"}""")));
        observer.advance(id);
        runsAgain(id);
        sent(1);
    }

    @Test void aCheckThatNamesAPlaceIsRepairedAndNotRunAgain() throws Exception {
        String id = failedDownload("completed", "src/Main.ts:7 error TS9999: wrong type");
        observer.advance(id);
        assertNotNull(dispatchedFix());
        sent(0);
        assertEquals(0, count("SELECT count(*) FROM work_check_rerun WHERE work_item_id=?", id));
    }
}
