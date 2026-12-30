package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;
import jakarta.inject.Inject;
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

    String again() { return "/repos/" + scope + "/actions/runs/1/rerun-failed-jobs"; }

    void sent(int times) { forge.verify(times, postRequestedFor(urlEqualTo(again()))); }

    /** One failed job of a run in {@code status}, whose log ends as a failed download does. */
    String failedDownload(String status, String log) throws Exception {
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
        forge.stubFor(get(urlEqualTo(repo + "/actions/runs/1/jobs?filter=latest&per_page=100")).willReturn(okJson("""
                {"total_count":1,"jobs":[{"id":11,"conclusion":"failure"}]}""")));
        forge.stubFor(post(urlEqualTo(again())).willReturn(aResponse().withStatus(201).withBody("{}")));
        return id;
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
}
