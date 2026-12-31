package dev.codespire.orchestrator.work;

import com.github.tomakehurst.wiremock.http.Fault;
import dev.codespire.contract.port.CheckReruns;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.arc.ClientProxy;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** Eligible failures run again before a checks repair or hand-off (artyomsv/code-spire#788). */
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

    @Test void aTransientLogFailureAfterTheRerunWaitsForFreshEvidence() throws Exception {
        String id = failedDownload();
        observer.advance(id);
        execute("UPDATE work_check_rerun SET asked_at=now()-interval '3 minutes' WHERE work_item_id=?", id);
        String log = "/repos/" + scope + "/actions/jobs/11/logs";
        forge.stubFor(get(urlEqualTo(log)).willReturn(aResponse().withStatus(502)));
        observer.advance(id);
        runsAgain(id);
        assertEquals(0, store.load(id).progress().repairs());
        forge.stubFor(get(urlEqualTo(log)).willReturn(ok("PriceTest > roundsUp FAILED")));
        observer.advance(id);
        assertTrue(dispatchedFix().execution().prompt().contains("PriceTest FAILED"));
        sent(1);
    }

    @Test void aPersistentLogFailureStopsDeferringAfterTheClaimWindow() throws Exception {
        String id = failedDownload();
        observer.advance(id);
        theForgeHadTimeToAnswer(id);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/actions/jobs/11/logs")).willReturn(aResponse().withStatus(502)));
        freshObserver().advance(id);
        handedAtReview(id, "review_fix_checks_insufficient", HEAD);
        sent(1);
    }

    @Test void anUnavailableLogCannotHideAnotherJobsTestFailureIndefinitely() throws Exception {
        String id = rerunningPair();
        String actions = "/repos/" + scope + "/actions/";
        forge.stubFor(get(urlEqualTo(actions + "runs/1")).willReturn(okJson("""
                {"id":1,"run_attempt":2,"status":"completed","conclusion":"failure"}""")));
        for (int job : List.of(11, 12)) {
            forge.stubFor(get(urlEqualTo(actions + "jobs/" + job)).willReturn(okJson("""
                    {"id":%d,"run_id":1,"run_attempt":2,"head_sha":"%s","status":"completed","conclusion":"failure"}
                    """.formatted(job, HEAD))));
        }
        forge.stubFor(get(urlEqualTo(actions + "jobs/11/logs")).willReturn(aResponse().withStatus(502)));
        freshObserver().advance(id);
        assertTrue(dispatchedFix().execution().prompt().contains("OldTest FAILED"));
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
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        freshObserver().advance(id);
        handedAtReview(id, "review_fix_checks_unlocated", HEAD);
        sent(1);
    }

    @Test void aPartialRefusalWaitsForStartedJobsThenRepairsALocatedFailure() throws Exception {
        String id = failedDownload("completed", "PriceTest > roundsUp FAILED");
        WorkItemEvent item = store.load(id);
        try (Connection c = dataSource.getConnection()) {
            assertTrue(reruns.claim(c, item, new WorkCheckReruns.Request(reruns.of(item), List.of())));
        }
        reruns.record(item.progress().attemptId(), 1, CheckReruns.Answer.PARTLY_REFUSED);
        observer.advance(id);
        assertEquals(item, store.load(id));
        theForgeHadTimeToAnswer(id);
        observer.advance(id);
        assertTrue(dispatchedFix().execution().prompt().contains("PriceTest FAILED"));
        sent(0);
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

    /** This observer's provider can land but has no rerun support. */
    private WorkReview withoutReruns(WorkReviewChecks reader) {
        WorkReview sweep = freshObserver();
        sweep.checkRepairs = repairsReading(reader);
        WorkCheckReruns unsupported = new WorkCheckReruns();
        unsupported.dataSource = dataSource;
        unsupported.store = store;
        unsupported.targets = new WorkLandTargets() {
            @Override WorkLandTarget of(WorkItemEvent item) {
                WorkLandTarget target = ClientProxy.unwrap(reruns).targets.of(item);
                return new WorkLandTarget(new PullRequestLander() {}, target.repo(), target.method(), target.factoryId());
            }
        };
        sweep.checkRepairs.reruns = unsupported;
        return sweep;
    }

    /** Another worker's try is committed between this worker's reads and its locks. */
    @ParameterizedTest
    @EnumSource(value = WorkReviewChecks.Outcome.class, names = {"READY", "UNLOCATED"})
    void aTryOfAnotherWorkerAnswersThisLookToo(WorkReviewChecks.Outcome outcome) throws Exception {
        String id = failedDownload();
        WorkReview late = withoutReruns(new WorkReviewChecks() {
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
        String id = failedDownload("in_progress", "PriceTest > roundsUp FAILED");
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

    @Test void aLocatedServiceTestAndItsSummaryRunAgainBeforeAnyRepair() throws Exception {
        String id = failedDownload("completed", "PriceTest > roundsUp FAILED");
        String actions = "/repos/" + scope + "/actions/";
        checkRuns(HEAD, """
                {"id":11,"name":"TEST-service","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/11"},
                {"id":12,"name":"TEST-summary","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/12"}""");
        forge.stubFor(get(urlEqualTo(actions + "jobs/12")).willReturn(okJson("""
                {"id":12,"run_id":1,"run_attempt":1,"head_sha":"%s","status":"completed","conclusion":"failure"}
                """.formatted(HEAD))));
        forge.stubFor(get(urlPathEqualTo(actions + "runs/1/jobs")).willReturn(okJson("""
                {"total_count":2,"jobs":[{"id":11,"conclusion":"failure"},{"id":12,"conclusion":"failure"}]}""")));
        forge.stubFor(get(urlEqualTo(actions + "jobs/12/logs")).willReturn(ok("exit code 1")));
        observer.advance(id);
        runsAgain(id);
        sent(1);
        forge.verify(1, postRequestedFor(urlEqualTo(again())).withHeader("Authorization", equalTo("Bearer TEST-work-token")));
        forge.verify(1, getRequestedFor(urlEqualTo(actions + "jobs/12")).withHeader("Authorization", equalTo("Bearer TEST-work-token")));
        forge.verify(0, getRequestedFor(urlPathMatching(actions + "jobs/.*/logs")));
        dispatcher.drain();
        assertEquals(1, heldCommands.size());
        assertTrue(fixResource.get(id).rounds().isEmpty());
        assertEquals(0, store.load(id).progress().repairs());
    }

    @Test void aProviderWithoutRerunsStillRepairsLocatedFailures() throws Exception {
        String id = failedDownload("completed", "src/Main.ts:7 error TS9999: wrong type");
        withoutReruns(ClientProxy.unwrap(checkRepairs).checks).advance(id);
        assertNotNull(dispatchedFix());
        sent(0);
    }

    @Test void disablingRestartStillAllowsARepair() throws Exception {
        String id = failedDownload("completed", "src/Main.ts:7 error TS9999: wrong type");
        skippedReviewsStay();
        observer.advance(id);
        assertNotNull(dispatchedFix());
        sent(0);
        assertEquals(0, count("SELECT count(*) FROM work_check_rerun WHERE work_item_id=?", id));
    }

    @Test void aConflictStillGoesStraightToRepair() throws Exception {
        String id = failedDownload("completed", "PriceTest > roundsUp FAILED");
        dirty(HEAD);
        observer.advance(id);
        assertNotNull(dispatchedFix());
        assertEquals(TIP, batchColumn(id, 1, "base_tip"));
        sent(0);
    }
}
