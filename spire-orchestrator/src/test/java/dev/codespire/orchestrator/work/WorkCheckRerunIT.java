package dev.codespire.orchestrator.work;

import com.github.tomakehurst.wiremock.http.Fault;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** Failed checks that name no place in the code run again before the item goes to a person (artyomsv/code-spire#788). */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkCheckRerunIT extends WorkReviewChecksFixture {
    private String again() { return "/repos/" + scope + "/actions/runs/1/rerun-failed-jobs"; }

    private void sent(int times) { forge.verify(times, postRequestedFor(urlEqualTo(again()))); }

    /** One failed job of a run in {@code status}, whose log ends as a failed download does. */
    private String failedDownload(String status, String log) throws Exception {
        String id = delivered(61);
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        gateReads(HEAD);
        String repo = "/repos/" + scope;
        checkRuns(HEAD, """
                {"id":11,"name":"TEST-types","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/11"}""");
        forge.stubFor(get(urlPathEqualTo(repo + "/commits/" + HEAD + "/status")).willReturn(okJson("{\"statuses\":[]}")));
        forge.stubFor(get(urlEqualTo(repo + "/actions/jobs/11/logs")).willReturn(ok(log)));
        forge.stubFor(get(urlEqualTo(repo + "/actions/jobs/11")).willReturn(okJson("""
                {"id":11,"run_id":1,"run_attempt":1,"head_sha":"%s","status":"completed","conclusion":"failure"}
                """.formatted(HEAD))));
        forge.stubFor(get(urlEqualTo(repo + "/actions/runs/1")).willReturn(okJson("""
                {"id":1,"status":"%s"}
                """.formatted(status))));
        forge.stubFor(post(urlEqualTo(again())).willReturn(aResponse().withStatus(201).withBody("{}")));
        return id;
    }

    private String failedDownload() throws Exception { return failedDownload("completed", "exit code 1"); }

    private void theForgeHadTimeToAnswer(String id) throws Exception {
        execute("UPDATE work_check_rerun SET asked_at=now()-interval '10 minutes' WHERE work_item_id=?", id);
    }

    private void runsAgain(String id) {
        assertEquals("active", store.load(id).workflowStatus());
        assertEquals(WorkCheckReruns.RUNNING, store.load(id).reason());
    }

    @Test void theChecksRunAgainTwiceBeforeAPersonIsAsked() throws Exception {
        String id = failedDownload();
        observer.advance(id);
        runsAgain(id);
        sent(1);
        observer.advance(id);
        sent(1);

        theForgeHadTimeToAnswer(id);
        observer.advance(id);
        runsAgain(id);
        sent(2);

        theForgeHadTimeToAnswer(id);
        observer.advance(id);
        handedAtReview(id, "review_fix_checks_unlocated", HEAD);
        sent(2);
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
    }

    @Test void aLostAnswerCountsAsATry() throws Exception {
        String id = failedDownload();
        forge.stubFor(post(urlEqualTo(again())).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
        observer.advance(id);
        runsAgain(id);
        assertEquals(1, count("SELECT count(*) FROM work_check_rerun WHERE work_item_id=? AND state='asked'", id));
    }

    @Test void aRunWithOtherJobsAtWorkIsStartedAgainAfterThem() throws Exception {
        String id = failedDownload("in_progress", "exit code 1");
        int facts = store.history(id).size();
        observer.advance(id);
        assertEquals(facts, store.history(id).size());
        sent(0);
    }

    @Test void aCheckThatNamesAPlaceIsRepairedAndNotRunAgain() throws Exception {
        String id = failedDownload("completed", "src/Main.ts:7 error TS9999: wrong type");
        observer.advance(id);
        assertNotNull(dispatchedFix());
        sent(0);
        assertEquals(0, count("SELECT count(*) FROM work_check_rerun WHERE work_item_id=?", id));
    }
}
