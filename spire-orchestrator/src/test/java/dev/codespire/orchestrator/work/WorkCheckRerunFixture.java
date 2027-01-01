package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.orchestrator.pipeline.CommandsEmitter;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;
import io.quarkus.test.junit.QuarkusMock;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** An item whose failed check ended as a failed download does, on the fixture's WireMock GitHub. */
abstract class WorkCheckRerunFixture extends WorkReviewChecksFixture {
    @Inject WorkCheckReruns reruns;
    @Inject AutomaticRestartSettings restarts;

    @AfterEach void restartsAsInstalled() throws Exception {
        execute("DELETE FROM app_setting WHERE key=?", AutomaticRestartSettings.KEY);
    }

    void skippedReviewsStay() { restarts.set(new AutomaticRestart(false, true, 15, 24, 3)); }

    void reviewerAccount(Optional<String> credential) {
        QuarkusMock.installMockForType(new WorkerCredentials() {
            @Override public Optional<String> packForReview(String reviewId) { return credential; }
        }, WorkerCredentials.class);
    }

    /** The heads whose review was started. */
    List<String> startedReviews() {
        List<String> heads = new ArrayList<>();
        QuarkusMock.installMockForType(new CommandsEmitter() {
            @Override public void emit(ActionCommand command) { heads.add(((ActionCommand.FetchDiff) command).commit()); }
        }, CommandsEmitter.class);
        return heads;
    }

    String again() { return "/repos/" + scope + "/actions/runs/1/rerun-failed-jobs"; }

    void sent(int times) { forge.verify(times, postRequestedFor(urlEqualTo(again()))); }

    /** One failed job of a run in {@code status}, whose log ends as a failed download does. */
    String failedDownload(String status, String log) throws Exception {
        String id = delivered(61);
        failedDownloadOn(id, status, log);
        return id;
    }

    void failedDownloadOn(String id, String status, String log) throws Exception {
        String head = store.load(id).progress().execution().head();
        skipped(id, ChecksWaitStatus.CHECKS_FAILED);
        gateReads(head);
        String repo = "/repos/" + scope;
        checkRuns(head, """
                {"id":11,"name":"TEST-types","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/11"}""");
        forge.stubFor(get(urlPathEqualTo(repo + "/commits/" + head + "/status")).willReturn(okJson("{\"statuses\":[]}")));
        forge.stubFor(get(urlEqualTo(repo + "/actions/jobs/11/logs")).willReturn(ok(log)));
        workflow(head, status);
        forge.stubFor(get(urlEqualTo(repo + "/actions/runs/1/jobs?filter=latest&per_page=100")).willReturn(okJson("""
                {"total_count":1,"jobs":[{"id":11,"conclusion":"failure"}]}""")));
    }

    private void workflow(String head, String status) {
        String repo = "/repos/" + scope;
        forge.stubFor(get(urlEqualTo(repo + "/actions/jobs/11")).willReturn(okJson("""
                {"id":11,"run_id":1,"run_attempt":1,"head_sha":"%s","status":"completed","conclusion":"failure"}
                """.formatted(head))));
        forge.stubFor(get(urlEqualTo(repo + "/actions/runs/1")).willReturn(okJson("""
                {"id":1,"run_attempt":1,"status":"%s","conclusion":"failure"}
                """.formatted(status))));
        forge.stubFor(post(urlEqualTo(again())).willReturn(aResponse().withStatus(201).withBody("{}")));
    }

    String failedDownload() throws Exception { return failedDownload("completed", "exit code 1"); }

    void theForgeHadTimeToAnswer(String id) throws Exception {
        execute("UPDATE work_check_rerun SET asked_at=now()-interval '10 minutes' WHERE work_item_id=?", id);
    }

    void legacy(UUID attempt, String id) throws Exception {
        executeWith("""
                INSERT INTO work_check_rerun(attempt_id,try,work_item_id,head_commit,state)
                SELECT ?,n,?,?,'asked' FROM generate_series(1,2) n
                """, attempt, id, HEAD);
    }

    void runsAgain(String id) {
        assertEquals("active", store.load(id).workflowStatus());
        assertEquals(WorkCheckReruns.RUNNING, store.load(id).reason());
    }

    String rerunningPair() throws Exception {
        return rerunningPair("src/Main.ts:7 error TS9999: wrong type");
    }

    String rerunningPair(String firstLog) throws Exception {
        String id = failedDownload("completed", firstLog);
        String actions = "/repos/" + scope + "/actions/";
        checkRuns(HEAD, """
                {"id":11,"name":"TEST-types","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/11"},
                {"id":12,"name":"TEST-unit","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/12"}""");
        forge.stubFor(get(urlEqualTo(actions + "jobs/12/logs")).willReturn(ok("OldTest > old FAILED")));
        secondJob();
        observer.advance(id);
        runsAgain(id);
        theForgeHadTimeToAnswer(id);
        forge.stubFor(get(urlEqualTo(actions + "runs/1")).willReturn(okJson("""
                {"id":1,"run_attempt":2,"status":"in_progress"}""")));
        return id;
    }

    /** Make both failed jobs on the gate eligible for one workflow rerun. */
    void eligiblePair() {
        workflow(HEAD, "completed");
        secondJob();
    }

    private void secondJob() {
        String actions = "/repos/" + scope + "/actions/";
        forge.stubFor(get(urlEqualTo(actions + "jobs/12")).willReturn(okJson("""
                {"id":12,"run_id":1,"run_attempt":1,"head_sha":"%s","status":"completed","conclusion":"failure"}
                """.formatted(HEAD))));
        forge.stubFor(get(urlPathEqualTo(actions + "runs/1/jobs")).willReturn(okJson("""
                {"total_count":2,"jobs":[{"id":11,"conclusion":"failure"},{"id":12,"conclusion":"failure"}]}""")));
    }

    void onlyUnitStillFails() {
        String actions = "/repos/" + scope + "/actions/";
        requires("TEST-types", "TEST-unit");
        checkRuns(HEAD, """
                {"id":21,"name":"TEST-types","status":"completed","conclusion":"success","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/21"},
                {"id":22,"name":"TEST-unit","status":"completed","conclusion":"failure","app":{"slug":"github-actions"},
                 "details_url":"https://example.invalid/actions/runs/1/job/22"},
                {"id":23,"name":"TEST-optional","status":"completed","conclusion":"failure"}""");
        forge.stubFor(get(urlEqualTo(actions + "jobs/22")).willReturn(okJson("""
                {"id":22,"run_id":1,"run_attempt":2,"head_sha":"%s","status":"completed","conclusion":"failure"}
                """.formatted(HEAD))));
        forge.stubFor(get(urlEqualTo(actions + "jobs/22/logs")).willReturn(ok("PriceTest > roundsUp FAILED")));
    }
}
