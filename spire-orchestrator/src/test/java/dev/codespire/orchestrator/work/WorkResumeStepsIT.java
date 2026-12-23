package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.orchestrator.provider.ProviderInput;
import dev.codespire.orchestrator.repository.RepositoryInput;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** A generated four-step item has already spent its entire build allowance at publication. */
@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = "spire-admin")
class WorkResumeStepsIT extends WorkStepsFixture {
    @Inject WorkItemControl control;
    @Inject WorkResumePreview previews;
    @Inject WorkReview observer;
    UUID reviewer;

    @Override @AfterEach void cleanWork() throws Exception {
        try { super.cleanWork(); }
        finally { if (reviewer != null) execute("DELETE FROM scm_provider WHERE id=?", reviewer); }
    }

    @Test void fourStepsNeverGoBackToPlanOnContinue() throws Exception {
        continueAt("4".repeat(40));
    }

    @Test void fourStepsSurviveAHumanPushAtTheBuildLimit() throws Exception {
        continueAt("5".repeat(40));
    }

    private void installReviewer() {
        reviewer = UUID.fromString(providers.create(new ProviderInput("TEST-reviewer-" + UUID.randomUUID(), "github",
                forge.baseUrl(), "bearer", null, "TEST-secret", "TEST-reviewer", true, List.of(),
                "TEST-reviewer", null, "REVIEWER")).id());
        var repo = sources.get(source).orElseThrow().repository();
        repositories.update(repository, repositories.get(repository).orElseThrow().revision(),
                new RepositoryInput("github", forge.baseUrl(), repo.workspace(), repo.slug(), true, reviewer, account));
    }

    private WorkItemEvent deliveredPlan() throws Exception {
        installReviewer();
        relimit("autonomous", new WorkPolicyLimits(3600, 4, 20, 7200, 2_000_000, 40, Set.of("TEST-sensitive/**")));
        String id = building("autonomous", 286, 4);
        for (int step = 1; step <= 4; step++) passStep(id, Integer.toString(step).repeat(40), "TEST-step-" + step);
        var progress = store.load(id).progress();
        var pull = new PullRequestRef(901, "https://forge.example.test/TEST-pull/901", false);
        var delivered = progress.execution().delivered(pull);
        assertEquals(200, transitions.complete(id, new WorkItemTransitions.PhaseResult(
                progress.attemptId(), true, 0, 0, 0, true, delivered)).status());
        var before = store.load(id);
        assertEquals("review", before.phase());
        return before;
    }

    private String currentPullRequest(String branch, String head) {
        forge.stubFor(get(urlPathMatching("/repos/" + scope + "/branches/.+"))
                .willReturn(okJson(mapper.createObjectNode().put("name", branch)
                        .set("commit", mapper.createObjectNode().put("sha", head)).toString())));
        stubHead();
        QuarkusMock.installMockForType(new WorkLandReads() {
            @Override LandState readPullRequest(WorkItemEvent item, long number) {
                assertEquals(901, number);
                return new LandState("open", false, null, null, head, branch, "main", HEAD, true, "clean", null);
            }
        }, WorkLandReads.class);
        String requested = "/repos/" + scope + "/pulls/901/requested_reviewers";
        forge.stubFor(post(urlEqualTo(requested)).willReturn(aResponse().withStatus(201).withBody("{}")));
        return requested;
    }

    private void continueAt(String head) throws Exception {
        WorkItemEvent before = deliveredPlan();
        String id = before.workItemId();
        control.suspend(id, "scm", "TEST-takeover", "900123", head);
        String requested = currentPullRequest(before.control().branch(), head);
        WorkResumePreview.Preview preview = previews.preview(id);
        assertEquals(new ResumeBudget(4, 4, 0), preview.runs());
        var request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, preview.revision(), preview.binding(), "TEST-ready");
        var result = control.resume(id, "TEST-admin", request);
        assertEquals(200, result.status(), result.reason());
        observer.advance(id);
        observer.advance(id);
        forge.verify(1, postRequestedFor(urlEqualTo(requested)));
        forge.verify(0, patchRequestedFor(anyUrl()));
        var after = store.load(id);
        assertEquals("review", after.phase());
        assertEquals("active", after.workflowStatus());
        assertEquals(before.generation(), after.generation());
        assertEquals(before.draft(), after.draft());
        assertEquals(before.steps(), after.steps());
        assertEquals(4, after.steps().index());
        assertEquals(before.progress().execution().pullRequest(), after.progress().execution().pullRequest());
        assertEquals(before.control().branch(), after.control().branch());
        assertEquals(head, after.progress().execution().head());
        assertEquals("4".repeat(40), after.steps().chainRun().orElseThrow().execution().head());
        assertEquals(4, after.progress().runs());
        assertEquals(4, heldCommands.size());
        assertEquals(1, milestones(id, "OPERATOR_RESUMED"));
    }

    @Inject WorkRestartClosure closures;
    @Inject WorkLandTransitions land;
    @Inject WorkReviewFixRows fixes;

    private String pulls() { return "/repos/" + scope + "/pulls"; }

    private void publish(String id, int number) {
        var attempt = store.load(id).progress().attemptId();
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson("[]")));
        forge.stubFor(post(urlPathEqualTo(pulls())).willReturn(okJson("""
                {"number":%d,"html_url":"https://forge.example.test/TEST-pull/%d","draft":false}
                """.formatted(number, number))));
        delivery.advance(attempt);
        saga.on(new dev.codespire.contract.event.RunResult.RunFinished(last().runId(),
                "refs/heads/" + last().execution().branch(), List.of("TEST-task.txt"), List.of(),
                java.util.Map.of("INPUT", 1L), false, List.of()));
        delivery.advance(attempt);
        assertEquals(number, store.load(id).progress().execution().pullRequest().number());
    }

    private String suspended() throws Exception {
        installReviewer();
        capturePermits();
        String id = building("autonomous", 287, 1);
        passStep(id, "1".repeat(40), "TEST-delivered");
        publish(id, 901);
        control.suspend(id, "scm", "TEST-takeover", "900123", "5".repeat(40));
        String branch = store.load(id).control().branch();
        forge.stubFor(get(urlPathMatching("/repos/" + scope + "/branches/.+"))
                .willReturn(okJson(mapper.createObjectNode().put("name", branch)
                        .set("commit", mapper.createObjectNode().put("sha", "5".repeat(40))).toString())));
        stubHead();
        // The exact close reader must work even on a forge without a landing adapter.
        QuarkusMock.installMockForType(new WorkLandReads() {
            @Override LandState readPullRequest(WorkItemEvent item, long number) { return null; }
        }, WorkLandReads.class);
        exact(id, "open", "TEST-bot");
        return id;
    }

    private String pull(String id, String state, String owner) {
        return """
                {"number":901,"html_url":"https://forge.example.test/TEST-pull/901","state":"%s",
                 "merged":false,"merged_at":null,"user":{"id":"%s"},
                 "head":{"ref":"%s","sha":"%s","repo":{"full_name":"%s"}},
                 "base":{"ref":"main","repo":{"full_name":"%s"}}}
                """.formatted(state, owner, store.load(id).control().branch(), "5".repeat(40), scope, scope);
    }

    private void exact(String id, String state, String owner) {
        forge.stubFor(get(urlEqualTo(pulls() + "/901")).willReturn(okJson(pull(id, state, owner))));
    }

    private WorkItemControl.ResumeRequest restart(String id, ResumeOptions.Choice choice) {
        var preview = previews.preview(id);
        assertTrue(preview.choices().stream().anyMatch(o -> o.choice() == choice && o.isAvailable()), preview.toString());
        return new WorkItemControl.ResumeRequest(choice, preview.revision(), preview.binding(), "TEST-restart");
    }

    @Test void lostCloseResponseStillRebuildsOnADifferentBranchAndPullRequest() throws Exception {
        String id = suspended();
        var old = store.load(id);
        var request = restart(id, ResumeOptions.Choice.BACK_TO_PLAN);
        forge.stubFor(patch(urlEqualTo(pulls() + "/901")).inScenario(id).whenScenarioStateIs("Started")
                .willSetStateTo("closed").willReturn(aResponse().withStatus(502)));
        forge.stubFor(get(urlEqualTo(pulls() + "/901")).inScenario(id).whenScenarioStateIs("closed")
                .willReturn(okJson(pull(id, "closed", "TEST-bot"))));
        var result = control.resume(id, "TEST-admin", request);
        assertEquals(200, result.status(), result.reason());
        assertEquals(409, control.resume(id, "TEST-admin", request).status());
        var gate = store.load(id);
        assertEquals(old.generation() + 1, gate.generation());
        assertEquals("plan", gate.phase());
        assertEquals("OPEN", gate.gate().state());
        assertEquals(1, gate.progress().runs());
        assertNull(gate.progress().execution());
        assertEquals(0, gate.steps().index());
        assertEquals(1, count("SELECT count(*) FROM work_restart_close WHERE work_item_id=? AND state='applied'", id));
        assertEquals(409, land.closedByHuman(id, "TEST-late", 901).status());
        assertEquals(200, answer(id, true).status());
        dispatcher.drain();
        assertNotEquals(old.control().branch(), last().execution().branch());
        assertEquals(HEAD, last().execution().baseCommit());
        assertNull(last().execution().startFromRunId());
        forge.verify(1, postRequestedFor(urlEqualTo(pulls())));
        passStep(id, "7".repeat(40), "TEST-new");
        publish(id, 902);
        assertEquals(2, store.load(id).progress().runs());
        forge.verify(1, patchRequestedFor(urlEqualTo(pulls() + "/901")));
        forge.verify(0, deleteRequestedFor(anyUrl()));
    }

    @Test void failedCloseBlocksOtherChoicesUntilExactManualRecovery() throws Exception {
        String id = suspended();
        var request = restart(id, ResumeOptions.Choice.START_OVER);
        forge.stubFor(patch(urlEqualTo(pulls() + "/901")).willReturn(aResponse().withStatus(403)));
        assertEquals("restart_close_uncertain", control.resume(id, "TEST-admin", request).reason());
        assertEquals(409, control.resume(id, "TEST-admin", request).status());
        assertEquals(1, count("SELECT count(*) FROM work_restart_close WHERE work_item_id=? AND state='uncertain'", id));
        assertEquals("suspended", store.load(id).workflowStatus());
        assertTrue(previews.preview(id).choices().stream().noneMatch(ResumeOptions.Option::isAvailable));
        assertEquals(409, transitions.resume(id, request.expectedRevision(), true).status());
        assertEquals(200, land.closedByHuman(id, "TEST-close", 901).status());
        exact(id, "closed", "TEST-bot");
        var retry = restart(id, ResumeOptions.Choice.START_OVER);
        assertEquals(200, control.resume(id, "TEST-admin", retry).status());
        assertEquals("spec", store.load(id).phase());
        assertEquals(2, store.load(id).generation());
        assertNull(store.load(id).preparation());
        assertEquals(1, milestones(id, "OPERATOR_RESUMED"));
        forge.verify(1, patchRequestedFor(anyUrl()));
    }

    @Test void processLossAfterIntentOnlyAllowsReadingTheReservedTarget() throws Exception {
        String id = suspended();
        var request = restart(id, ResumeOptions.Choice.START_OVER);
        var checked = previews.observe(id);
        assertEquals(202, transitions.resumeControlled(id, new WorkResumeDecision("TEST-admin", request, checked)).status());
        String review = dev.codespire.contract.event.ReviewIds.reviewId(sources.get(source).orElseThrow().repository(), 901);
        assertTrue(fixes.fixingUnderLock(review));
        assertEquals(409, control.resume(id, "TEST-admin", request).status());
        exact(id, "closed", "TEST-other");
        assertTrue(previews.preview(id).choices().stream().noneMatch(ResumeOptions.Option::isAvailable));
        exact(id, "closed", "TEST-bot");
        assertFalse(previews.preview(id).choices().get(1).isAvailable());
        assertEquals(200, control.resume(id, "TEST-admin", restart(id, ResumeOptions.Choice.START_OVER)).status());
        assertFalse(fixes.fixingUnderLock(review));
        forge.verify(0, patchRequestedFor(anyUrl()));
    }

    @Test void anotherTakeoverAfterReservationFencesTheUnsentClose() throws Exception {
        String id = suspended();
        var request = restart(id, ResumeOptions.Choice.BACK_TO_PLAN);
        var checked = previews.observe(id);
        var reservation = transitions.resumeControlled(id, new WorkResumeDecision("TEST-admin", request, checked));
        assertEquals(202, reservation.status());
        control.suspend(id, "tracker", "TEST-another", "900123", null);
        closures.send(reservation.item(), checked, transitions);
        forge.verify(0, patchRequestedFor(anyUrl()));
        assertEquals("suspended", store.load(id).workflowStatus());
        assertEquals(0, milestones(id, "OPERATOR_RESUMED"));
    }

    @Test void aCompetingFixAndAnUnconfirmedMergeRefuseBeforeSend() throws Exception {
        String id = suspended();
        var request = restart(id, ResumeOptions.Choice.START_OVER);
        var checked = previews.observe(id);
        String review = dev.codespire.contract.event.ReviewIds.reviewId(sources.get(source).orElseThrow().repository(), 901);
        executeWith("UPDATE work_item SET resumed_fix_review_id=? WHERE id=?", review, id);
        var command = new WorkResumeDecision("TEST-admin", request, checked);
        assertEquals("competing_fix", transitions.resumeControlled(id, command).reason());
        executeWith("UPDATE work_item SET resumed_fix_review_id=NULL WHERE id=?", id);
        executeWith("""
                INSERT INTO work_land_effect(effect_id,work_item_id,generation,item_revision,pr_number,approved_head,state)
                VALUES (?,?,1,1,901,?,'uncertain')
                """, store.load(id).progress().attemptId(), id, "5".repeat(40));
        assertEquals("readmission_merge_unconfirmed", transitions.resumeControlled(id, command).reason());
        assertEquals(0, count("SELECT count(*) FROM work_restart_close WHERE work_item_id=?", id));
        forge.verify(0, patchRequestedFor(anyUrl()));
    }

    @Test void wrongOwnerAndStaleBranchNeverSendAClose() throws Exception {
        String id = suspended();
        var request = restart(id, ResumeOptions.Choice.START_OVER);
        exact(id, "open", "TEST-other");
        assertEquals(409, control.resume(id, "TEST-admin", request).status());
        exact(id, "open", "TEST-bot");
        control.suspend(id, "scm", "TEST-moved-again", "900123", "6".repeat(40));
        assertEquals(409, control.resume(id, "TEST-admin", request).status());
        assertEquals(0, count("SELECT count(*) FROM work_restart_close WHERE work_item_id=?", id));
        forge.verify(0, patchRequestedFor(anyUrl()));
    }
}
