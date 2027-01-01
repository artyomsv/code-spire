package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewRecheckRerunIT extends WorkReviewRecheckFixture {
    private String actions() { return "/repos/" + scope + "/actions/"; }

    private String rerunAfterRecheck() throws Exception {
        String id = delivered(61);
        noCheckpoint(id);
        eligiblePair();
        forge.resetRequests();
        resumeReview(id).statusCode(200);
        observer.advance(id);
        waiting(id);
        assertGateBeforeJobs();
        assertEquals(List.of("1"), claim(id).runIds());
        theForgeHadTimeToAnswer(id);
        return id;
    }

    private WorkCheckReruns.Claim claim(String id) {
        List<WorkCheckReruns.Claim> claims = reruns.of(store.load(id)).claims();
        assertEquals(1, claims.size());
        return claims.getFirst();
    }

    private void assertGateBeforeJobs() {
        // WireMock returns the newest request first.
        List<String> paths = forge.getAllServeEvents().reversed().stream()
                .map(event -> event.getRequest().getUrl().split("[?]")[0]).toList();
        int gate = paths.indexOf("/repos/" + scope + "/commits/" + HEAD + "/check-runs");
        assertTrue(gate >= 0, paths::toString);
        for (int job : List.of(11, 12)) {
            int read = paths.indexOf(actions() + "jobs/" + job);
            assertTrue(gate < read && read < paths.indexOf(again()), paths::toString);
        }
    }

    private void waiting(String id) throws Exception {
        runsAgain(id);
        forge.verify(0, getRequestedFor(urlPathMatching(actions() + "jobs/.*/logs")));
        noReplacement(id);
    }

    private void noReplacement(String id) throws Exception {
        dispatcher.drain();
        assertEquals(2, heldCommands.size());
        assertEquals(2, count("SELECT count(*) FROM work_run_effect WHERE work_item_id=?", id));
        assertEquals(1, store.load(id).progress().repairs());
        List<WorkReviewFixResource.Round> rounds = fixResource.get(id).rounds();
        assertEquals(1, rounds.size());
        assertFalse(rounds.getFirst().superseded());
        assertEquals("review_fix_checks_left", rounds.getFirst().reason());
        sent(1);
    }

    private void settledFailure() {
        forge.stubFor(get(urlEqualTo(actions() + "runs/1")).willReturn(okJson("""
                {"id":1,"run_attempt":2,"status":"completed","conclusion":"failure"}""")));
    }

    @Test void theNewAttemptOfTheRemainingJobAloneDeterminesThePrompt() throws Exception {
        String id = rerunAfterRecheck();
        forge.stubFor(get(urlEqualTo(actions() + "runs/1")).willReturn(okJson("""
                {"id":1,"run_attempt":2,"status":"in_progress"}""")));
        freshObserver().advance(id);
        waiting(id);
        settledFailure();
        freshObserver().advance(id);
        waiting(id); // The gate still lists jobs from attempt one.

        onlyUnitStillFails();
        String prompt = replacement(id).execution().prompt();
        forge.verify(getRequestedFor(urlEqualTo(actions() + "jobs/22/logs")));
        forge.verify(0, getRequestedFor(urlPathMatching(actions() + "jobs/1[12]/logs")));
        assertEquals("1", batchColumn(id, 2, "target_count"));
        assertTrue(prompt.contains("TEST-unit\nPriceTest FAILED"), prompt);
        assertFalse(prompt.contains("TEST-types"));
        assertFalse(prompt.contains("TEST-optional"));
        assertFalse(prompt.contains("WorkGateChannelsIT"));
        assertFalse(prompt.contains("TEST no location"));
    }

    @Test void aRoundSpentBeforeTheFailedRepairStillCountsWhenTheSameChecksNeedWork() throws Exception {
        String id = delivered(61);
        noCheckpointAfterRerun(id);
        WorkCheckReruns.Claim spent = claim(id);
        forge.resetRequests();
        limit.set(16); // Read exactly the same tail as the first repair.
        resumeReview(id).statusCode(200);
        WorkItemEvent current = store.load(id);
        assertNotEquals(spent.attempt(), current.progress().attemptId());
        assertEquals(spent, claim(id));
        assertEquals(1, count("""
                SELECT count(*) FROM work_check_rerun WHERE work_item_id=? AND repository_id=?
                 AND pr_number=? AND head_commit=? AND attempt_id=?
                """, id, current.repositoryId(), current.progress().execution().pullRequest().number(), HEAD, spent.attempt()));
        freshObserver().advance(id);
        sent(0);
        for (int job : List.of(11, 12))
            forge.verify(getRequestedFor(urlEqualTo(actions() + "jobs/" + job + "/logs")));
        assertEquals(HEAD, dispatchedFix().execution().baseCommit());
        List<WorkReviewFixRows.Batch> rounds = reviewFixes.list(id, current.generation());
        assertEquals(2, rounds.size());
        assertTrue(rounds.getFirst().superseded());
        assertEquals(rounds.getFirst().targets(), rounds.getLast().targets());
        assertEquals(2, store.load(id).progress().repairs());
    }

    private RunCommand.ExecuteWorkRun replacement(String id) {
        freshObserver().advance(id);
        observer.advance(id);
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        assertEquals(HEAD, fix.execution().baseCommit());
        assertEquals(2, store.load(id).progress().repairs());
        assertEquals(2, fixResource.get(id).rounds().size());
        assertTrue(fixResource.get(id).rounds().getFirst().superseded());
        sent(1);
        return fix;
    }

    @Test void passingChecksRestartTheSkippedReviewOnce() throws Exception {
        String id = rerunAfterRecheck();
        List<String> started = startedReviews();
        reviewerAccount(Optional.of("TEST-packed"));
        forge.stubFor(get(urlEqualTo(actions() + "runs/1")).willReturn(okJson("""
                {"id":1,"run_attempt":2,"status":"completed","conclusion":"success"}""")));
        checkRuns(HEAD, """
                {"id":21,"name":"TEST-types","status":"completed","conclusion":"success"},
                {"id":22,"name":"TEST-unit","status":"completed","conclusion":"success"}""");
        observer.advance(id);
        observer.advance(id);
        assertEquals(List.of(HEAD), started);
        assertEquals("active", store.load(id).workflowStatus());
        assertEquals("review", store.load(id).phase());
        forge.verify(0, getRequestedFor(urlPathMatching(actions() + "jobs/.*/logs")));
        noReplacement(id);
    }

    @ParameterizedTest
    @ValueSource(strings = {"review_fix_checks_external", "review_fix_checks_insufficient"})
    void theOldSummaryCannotReplaceMissingCodeEvidence(String reason) throws Exception {
        String id = rerunAfterRecheck();
        settledFailure();
        onlyUnitStillFails();
        String log = actions() + "jobs/22/logs";
        forge.stubFor(get(urlEqualTo(log)).willReturn("review_fix_checks_external".equals(reason)
                ? ok("Could not download Gradle plugin TEST-private: connection timed out")
                : aResponse().withStatus(502)));
        freshObserver().advance(id);
        forge.verify(getRequestedFor(urlEqualTo(log)));
        handedAtReview(id, reason, HEAD);
        observer.advance(id);
        noReplacement(id);
    }
}
