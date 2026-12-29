package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = "spire-admin")
class WorkResumeDeliveredIT extends WorkReviewChecksFixture {

    @Test
    void deliveredFixUsesTheHumanHeadAndHoldsRestarts() throws Exception {
        String id = delivered(61, "autonomous-two-runs");
        repairsUsed(id, store.load(id).maxRepairs() - 1);
        firstBatch(id);
        control.suspend(id, "scm", "TEST-takeover", "900123", MOVED);
        WorkItemEvent item = store.load(id);
        String branch = item.control().branch();
        stubBranch(branch, MOVED);
        stubBranch("main", BASE_NOW);
        String pull = pullJson("open", false, MOVED, "clean", null).replace("TEST-head", branch);
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pull)));
        checks(MOVED, "success");
        WorkResumePreview.Preview preview = previews.preview(id);
        assertEquals(901, preview.targets().pullRequest().number());
        assertEquals(HEAD, preview.targets().recordedHead());
        assertEquals(BASE, preview.targets().preparedCommit());
        assertEquals(BASE_NOW, preview.targets().preparedBase().head());
        assertEquals(MOVED, preview.targets().pullRequestHead());
        assertNull(preview.targets().refusal());
        ResumeOptions.Option retry = preview.choices().getFirst();
        assertEquals(MOVED, retry.startHead());
        assertEquals(new ResumeBudget.Cost(1, 1, true), retry.builds());
        assertFalse(retry.refusals().contains("readmission_review_fix_pending"));
        assertTrue(preview.choices().getLast().refusals().contains("readmission_review_fix_pending"));
        assertFalse(retry.isAvailable());
        WorkItemControl.ResumeRequest request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE,
                preview.revision(), preview.binding(), "TEST-over-budget");
        assertEquals("maxRepairsPerItem", control.resume(id, "TEST-admin", request).reason());
        assertEquals(item, store.load(id));
    }

    @Test void publishedFixCanResumeOnlyItsReview() throws Exception {
        String id = delivered(61);
        var fix = firstBatch(id);
        pushed(id, fix, built(id, fix, FIXED));
        control.suspend(id, "scm", "TEST-takeover", "900123", FIXED);
        tip(id, FIXED);
        assertTrue(fixResource.get(id).publishedReview());
        var preview = previews.preview(id);
        assertTrue(preview.choices().getFirst().isAvailable(), preview.toString());
        for (var option : preview.choices()) {
            if (option.choice() == ResumeOptions.Choice.CONTINUE) continue;
            assertTrue(option.refusals().contains("readmission_review_fix_pending"));
            var restart = new WorkItemControl.ResumeRequest(option.choice(), preview.revision(), preview.binding(), "TEST-review");
            assertEquals(409, control.resume(id, "TEST-admin", restart).status());
        }
        var request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, preview.revision(), preview.binding(), "TEST-review");
        assertEquals(200, control.resume(id, "TEST-admin", request).status());
        assertEquals("review", store.load(id).phase());
        assertEquals(1, store.load(id).progress().runs());
        assertEquals(1, store.load(id).progress().repairs());
    }

    @Test void anotherPushWhileQueuedStopsTheRetryBeforeDispatch() throws Exception {
        String id = delivered(61);
        resumeFix(id, HEAD, firstBatch(id));
        tip(id, MOVED);
        drainFix();
        assertEquals(2, heldCommands.size());
        assertEquals(1, pullRequestsOpened());
        assertEquals("handed", batchColumn(id, 1, "state"));
        assertEquals("review_fix_stopped", store.load(id).reason());
    }

    @Test void missingBatchCannotBeReplacedByAnOrdinaryBuild() throws Exception {
        String id = delivered(61);
        firstBatch(id);
        control.suspend(id, "scm", "TEST-takeover", "900123", HEAD);
        tip(id, HEAD);
        execute("DELETE FROM work_review_fix WHERE work_item_id=?", id);
        WorkResumePreview.Preview preview = previews.preview(id);
        assertTrue(preview.choices().getFirst().refusals().contains("fix_context_missing"));
        WorkItemControl.ResumeRequest request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE,
                preview.revision(), preview.binding(), "TEST-missing");
        assertEquals("fix_context_missing", control.resume(id, "TEST-admin", request).reason());
        assertEquals("suspended", store.load(id).workflowStatus());
        assertEquals(1, store.load(id).progress().runs());
        assertEquals(1, store.load(id).progress().repairs());
    }

    @Test
    void missingArtifactBlocksReuseAndComposedItemCannotRegenerate() throws Exception {
        String id = atLandGate();
        control.suspend(id, "scm", "TEST-takeover", "900123", HEAD);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/72")).willReturn(aResponse().withStatus(404)));
        WorkResumePreview.Preview preview = previews.preview(id);
        assertEquals(new ResumeBudget.Cost(0, 0, false), preview.choices().getFirst().builds());
        assertTrue(preview.choices().get(1).refusals().contains("artifacts_unavailable"));
        assertTrue(preview.choices().getLast().refusals().contains("regenerate_unavailable"));
    }

    @Test
    void reviewDetectsAConcurrentPushAndDoesNotConfuseItWithAMerge() throws Exception {
        String id = delivered(61);
        control.suspend(id, "scm", "TEST-takeover", "900123", HEAD);
        String branch = store.load(id).control().branch();
        stubBranch(branch, MOVED);
        stubBranch("main", BASE_NOW);
        String pull = pullJson("open", false, HEAD, "clean", null).replace("TEST-head", branch);
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pull)));
        checks(HEAD, "success");
        WorkResumePreview.Preview raced = previews.preview(id);
        assertEquals("pull_request_head_changed_during_read", raced.targets().refusal());
        assertEquals(new ResumeBudget.Cost(0, 0, false), raced.choices().getFirst().builds());
        mergedBy("900123");
        WorkResumePreview.Preview merged = previews.preview(id);
        assertNotEquals(raced.binding(), merged.binding());
        assertEquals("Stays open on the same branch", raced.choices().getFirst().effects().get(2).text());
        assertEquals("Already closed", merged.choices().getFirst().effects().get(2).text());
        for (ResumeOptions.Option option : merged.choices()) {
            assertTrue(option.refusals().contains("readmission_landed"));
        }
    }

    @Test void changedPolicyBetweenObservationAndLockCannotStartReview() throws Exception {
        String id = delivered(61);
        control.suspend(id, "scm", "TEST-takeover", "900123", HEAD);
        tip(id, HEAD);
        var checked = previews.observe(id);
        var preview = checked.preview();
        var request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, preview.revision(), preview.binding(), "TEST-ready");
        var command = new WorkResumeDecision("TEST-operator", request, checked);
        saveCeiling("suggest");
        assertEquals("authority_changed_during_read", transitions.resumeControlled(id, command).reason());
        assertEquals("review_off", control.resume(id, "TEST-operator", request).reason());
        assertEquals(preview.revision(), store.history(id).size());
        assertEquals("suspended", store.load(id).workflowStatus());
    }

    @Test void aReviewApprovalPolicyNeedsANewDecision() throws Exception {
        String id = delivered(61, "autonomous-land-review-approve");
        control.suspend(id, "scm", "TEST-takeover", "900123", HEAD);
        tip(id, HEAD);
        var preview = previews.preview(id);
        var request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, preview.revision(), preview.binding(), "TEST-ready");
        assertEquals(200, control.resume(id, "TEST-admin", request).status());
        var item = store.load(id);
        assertEquals("review", item.phase());
        assertEquals("OPEN", item.gate().state());
        observer.advance(id);
        forge.verify(0, postRequestedFor(urlEqualTo(pulls() + "/requested_reviewers")));
        approve(id);
        observer.advance(id);
        forge.verify(1, postRequestedFor(urlEqualTo(pulls() + "/requested_reviewers")));
    }

    @Test void staleEvidenceAndLostEligibilityLeaveTheDecisionUntouched() throws Exception {
        String id = delivered(61);
        control.suspend(id, "scm", "TEST-takeover", "900123", HEAD);
        tip(id, HEAD);
        var before = store.history(id);
        var preview = previews.preview(id);
        var request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, preview.revision(), preview.binding(), "TEST-note");
        tip(id, MOVED);
        assertEquals("resume_preview_changed", control.resume(id, "TEST-admin", request).reason());
        ticketLabels(61);
        assertEquals("no_eligible_label", control.resume(id, "TEST-admin", request).reason());
        assertEquals(before, store.history(id));
        forge.verify(0, postRequestedFor(urlEqualTo(pulls() + "/requested_reviewers")));
    }

    @Test void failedNotificationCannotHideTheCompletedForcedRound() throws Exception {
        String id = postContinue(HEAD);
        forge.stubFor(post(urlEqualTo(pulls() + "/requested_reviewers")).willReturn(serverError()));
        finishFreshReview(id, HEAD, false, 2);
    }

    @Test void sameHeadRequiresAFreshCleanRound() throws Exception { continueReview(HEAD); }
    @Test void humanHeadReceivesTheFixForFreshBlockers() throws Exception { continueReview(MOVED); }

    private String postContinue(String head) throws Exception {
        String id = delivered(61);
        reviewedAt(id, HEAD);
        control.suspend(id, "scm", "TEST-takeover", "900123", head);
        tip(id, head);
        var before = store.load(id);
        var preview = previews.preview(id);
        assertTrue(preview.choices().getFirst().isAvailable(), preview.choices().toString());
        var body = java.util.Map.of("expectedRevision", preview.revision(), "binding", preview.binding(),
                "choice", "CONTINUE", "note", "  TEST-reviewed  ", "operator", "TEST-untrusted");
        String url = "/api/work-items/" + id + "/resume";
        io.restassured.RestAssured.given().contentType("application/json").body(body).post(url).then().statusCode(200);
        io.restassured.RestAssured.given().contentType("application/json").body(body).post(url).then().statusCode(409);
        var resumed = store.load(id);
        assertEquals(before.generation(), resumed.generation());
        assertEquals(before.preparation(), resumed.preparation());
        assertEquals(before.progress().runs(), resumed.progress().runs());
        assertEquals(before.progress().execution().pullRequest(), resumed.progress().execution().pullRequest());
        assertEquals(head, resumed.progress().execution().head());
        assertEquals("TEST-admin", resumed.control().operator());
        assertEquals("TEST-reviewed", resumed.control().note());
        assertEquals(head, resumed.control().observedHead());
        assertNotEquals(before.progress().attemptId(), resumed.progress().attemptId());
        assertEquals(1, count("SELECT count(*) FROM work_phase_attempt WHERE id=? AND state='completed'", before.progress().attemptId()));
        assertEquals(1, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND phase='review' AND state='started'", id));
        if (!HEAD.equals(head)) assertNull(resumed.progress().execution().verification());
        return id;
    }

    private void continueReview(String head) throws Exception {
        String id = postContinue(head);
        boolean blocked = MOVED.equals(head);
        finishFreshReview(id, head, blocked);
    }

    @Test void continuedLandAtAHumanHeadRequiresNewReviewAndPassingChecks() throws Exception {
        String id = delivered(61);
        reviewedAt(id, HEAD);
        observer.advance(id);
        var oldGate = store.load(id).gate();
        var resumed = continueLand(id, MOVED);
        assertEquals("review", resumed.phase());
        assertNull(resumed.progress().execution().verification());
        assertNull(resumed.progress().execution().acceptance());
        assertNull(resumed.progress().execution().reviewId());
        finishFreshReview(id, MOVED, false);
        var gate = store.load(id).gate();
        assertNotEquals(oldGate.id(), gate.id());
        assertEquals(MOVED, gate.artifact());
        assertEquals(409, transitions.answer(oldGate.id(), oldGate.version(), "TEST-old", true, null, "TEST-admin").status());
        for (String status : new String[]{null, "pending", "failure"}) {
            checks(MOVED, status);
            assertEquals("land_checks_required",
                    transitions.answer(gate.id(), gate.version(), "TEST-checks", true, null, "TEST-admin").reason());
            assertEquals(gate, store.load(id).gate());
        }
        skippedCheck(MOVED);
        assertEquals("land_checks_required",
                transitions.answer(gate.id(), gate.version(), "TEST-skipped", true, null, "TEST-admin").reason());
        assertEquals(0, merges());
        checks(MOVED, "success");
        merge(merged());
        branchAt(MOVED, 204);
        approve(id);
        land.drain();
        landed(id);
        forge.verify(1, putRequestedFor(urlPathEqualTo(pulls() + "/merge"))
                .withRequestBody(matchingJsonPath("$.sha", equalTo(MOVED))));
        assertEquals(1, store.load(id).progress().runs());
    }

    private void finishFreshReview(String id, String head, boolean blocked) throws Exception {
        finishFreshReview(id, head, blocked, 1);
    }

    private void finishFreshReview(String id, String head, boolean blocked, int requests) throws Exception {
        var old = events.load(review).getLast();
        String token = runToken();
        var broker = new dev.codespire.orchestrator.lifecycle.InMemoryReviewLifecycle(state -> {});
        io.quarkus.test.junit.QuarkusMock.installMockForType(broker.using(events),
                dev.codespire.orchestrator.lifecycle.ReviewLifecycleService.class);
        var sent = new java.util.ArrayList<dev.codespire.contract.command.ActionCommand>();
        io.quarkus.test.junit.QuarkusMock.installMockForType(new dev.codespire.orchestrator.pipeline.CommandsEmitter() {
            @Override public void emit(dev.codespire.contract.command.ActionCommand command) { sent.add(command); }
        }, dev.codespire.orchestrator.pipeline.CommandsEmitter.class);
        observer.advance(id);
        domain.on(old);
        freshObserver().advance(id);
        assertEquals(1, sent.size());
        assertEquals(head, ((dev.codespire.contract.command.ActionCommand.FetchDiff) sent.getFirst()).commit());
        assertNotEquals(token, runToken());
        forge.verify(requests, postRequestedFor(urlEqualTo(pulls() + "/requested_reviewers")));
        assertEquals("review", store.load(id).phase());
        int sequence = events.load(review).size();
        var completed = dev.codespire.contract.event.EventEnvelope.domain(review, sequence, review, null,
                new dev.codespire.contract.event.DomainEvent.ReviewCompleted(head, "TEST-fresh"));
        events.append(review, sequence, java.util.List.of(completed));
        if (blocked) projectPosted(head, completed, blocker("TEST-fresh blocker"));
        else projectPosted(head, completed);
        observer.advance(id);
        assertEquals(blocked ? "build" : "land", store.load(id).phase());
        if (blocked) assertEquals(head, dispatchedFix().execution().baseCommit());
        else assertEquals("waiting_approval", store.load(id).workflowStatus());
    }

}
