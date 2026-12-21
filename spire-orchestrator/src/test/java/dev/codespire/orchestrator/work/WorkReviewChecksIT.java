package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewChecksIT extends WorkReviewFixFixture {
    @Inject WorkReviewChecks checks;
    @Inject WorkClock clock;

    @Test void encryptedCheckBatchReachesTheActualBuildCommand() throws Exception {
        String id = delivered(61);
        String commit = "/repos/" + scope + "/commits/" + HEAD;
        forge.stubFor(get(urlPathEqualTo(commit + "/check-runs"))
                .withHeader("Authorization", equalTo("Bearer TEST-reviewer-secret")).willReturn(okJson("""
                {"check_runs":[
                  {"name":"TEST-types","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                   "details_url":"https://example.invalid/actions/runs/1/job/11"},
                  {"name":"TEST-unit","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                   "details_url":"https://example.invalid/actions/runs/1/job/12"},
                  {"name":"TEST-passing","status":"completed","conclusion":"success"},
                  {"name":"TEST-retried","status":"completed","conclusion":"success"},
                  {"name":"TEST-retried","status":"completed","conclusion":"failure"}]}
                """)));
        forge.stubFor(get(urlPathEqualTo(commit + "/status")).willReturn(okJson("""
                {"statuses":[{"context":"TEST-legacy","state":"error"}]}
                """)));
        String jobs = "/repos/" + scope + "/actions/jobs/";
        forge.stubFor(get(urlEqualTo(jobs + "11/logs")).willReturn(ok("src/Main.ts:7 error TS9999: wrong type TEST-reviewer-secret")));
        forge.stubFor(get(urlEqualTo(jobs + "12/logs")).willReturn(ok("PriceTest > roundsUp FAILED")));
        var evidence = checks.read(store.load(id));
        assertEquals(WorkReviewChecks.Outcome.READY, evidence.outcome());
        // Seed a request directly. This exercises the production reader, storage and dispatcher without a skip trigger.
        transitions.underLock(id, (c, history, item) -> {
            var fix = item.progress().attemptId();
            reviewFixes.insert(c, new WorkReviewFixRows.Row(fix, item, "TEST-review", HEAD, "fixing",
                    null, null, evidence.targets(), false, "checks"));
            var requested = WorkReviewFixLifecycle.requested(item);
            store.appendDecision(c, history, requested, "review-fix:" + fix);
            var next = transitions.enterPrepared(c, store.history(id), requested, false, clock.now(),
                    WorkItemLifecycle.EntryMode.REVIEW_FIX, WorkArtifacts.Evidence.absent());
            transitions.decide(c, new WorkItemTransitions.Decision(store.history(id), next, "review-fix-transition:" + fix));
            return null;
        });
        assertFalse(batchColumn(id, 1, "encode(targets,'escape')").contains("TS9999"));
        assertNull(batchColumn(id, 1, "note"));
        assertFalse(store.history(id).toString().contains("TS9999"));
        assertFalse(fixResource.get(id).toString().contains("TS9999"));
        var run = dispatchedFix().execution();
        assertEquals(HEAD, run.baseCommit());
        String prompt = run.prompt();
        assertTrue(prompt.contains("TEST-types\nsrc/Main.ts:7 error TS9999: wrong type"));
        assertTrue(prompt.contains("TEST-unit\nPriceTest > roundsUp FAILED"));
        assertTrue(prompt.contains("TEST-legacy\n" + CheckDiagnostics.UNAVAILABLE));
        assertTrue(prompt.contains("LEFT T<n>:"));
        assertFalse(prompt.contains("TEST-passing"));
        assertFalse(prompt.contains("TEST-retried"));
        assertFalse(prompt.contains("TEST-reviewer-secret"));
        assertFalse(prompt.contains(WorkReviewFixPrompt.TARGETS_LABEL));
    }
}
