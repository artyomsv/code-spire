package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkCheckExternalIT extends WorkCheckRerunFixture {
    private static final String TIMEOUT = "Could not download Gradle plugin TEST-private: connection timed out";
    private static final String EXTERNAL = "review_fix_checks_external";
    @Inject WorkCheckHandoffs handoffs;
    @Inject WorkPullRequestWatch watch;

    @Test void sameHeadRecheckReadsAgainWithoutBuyingAnotherRerunOrRepair() throws Exception {
        String id = failedDownload("completed", TIMEOUT);
        observer.advance(id);
        runsAgain(id);
        theForgeHadTimeToAnswer(id);
        handoff(id, HEAD, 0);
        assertTrue(WorkReviewRecheckHistory.candidate(store.load(id)));
        assertTrue(fixResource.get(id).stoppable());
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        assertTrue(handoffs.find(store.load(id)).isEmpty(), "the earlier notice belongs to another attempt");
        handoff(id, HEAD, 0);
        sent(1);
        assertEquals(2, count("SELECT count(*) FROM work_check_handoff WHERE work_item_id=?", id));
        assertEquals(0, count("""
                SELECT count(*) FROM work_check_handoff WHERE work_item_id=?
                  AND encode(checks,'escape') ~ 'TEST-types|DEPENDENCY_TRANSFER|TEST-private'
                """, id));
    }

    @Test void recoveredServiceTestLeavesOnlyTheDownloadOnTheNewJobAttempt() throws Exception {
        String id = rerunningPair(TIMEOUT);
        String actions = "/repos/" + scope + "/actions/";
        forge.stubFor(get(urlEqualTo(actions + "runs/1")).willReturn(okJson("""
                {"id":1,"run_attempt":2,"status":"completed","conclusion":"failure"}""")));
        checkRuns(HEAD, """
                {"id":21,"name":"TEST-types","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/21"},
                {"id":22,"name":"TEST-unit","status":"completed","conclusion":"success","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/22"}""");
        forge.stubFor(get(urlEqualTo(actions + "jobs/21")).willReturn(okJson("""
                {"id":21,"run_id":1,"run_attempt":2,"head_sha":"%s","status":"completed","conclusion":"failure"}
                """.formatted(HEAD))));
        forge.stubFor(get(urlEqualTo(actions + "jobs/21/logs")).willReturn(ok(TIMEOUT)));
        handoff(id, HEAD, 0);
        sent(1);
        forge.verify(0, getRequestedFor(urlEqualTo(actions + "jobs/12/logs")));
    }

    @Test void aRepairPushGetsOneNewRerunAndItsFailedCiEndsTheExistingRound() throws Exception {
        String id = failedDownload("completed", "ServiceTest > request FAILED");
        observer.advance(id);
        runsAgain(id);
        theForgeHadTimeToAnswer(id);
        observer.advance(id);
        var fix = dispatchedFix();
        pushed(id, fix, built(id, fix, FIXED));
        observer.advance(id);
        failedDownloadOn(id, "completed", TIMEOUT);
        observer.advance(id);
        runsAgain(id);
        theForgeHadTimeToAnswer(id);
        handoff(id, FIXED, 1);
        assertEquals("ci_failed", batchColumn(id, 1, "state"));
        assertEquals(FIXED, batchColumn(id, 1, "fixed_head"));
        sent(2);
    }

    @Test void disabledRerunsStillAllowACurrentDiagnosis() throws Exception {
        String id = failedDownload("completed", TIMEOUT);
        skippedReviewsStay();
        handoff(id, HEAD, 0);
        sent(0);
    }

    private void handoff(String id, String head, int repairs) throws Exception {
        var before = store.load(id).progress();
        int commands = heldCommands.size(), pushes = publications.size();
        freshObserver().advance(id);
        handedAtReview(id, EXTERNAL, head);
        int revision = store.history(id).size();
        for (int i = 0; i < 2; i++) {
            observer.advance(id);
            watch.check();
            dispatcher.drain();
        }
        assertEquals(revision, store.history(id).size());
        assertEquals(before.finish(0, 0, 0), store.load(id).progress());
        assertEquals(repairs, store.load(id).progress().repairs());
        assertEquals(repairs, fixResource.get(id).rounds().size());
        assertEquals(commands, heldCommands.size());
        assertEquals(pushes, publications.size());
        assertEquals(List.of(new WorkCheckHandoffs.Check(1, "TEST-types", CheckCause.DEPENDENCY_TRANSFER)),
                handoffs.find(store.load(id)));
        assertFalse(store.history(id).toString().contains("TEST-private"));
    }
}
