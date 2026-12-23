package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.port.EventStore;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.work.WorkDraft;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.contract.work.WorkSteps;
import dev.codespire.orchestrator.lifecycle.InMemoryReviewLifecycle;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.pipeline.CommandsEmitter;
import dev.codespire.orchestrator.pipeline.DomainEventSink;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.work.ResumeOptions.Choice;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = "spire-admin")
class WorkResumeMatrixIT extends WorkDeliveredPlanFixture {
    private static final String DELIVERED = "1".repeat(40);
    private static final String HUMAN = "5".repeat(40);
    @Inject ReviewProjection reviews;
    @Inject EventStore events;
    @Inject DomainEventSink domain;
    @Inject WorkLandSweep landing;
    private String review;
    private final List<ActionCommand> sent = new ArrayList<>();

    @AfterEach @Override void cleanWork() throws Exception {
        if (review != null) {
            execute("DELETE FROM event_log WHERE stream_id=?", review);
            execute("DELETE FROM review_event WHERE review_id=?", review);
            execute("DELETE FROM review_status WHERE review_id=?", review);
        }
        super.cleanWork();
    }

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
        assertEquals(fix ? 2 : 1, before.progress().runs());
        assertTrue(before.draft().specificationApproved());
        assertTrue(before.draft().planApproved());
        assertEquals(WorkPreparation.digest(SPEC), before.draft().specification().sha256());
        assertEquals(WorkPreparation.digest(plan(1)), before.draft().plan().sha256());
        var interrupted = last();
        String head = push ? HUMAN : DELIVERED;
        control.suspend(id, "scm", "TEST-takeover", "900123", head);
        forgeAt(id, branch, head);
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
        assertEquals(before.progress().runs() + (built ? 1 : 0), item.progress().runs());
        assertEquals(item.progress().runs(), heldCommands.size());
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

    private void continued(WorkItemEvent old, WorkItemEvent item, String head, boolean reviewNext, EventEnvelope prior) {
        String id = item.workItemId();
        assertEquals(old.draft(), item.draft());
        assertEquals(old.preparation(), item.preparation());
        assertEquals(old.steps(), item.steps());
        assertEquals(DELIVERED, item.steps().chainRun().orElseThrow().execution().head());
        assertEquals(old.control().branch(), item.control().branch());
        assertEquals(old.progress().execution().pullRequest(), item.progress().execution().pullRequest());
        if ("build".equals(old.phase())) {
            assertEquals(old.progress().execution(), item.progress().execution());
            assertNotEquals(old.progress().attemptId(), item.progress().attemptId());
            drainFix();
            assertEquals(head, last().execution().baseCommit());
            assertEquals(old.control().branch(), last().execution().branch());
            assertNull(last().execution().startFromRunId());
            assertTrue(last().execution().prompt().contains("TEST unresolved blocker"));
            return;
        }
        assertEquals(head, item.progress().execution().head());
        if (reviewNext) {
            assertEquals("review", item.phase());
            if (HUMAN.equals(head)) assertNull(item.progress().execution().verification());
            observer.advance(id);
            domain.on(prior);
            assertEquals(head, assertInstanceOf(ActionCommand.FetchDiff.class, sent.getFirst()).commit());
            assertEquals("review", store.load(id).phase());
        } else {
            assertEquals("land", item.phase());
            assertEquals("OPEN", item.gate().state());
            assertNotEquals(old.gate().id(), item.gate().id());
            assertEquals(head, item.gate().artifact());
        }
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

    private EventEnvelope posted(String id, boolean blocked) {
        var repo = sources.get(source).orElseThrow().repository();
        var run = runs.find(last().runId()).orElseThrow();
        review = ReviewIds.reviewId(repo, 901);
        reviews.claimRepository(review, repository, repo, 901);
        reviews.registerRunHeader(new ReviewProjection.RunHeader(review, 1, repo, 901, "TEST work", "TEST author",
                "900123", run.branch(), run.baseBranch(), DELIVERED,
                store.load(id).progress().execution().pullRequest().url(), "github"));
        reviews.setPrState(review, "OPEN");
        var completed = EventEnvelope.domain(review, 1, review, null, new DomainEvent.ReviewCompleted(DELIVERED, "TEST-summary"));
        events.append(review, 0, List.of(EventEnvelope.domain(review, 0, review, null,
                new DomainEvent.ReviewRequested(DELIVERED, "TEST")), completed));
        List<Finding> findings = blocked ? List.of(WorkReviewFixFixture.blocker("TEST unresolved blocker")) : List.of();
        var result = new ReviewResult(findings, "TEST review", ModelUsage.of("TEST-review-model", 1, 1), false, false);
        reviews.recordOutcome(review, result, ReviewProjection.STAGE_DONE);
        reviews.recordOpenFindings(review, result, List.of(), List.of());
        reviews.recordPosted(review, DELIVERED, "TEST-summary", null);
        domain.on(completed);
        QuarkusMock.installMockForType(new InMemoryReviewLifecycle(state -> {}).using(events), ReviewLifecycleService.class);
        QuarkusMock.installMockForType(new CommandsEmitter() {
            @Override public void emit(ActionCommand command) { sent.add(command); }
        }, CommandsEmitter.class);
        return completed;
    }

    private void forgeAt(String id, String branch, String head) {
        forge.stubFor(get(urlPathMatching("/repos/" + scope + "/branches/.+"))
                .willReturn(okJson(mapper.createObjectNode().put("name", branch)
                        .set("commit", mapper.createObjectNode().put("sha", head)).toString())));
        stubHead();
        String pull = pulls() + "/901";
        String json = """
                {"number":901,"html_url":"https://forge.example.test/TEST-pull/901","state":"%s",
                 "merged":false,"merged_at":null,"mergeable":true,"mergeable_state":"clean","user":{"id":"TEST-bot"},
                 "head":{"ref":"%s","sha":"%s","repo":{"full_name":"%s"}},
                 "base":{"ref":"main","sha":"%s","repo":{"full_name":"%s"}}}
                """;
        forge.stubFor(get(urlPathEqualTo(pull)).willReturn(okJson(json.formatted("open", branch, head, scope, HEAD, scope))));
        forge.stubFor(patch(urlPathEqualTo(pull)).inScenario(id).whenScenarioStateIs("Started")
                .willSetStateTo("closed").willReturn(okJson("{}")));
        forge.stubFor(get(urlPathEqualTo(pull)).inScenario(id).whenScenarioStateIs("closed")
                .willReturn(okJson(json.formatted("closed", branch, head, scope, HEAD, scope))));
        forge.stubFor(post(urlEqualTo(pull + "/requested_reviewers")).willReturn(aResponse().withStatus(201).withBody("{}")));
        String commit = "/repos/" + scope + "/commits/" + head;
        forge.stubFor(get(urlPathEqualTo(commit + "/status")).willReturn(okJson("{\"total_count\":0,\"statuses\":[]}")));
        forge.stubFor(get(urlPathEqualTo(commit + "/check-runs")).willReturn(okJson("{\"total_count\":0,\"check_runs\":[]}")));
    }
}
