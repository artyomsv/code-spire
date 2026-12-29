package dev.codespire.orchestrator.work;

import com.github.tomakehurst.wiremock.http.Fault;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.port.CheckReruns;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.pipeline.CommandsEmitter;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** Failed checks that name no place in the code run again before the item goes to a person (artyomsv/code-spire#788). */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkCheckRerunIT extends WorkReviewChecksFixture {
    @Inject WorkCheckReruns reruns;
    @Inject AutomaticRestartSettings restarts;

    @AfterEach void restartsAsInstalled() throws Exception {
        execute("DELETE FROM app_setting WHERE key=?", AutomaticRestartSettings.KEY);
    }

    private void skippedReviewsStay() { restarts.set(new AutomaticRestart(false, true, 15, 24, 3)); }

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
                {"id":1,"run_attempt":1,"status":"%s","conclusion":"failure"}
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

    /** The checks ran again and pass; the setting's window for a skipped review is over, so only the factory looks. */
    private String passedAfterTheWindow() throws Exception {
        String id = failedDownload();
        observer.advance(id);
        theForgeHadTimeToAnswer(id);
        execute("UPDATE review_checks_wait SET waiting_since=now()-interval '9 days' WHERE review_id=?", review);
        checkRuns(HEAD, """
                {"id":12,"name":"TEST-types","status":"completed","conclusion":"success","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/12"}""");
        return id;
    }

    private void reviewerAccount(Optional<String> credential) {
        QuarkusMock.installMockForType(new WorkerCredentials() {
            @Override public Optional<String> packForReview(String reviewId) { return credential; }
        }, WorkerCredentials.class);
    }

    @Test void greenChecksStartTheReviewAfterItsWindowToo() throws Exception {
        String id = passedAfterTheWindow();
        List<ActionCommand> commands = new ArrayList<>();
        QuarkusMock.installMockForType(new CommandsEmitter() {
            @Override public void emit(ActionCommand command) { commands.add(command); }
        }, CommandsEmitter.class);
        reviewerAccount(Optional.of("TEST-packed"));
        observer.advance(id);
        assertEquals(List.of(HEAD), commands.stream().map(ActionCommand.FetchDiff.class::cast).map(ActionCommand.FetchDiff::commit).toList());
        assertEquals("active", store.load(id).workflowStatus());
        observer.advance(id);
        assertEquals(1, commands.size());
        assertEquals("active", store.load(id).workflowStatus());
        sent(1);
    }

    @Test void greenChecksWithoutAReviewerAccountGoToAPerson() throws Exception {
        String id = passedAfterTheWindow();
        reviewerAccount(Optional.empty());
        observer.advance(id);
        handedAtReview(id, "review_fix_checks_not_restarted", HEAD);
    }

    /** The base branch may have moved into a conflict meanwhile: there is still no review and no repair to wait for. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void greenChecksThatStartNoReviewGoToAPerson(boolean conflicting) throws Exception {
        String id = passedAfterTheWindow();
        if (conflicting) dirty(HEAD);
        skippedReviewsStay();
        observer.advance(id);
        handedAtReview(id, "review_fix_checks_not_restarted", HEAD);
        assertTrue(WorkReviewRecheckHistory.candidate(store.load(id)));
        assertTrue(fixResource.get(id).rounds().isEmpty());
        sent(1);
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
        for (int number = 1; number <= 2; number++) {
            executeWith("INSERT INTO work_check_rerun(attempt_id,try,work_item_id,head_commit,state) VALUES (?,?,?,?,'asked')",
                    item.progress().attemptId(), number, id, HEAD);
        }
        reruns.start(item, List.of(new CheckReruns.Run("1", 1)), 1);
        assertEquals(1, count("SELECT count(*) FROM work_check_rerun WHERE work_item_id=? AND try=1 AND state='started'", id));
        assertEquals(1, count("SELECT count(*) FROM work_check_rerun WHERE work_item_id=? AND try=2 AND state='asked'", id));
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
