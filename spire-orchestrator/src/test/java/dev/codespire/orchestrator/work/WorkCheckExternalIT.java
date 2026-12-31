package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
        assertNull(fixResource.get(id).handoff());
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

    private RunCommand.ExecuteWorkRun mixedRepair(String id) throws Exception {
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        forge.stubFor(post(urlEqualTo(again())).willReturn(aResponse().withStatus(201).withBody("{}")));
        for (int attempt = 1; attempt <= 2; attempt++) {
            failedShardsWithReadableJobs(attempt);
            String jobs = "/repos/" + scope + "/actions/jobs/" + attempt;
            forge.stubFor(get(urlEqualTo(jobs + "2/logs")).willReturn(ok("ServiceTest > request FAILED")));
            forge.stubFor(get(urlEqualTo(jobs + "3/logs")).willReturn(ok(TIMEOUT)));
            freshObserver().advance(id);
            if (attempt == 1) {
                runsAgain(id);
                assertEquals(0, store.load(id).progress().repairs());
                theForgeHadTimeToAnswer(id);
            }
        }
        sent(1);
        var fix = dispatchedFix();
        assertTrue(fix.execution().prompt().contains("ServiceTest FAILED"));
        assertFalse(fix.execution().prompt().contains("TEST-types"));
        var batch = reviewFixes.list(id, store.load(id).generation()).getFirst();
        assertEquals(List.of(CheckCause.CODE, CheckCause.DEPENDENCY_TRANSFER),
                batch.targets().stream().map(WorkReviewFixPrompt.Target::cause).toList());
        return fix;
    }

    private RunResult.RunWorkReady correction(RunCommand.ExecuteWorkRun fix, StepSummary summary) {
        return new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of("TEST-file"), Map.of("INPUT", 7L), 9)
                .withStepSummary(summary);
    }

    private static final StepSummary ONLY_TIMEOUT = new StepSummary(List.of(), List.of(), List.of("LEFT T2: TEST-private"));

    @Test void mixedRepairPublishesOnceAndTheNewHeadMustPassItsOwnGate() throws Exception {
        String id = delivered(61);
        WorkProgress before = store.load(id).progress();
        int checks = verifies.size(), pushes = publications.size();
        RunCommand.ExecuteWorkRun fix = mixedRepair(id);
        RunResult.RunWorkReady ready = correction(fix, ONLY_TIMEOUT);
        long afterBuild = before.wallSeconds() + ready.activeWallSeconds();
        WorkReviewFixResource.Round verifying = verifyBuild(id, ready, afterBuild, pushes);
        String encrypted = batchColumn(id, 1, "encode(left_targets,'hex')");
        assertNotNull(encrypted);
        publishCorrection(id, fix);
        assertEquals(checks + 1, verifies.size());
        assertEquals(pushes + 1, publications.size());
        assertEquals(before.calls() + 1, store.load(id).progress().calls());
        // verifyPassed reports one millisecond per command, rounded up to one second in total.
        assertEquals(afterBuild + 1, store.load(id).progress().wallSeconds());
        assertEquals("review", store.load(id).phase());
        assertFreshGateAndHistory(id, verifying, encrypted);
        assertEquals(pushes + 1, publications.size());
    }

    private WorkReviewFixResource.Round verifyBuild(String id, RunResult.RunWorkReady ready, long afterBuild, int pushes) throws Exception {
        saga.on(ready);
        saga.on(ready);
        assertEquals("verify", store.load(id).phase());
        assertEquals(afterBuild, store.load(id).progress().wallSeconds());
        assertEquals(pushes, publications.size());
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", ready.runId()));
        WorkReviewFixResource.Round verifying = fixResource.get(id).rounds().getFirst();
        assertNull(verifying.waitingHead());
        assertEquals(2, verifying.outstanding().getFirst().number());
        assertEquals(CheckCause.DEPENDENCY_TRANSFER.explanation(), verifying.outstanding().getFirst().explanation());
        assertFalse(mapper.writeValueAsString(verifying).contains("TEST-private"));
        return verifying;
    }

    private void publishCorrection(String id, RunCommand.ExecuteWorkRun fix) throws Exception {
        UUID attempt = verifyPassed(id);
        RunCommand.PublishWorkRun permit = pushed(id, fix, attempt);
        assertEquals(HEAD, permit.permit().expectedRemoteHead());
        assertEquals(FIXED, permit.permit().head());
        saga.on(new RunResult.RunFinished(fix.runId(), "refs/heads/" + fix.execution().branch(),
                List.of("TEST-file"), List.of(), Map.of("INPUT", 7L), false, List.of()));
        delivery.advance(attempt);
    }

    private void assertFreshGateAndHistory(String id, WorkReviewFixResource.Round verifying, String encrypted) throws Exception {
        WorkReviewFixResource.Round published = fixResource.get(id).rounds().getFirst();
        assertEquals(HEAD, published.reviewedHead());
        assertEquals(FIXED, published.waitingHead());
        assertEquals(verifying.outstanding(), published.outstanding());
        observer.advance(id);
        failedDownloadOn(id, "completed", TIMEOUT);
        observer.advance(id);
        runsAgain(id);
        theForgeHadTimeToAnswer(id);
        handoff(id, FIXED, 1);
        sent(2);
        assertEquals("ci_failed", batchColumn(id, 1, "state"));
        assertEquals(FIXED, batchColumn(id, 1, "fixed_head"));
        WorkReviewFixResource.Round historical = fixResource.get(id).rounds().getFirst();
        assertEquals(published.outstanding(), historical.outstanding());
        assertNull(historical.waitingHead());
        assertEquals(encrypted, batchColumn(id, 1, "encode(left_targets,'hex')"));
        assertEquals(List.of(new WorkReviewFixPrompt.Left(2, "TEST-private")),
                reviewFixes.list(id, store.load(id).generation()).getFirst().left());
    }

    @Test void anotherCommitWithoutChangedFilesCannotExcuseTheTimeout() throws Exception {
        String id = delivered(61);
        var fix = mixedRepair(id);
        int pushes = publications.size();
        saga.on(new RunResult.RunWorkReady(fix.runId(), fix.work(), FIXED, List.of(), Map.of("INPUT", 7L), 9)
                .withStepSummary(ONLY_TIMEOUT));
        handedAtReview(id, "review_fix_checks_left", HEAD);
        assertEquals(pushes, publications.size());
    }

    @Test void failedVerificationStillStopsTheMixedCorrection() throws Exception {
        String id = delivered(61);
        int pushes = publications.size();
        var fix = mixedRepair(id);
        saga.on(correction(fix, ONLY_TIMEOUT));
        verifier.drain();
        verifyResults.apply(failed(verifies.getLast()));
        assertEquals("verify_failed", store.load(id).reason());
        var gate = store.load(id).gate();
        assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-stop", false, null, "TEST-admin").status());
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals(pushes, publications.size());
    }

    @Test void resumingOnAnotherCommitCannotCarryTheOriginalDiagnosisForward() throws Exception {
        String id = delivered(61);
        int pushes = publications.size();
        var interrupted = mixedRepair(id);
        resumeFix(id, MOVED, interrupted);
        var retry = dispatchedFix();
        assertEquals(MOVED, retry.execution().baseCommit());
        saga.on(correction(retry, ONLY_TIMEOUT));
        handedAtReview(id, "review_fix_checks_left", HEAD);
        assertEquals(pushes, publications.size());
    }

    @Test void aMovedRemoteRefusesTheMixedCorrection() throws Exception {
        String id = delivered(61);
        var fix = mixedRepair(id);
        saga.on(correction(fix, ONLY_TIMEOUT));
        var attempt = verifyPassed(id);
        delivery.advance(attempt);
        assertEquals(HEAD, publications.getLast().permit().expectedRemoteHead());
        saga.on(new RunResult.RunFailed(fix.runId(), "NON_FAST_FORWARD", "TEST-moved", false, Map.of("INPUT", 7L), List.of()));
        delivery.advance(attempt);
        handedAtReview(id, "review_fix_publication_failed", HEAD);
        assertNull(batchColumn(id, 1, "fixed_head"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void aPartialReportOrALeftTestKeepsTheBuildHeld(boolean incomplete) throws Exception {
        String id = delivered(61);
        int checks = verifies.size(), pushes = publications.size();
        var fix = mixedRepair(id);
        var deviations = incomplete ? ONLY_TIMEOUT.deviations() : List.of("LEFT T2: timeout", "LEFT T1: test");
        var ready = correction(fix, new StepSummary(List.of(), List.of(), deviations, incomplete));
        saga.on(ready);
        saga.on(ready);
        handedAtReview(id, incomplete ? "review_fix_checks_unreported" : "review_fix_checks_left", HEAD);
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", fix.runId()));
        assertEquals(checks, verifies.size());
        assertEquals(pushes, publications.size());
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
        var view = fixResource.get(id);
        assertEquals(repairs, view.rounds().size());
        assertEquals(store.history(id).getLast().sequence(), view.sequence());
        assertEquals(head, view.handoff().head());
        assertEquals(List.of(new WorkReviewFixResource.Outstanding(1, "TEST-types", CheckCause.DEPENDENCY_TRANSFER,
                CheckCause.DEPENDENCY_TRANSFER.explanation())), view.handoff().checks());
        assertFalse(mapper.writeValueAsString(view).contains("TEST-private"));
        assertEquals(commands, heldCommands.size());
        assertEquals(pushes, publications.size());
        assertEquals(List.of(new WorkCheckHandoffs.Check(1, "TEST-types", CheckCause.DEPENDENCY_TRANSFER)),
                handoffs.find(store.load(id)));
        assertFalse(store.history(id).toString().contains("TEST-private"));
    }
}
