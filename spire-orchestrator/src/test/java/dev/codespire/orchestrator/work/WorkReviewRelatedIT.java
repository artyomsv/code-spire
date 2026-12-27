package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewRelatedIT extends WorkReviewChecksFixture {
    private String job(int job, int check, int run) {
        return """
                {"id":%d,"run_id":%d,"run_attempt":1,"head_sha":"%s","name":"%s",
                 "status":"completed","conclusion":"failure","check_run_url":"%s/repos/%s/check-runs/%d"}
                """.formatted(job, run, HEAD, job == 11 ? "TEST-types" : "TEST-unit (TEST-computed)", forge.baseUrl(), scope, check);
    }

    private String summaryFailure(int run) throws Exception {
        String id = delivered(61);
        failedChecks(id);
        requires("TEST-types");
        checkRuns(HEAD, """
                {"id":11,"name":"TEST-types","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/11"},
                {"id":112,"name":"TEST-unit","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/12"}""");
        String repo = "/repos/" + scope;
        forge.stubFor(get(urlEqualTo(repo + "/actions/jobs/11/logs")).willReturn(ok("Process completed with exit code 1")));
        forge.stubFor(get(urlEqualTo(repo + "/check-runs/11"))
                .withHeader("Authorization", equalTo("Bearer TEST-reviewer-secret")).willReturn(okJson("""
                {"id":11,"head_sha":"%s","app":{"slug":"github-actions"},"status":"completed","conclusion":"failure"}
                """.formatted(HEAD))));
        String original = job(11, 11, 1);
        forge.stubFor(get(urlEqualTo(repo + "/actions/jobs/11")).willReturn(okJson(original)));
        String sibling = job(12, 112, run);
        forge.stubFor(get(urlPathEqualTo(repo + "/actions/runs/1/jobs")).willReturn(okJson("""
                {"total_count":2,"jobs":[%s,%s]}
                """.formatted(original, sibling))));
        return id;
    }

    @Test void oneEncryptedSummaryTargetUsesTheOptionalJobsExactHandles() throws Exception {
        String id = summaryFailure(1);
        String repo = "/repos/" + scope;
        forge.stubFor(get(urlEqualTo(repo + "/git/trees/" + HEAD + "?recursive=1"))
                .withHeader("Authorization", equalTo("Bearer TEST-reviewer-secret")).willReturn(okJson("""
                {"truncated":false,"tree":[{"type":"blob","path":"src/test/WorkGateChannelsIT.java"}]}
                """)));
        forge.stubFor(get(urlEqualTo(repo + "/actions/jobs/12/logs")).willReturn(ok(
                "WorkGateChannelsIT > example FAILED\nAssertionError: TEST-private-value TEST-reviewer-secret")));
        observer.advance(id);
        observer.advance(id);
        assertEquals("1", batchColumn(id, 1, "target_count"));
        assertEquals(1, fixResource.get(id).rounds().size());
        assertFalse(batchColumn(id, 1, "encode(targets,'escape')").contains("WorkGateChannelsIT"));
        assertFalse(store.history(id).toString().contains("WorkGateChannelsIT"));
        assertFalse(fixResource.get(id).toString().contains("WorkGateChannelsIT"));
        String prompt = dispatchedFix().execution().prompt();
        assertTrue(prompt.contains("T1 [blocking check]"));
        assertTrue(prompt.contains("TEST-types\nFailed job in the same run: TEST-unit\nWorkGateChannelsIT FAILED"));
        assertFalse(prompt.contains("T2 [blocking check]"));
        assertFalse(prompt.contains("TEST-computed"));
        assertFalse(prompt.contains("example FAILED"));
        assertFalse(prompt.contains("TEST-private-value"));
        assertFalse(prompt.contains("TEST-reviewer-secret"));
        forge.verify(1, getRequestedFor(urlEqualTo(repo + "/actions/jobs/12/logs")));
        forge.verify(1, getRequestedFor(urlPathEqualTo(repo + "/check-runs/112/annotations")));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void genericOnlyOrUnverifiedEvidenceHandsOverWithoutDispatch(boolean foreign) throws Exception {
        String id = summaryFailure(foreign ? 2 : 1);
        String repo = "/repos/" + scope;
        forge.stubFor(get(urlEqualTo(repo + "/actions/jobs/12/logs")).willReturn(ok("exit code 1")));
        observer.advance(id);
        handedAtReview(id, foreign ? "review_fix_checks_insufficient" : "review_fix_checks_unlocated", HEAD);
        dispatcher.drain();
        assertEquals(1, heldCommands.size());
        forge.verify(foreign ? 0 : 1, getRequestedFor(urlEqualTo(repo + "/actions/jobs/12/logs")));
        forge.verify(foreign ? 0 : 1, getRequestedFor(urlPathEqualTo(repo + "/check-runs/112/annotations")));
    }
}
