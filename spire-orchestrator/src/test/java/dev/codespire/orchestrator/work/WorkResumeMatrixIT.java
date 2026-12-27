package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkDraft;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.contract.work.WorkSteps;
import dev.codespire.orchestrator.work.ResumeOptions.Choice;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = "spire-admin")
class WorkResumeMatrixIT extends WorkResumeMatrixFixture {
    static Stream<Arguments> cases() {
        return Arrays.stream(Choice.values()).flatMap(choice -> Stream.of("review", "build", "land")
                .flatMap(phase -> Stream.of(false, true).map(push -> Arguments.of(choice, phase, push))));
    }

    @ParameterizedTest(name = "{0} during {1}, human push = {2}")
    @MethodSource("cases")
    void resume(Choice choice, String phase, boolean push) throws Exception {
        installReviewer();
        var permits = capturePermits();
        String id = building("autonomous-land", 288, 1);
        var original = last();
        passStep(id, DELIVERED, "TEST-delivered");
        var deliveryAttempt = store.load(id).progress().attemptId();
        publish(id, 901);
        String branch = original.execution().branch();
        forgeAt(id, branch, DELIVERED);
        boolean fix = phase.equals("build");
        var oldReview = posted(id, fix);
        if (!phase.equals("review")) observer.advance(id);
        if (fix) drainFix();
        var before = store.load(id);
        assertEquals(phase, before.phase(), before.reason());
        assertEquals(1, before.progress().runs());
        assertEquals(fix ? 1 : 0, before.progress().repairs());
        assertTrue(before.draft().specificationApproved());
        assertTrue(before.draft().planApproved());
        assertEquals(WorkPreparation.digest(SPEC), before.draft().specification().sha256());
        assertEquals(WorkPreparation.digest(plan(1)), before.draft().plan().sha256());
        var interrupted = last();
        String head = push ? HUMAN : DELIVERED;
        control.suspend(id, "scm", "TEST-takeover", "900123", head);
        forgeAt(id, branch, head);
        if (fix && push) withoutLandReader();
        var suspended = store.history(id);
        long priorGates = milestones(id, "GATE_OPENED");
        var preview = previews.preview(id);
        assertEquals(head, preview.targets().workBranch().head());
        assertEquals(HEAD, preview.targets().configuredBase().head());
        assertEquals(901, preview.targets().pullRequest().number());
        assertEquals(before.progress().runs(), preview.runs().spent());
        var option = preview.choices().stream().filter(o -> o.choice() == choice).findFirst().orElseThrow();
        var command = new WorkItemControl.ResumeRequest(choice, preview.revision(), preview.binding(), " TEST-matrix ");
        boolean restart = choice != Choice.CONTINUE;
        boolean refused = fix && restart;
        assertEquals(!refused, option.isAvailable(), preview.toString());
        var result = control.resume(id, "TEST-admin", command);
        assertEquals(refused ? 409 : 200, result.status(), result.reason());
        var resumed = store.load(id);
        boolean reviewNext = !restart && !fix && (phase.equals("review") || push);
        if (refused) {
            assertTrue(option.refusals().contains("readmission_review_fix_pending"));
            assertEquals(suspended, store.history(id));
            assertEquals("suspended", resumed.workflowStatus());
        } else {
            audit(id, choice, restart ? HEAD : head, before.generation() + (restart ? 1 : 0));
            assertEquals(before.admittedLimits(), resumed.admittedLimits());
            assertNull(resumed.control().resumeCheckpointRun());
            if (restart) rebuild(before, resumed, choice, head);
            else continued(before, resumed, head, reviewNext, oldReview);
        }

        // Replay takeover and old results after the replacement attempt has been admitted.
        var stable = store.history(id);
        assertEquals(409, control.resume(id, "TEST-admin", command).status());
        control.suspend(id, "scm", "TEST-takeover", "900123", head);
        if (phase.equals("land")) assertEquals(409, transitions.answer(before.gate().id(),
                before.gate().version(), "TEST-obsolete", true, null, "TEST-admin").status());
        saga.on(ready(original, DELIVERED, "TEST-delivered"));
        delivery.advance(deliveryAttempt);
        domain.on(oldReview);
        assertEquals(stable, store.history(id));
        assertEquals(1, count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND delivery_id='TEST-takeover'", id));
        assertEquals(1, count("SELECT count(DISTINCT call_ref) FROM llm_charge WHERE subject_id=?", original.runId()));
        if (fix && !refused) {
            var late = ready(interrupted, "8".repeat(40), "TEST-obsolete");
            saga.on(late);
            saga.on(late);
            assertEquals(1, milestones(id, "LATE_BUILD_RESULT"));
            assertEquals(resumed.progress().wallSeconds() + 9, store.load(id).progress().wallSeconds());
        }
        WorkReviewChecksFixture.freshObserver(observer).advance(id);
        landing.drain();
        dispatcher.drain();
        prepare.drain();
        var item = store.load(id);
        assertEquals(1, count("""
                SELECT count(*) FROM work_item WHERE id=? AND generation=? AND phase=? AND workflow_status=? AND revision=?
                """, id, item.generation(), item.phase(), item.workflowStatus(), store.history(id).size()));
        assertEquals(resumed.generation(), item.generation());
        assertEquals(refused ? 0 : 1, milestones(id, "OPERATOR_RESUMED"));
        boolean built = !refused && (fix || restart);
        boolean newGate = !refused && (choice == Choice.BACK_TO_PLAN
                || choice == Choice.CONTINUE && phase.equals("land") && !push);
        assertEquals(priorGates + (newGate ? 1 : 0), milestones(id, "GATE_OPENED"));
        assertEquals(built ? "build" : resumed.phase(), item.phase());
        if (refused) assertEquals(suspended, store.history(id));
        if (reviewNext) assertEquals("active", item.workflowStatus());
        if (newGate && !restart) assertEquals(resumed.gate(), item.gate());
        assertEquals(before.progress().runs() + (built && !fix ? 1 : 0), item.progress().runs());
        assertEquals(before.progress().repairs() + (built && fix ? 1 : 0), item.progress().repairs());
        assertEquals(item.progress().runs() + item.progress().repairs(), heldCommands.size());
        assertEquals(choice == Choice.START_OVER && !refused ? 4 : 2, draftRuns.size());
        assertEquals(reviewNext ? 1 : 0, sent.size());
        assertEquals(reviewNext ? 1 : 0, count("""
                SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND delivery_id LIKE 'resume-review:%'
                """, id));
        assertEquals(1, permits.size());
        assertEquals(restart && !refused ? 1 : 0, count("SELECT count(*) FROM work_restart_close WHERE work_item_id=?", id));
        forge.verify(reviewNext ? 1 : 0, postRequestedFor(urlEqualTo(pulls() + "/901/requested_reviewers")));
        forge.verify(restart && !refused ? 1 : 0, patchRequestedFor(urlEqualTo(pulls() + "/901")));
        forge.verify(1, postRequestedFor(urlPathEqualTo(pulls())));
        if (restart && !refused) {
            passStep(id, "7".repeat(40), "TEST-rebuilt");
            publish(id, 902);
            var replacement = store.load(id);
            assertEquals("review", replacement.phase());
            assertEquals(item.generation(), replacement.generation());
            assertEquals(item.progress().runs(), replacement.progress().runs());
            assertEquals(409, control.resume(id, "TEST-admin", command).status());
            delivery.advance(deliveryAttempt);
            assertEquals(replacement, store.load(id));
            assertEquals(2, permits.size());
            forge.verify(2, postRequestedFor(urlPathEqualTo(pulls())));
            forge.verify(1, patchRequestedFor(anyUrl()));
        }
        forge.verify(0, deleteRequestedFor(anyUrl()));
        forge.verify(0, putRequestedFor(urlPathEqualTo(pulls() + "/901/merge")));
    }

    private void audit(String id, Choice choice, String head, long generation) {
        var decision = WorkItemTransitions.facts(store.history(id)).stream()
                .filter(e -> "OPERATOR_RESUMED".equals(e.milestone())).findFirst().orElseThrow();
        assertEquals("resume_" + choice.name().toLowerCase(Locale.ROOT), decision.reason());
        assertEquals("TEST-admin", decision.control().operator());
        assertEquals("TEST-matrix", decision.control().note());
        assertEquals(head, decision.control().observedHead());
        assertEquals(generation, decision.generation());
        assertEquals(generation, store.load(id).generation());
    }

    private void rebuild(WorkItemEvent old, WorkItemEvent item, Choice choice, String head) throws Exception {
        String id = item.workItemId();
        assertEquals(1, count("""
                SELECT count(*) FROM work_restart_close WHERE work_item_id=? AND generation=? AND pr_number=901
                AND state='applied' AND choice=? AND head=? AND source_branch=?
                """, id, old.generation(), choice.name(), head, old.control().branch()));
        assertNull(item.control().branch());
        assertNull(item.progress().execution());
        assertEquals(old.progress().runs(), item.progress().runs());
        if (choice == Choice.BACK_TO_PLAN) {
            assertEquals("plan", item.phase());
            assertEquals("OPEN", item.gate().state());
            assertEquals(item.preparation().binding(), item.gate().artifact());
            assertEquals(old.draft().specification(), item.draft().specification());
            assertEquals(old.draft().plan(), item.draft().plan());
            assertTrue(item.draft().specificationApproved());
            assertFalse(item.draft().planApproved());
            assertEquals(WorkSteps.of(1), item.steps());
            assertEquals(200, answer(id, true).status());
        } else {
            assertEquals("spec", item.phase());
            assertEquals(WorkDraft.admitted(), item.draft());
            assertNull(item.preparation());
            assertNull(item.steps());
            assertNull(item.gate());
            draftSweep.sweep();
            var spec = dispatched();
            assertEquals(HEAD, spec.execution().baseCommit());
            assertEquals(item.generation(), spec.draft().generation());
            String revised = SPEC.replace("TEST-outcome", "TEST-revised outcome");
            saga.on(artifact(spec, revised));
            draftSweep.sweep();
            var planRun = dispatched();
            assertTrue(planRun.execution().prompt().contains("TEST-revised outcome"));
            String digest = WorkPreparation.digest(revised);
            saga.on(artifact(planRun, plan(1).replace(WorkPreparation.digest(SPEC), digest)));
            assertEquals(digest, store.load(id).draft().specification().sha256());
        }
        dispatcher.drain();
        assertEquals(HEAD, last().execution().baseCommit());
        assertNotEquals(old.control().branch(), last().execution().branch());
        assertNull(last().execution().startFromRunId());
        assertEquals(item.generation(), last().work().generation());
        assertEquals(0, store.load(id).steps().index());
        assertTrue(store.load(id).draft().planApproved());
    }
}
