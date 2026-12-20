package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkArtifact;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.contract.work.WorkVerification;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.factory.RunResultSaga;
import dev.codespire.orchestrator.repository.RepositoryInput;
import dev.codespire.orchestrator.repository.ReviewHarness;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Accept unverified on a plan built step by step (artyomsv/code-spire#615): each accepted step completes, the next one
 * builds from it, and the last one delivers. The case of the report: a generated plan of two steps whose checks never ran.
 */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkAcceptedStepsIT extends WorkSpecRunFixture {
    static final String SPEC = WorkSpecRunIT.SPEC;

    @Inject RunResultSaga saga;
    @Inject WorkVerifyAcceptances acceptances;

    @BeforeEach
    void generatedSetup() {
        defaults.save(repository, new BuildDefaults.Input(defaults.get(repository).revision(), "main", "codex", model, null, null,
                CHECKS, null, BuildDefaults.GENERATED), "TEST-spec-admin");
    }

    private String plan(int steps) {
        ObjectNode root = mapper.createObjectNode().put("schemaVersion", 2).put("specificationSha256", WorkPreparation.digest(SPEC));
        ArrayNode list = root.putArray("steps");
        for (int n = 1; n <= steps; n++)
            list.addObject().put("id", "TEST-s" + n).put("title", "TEST-step-" + n).put("instruction", "TEST-instruction-" + n).put("doneWhen", "TEST-done-" + n);
        return root.toString();
    }

    private static RunWorkArtifact artifact(RunCommand.ExecuteWorkDraftRun command, String text) {
        return new RunWorkArtifact(command.runId(), command.draft(), text, false, Map.of("INPUT", 10L), 3, List.of());
    }

    /** A generated item of {@code steps} steps, written, approved, registered, and its first step dispatched. */
    private String building(int number, int steps) throws Exception {
        String id = started("autonomous", number);
        saga.on(artifact(dispatched(), SPEC));
        draftSweep.sweep();
        saga.on(artifact(dispatched(), plan(steps)));
        assertState(store.load(id), "build", "active", "phase_started");
        dispatcher.drain();
        return id;
    }

    private WorkItemEvent parkStep(String id, String head) {
        RunCommand.ExecuteWorkRun command = heldCommands.getLast();
        saga.on(new RunResult.RunWorkReady(command.runId(), command.work(), head, List.of("TEST-task.txt"), Map.of("INPUT", 1L), 9)
                .withStepSummary(new StepSummary(List.of("TEST-decision"), List.of(), List.of()))
                .withStartFromHead(command.execution().startFromHead()));
        verifier.drain();
        verifyResults.apply(unverified(verifies.getLast(), "no_checks_declared"));
        assertState(store.load(id), "verify", "waiting_approval", "verify_unverified");
        return store.load(id);
    }

    private void acceptStep(String id, String head) {
        WorkGate gate = parkStep(id, head).gate();
        WorkItemTransitions.Outcome outcome = acceptances.acceptUnverified(new WorkVerifyAcceptances.AcceptUnverified(gate.id(), gate.version(),
                "TEST-accept-" + gate.id(), "TEST-no checks declared", "TEST-spec-admin"));
        assertEquals(200, outcome.status(), outcome.reason());
        dispatcher.drain();
    }

    private long milestones(String id, String milestone) {
        return store.history(id).stream().map(EventEnvelope::payload).map(WorkItemEvent.class::cast)
                .filter(event -> milestone.equals(event.milestone())).count();
    }

    @Test
    void originalVerifyAcceptanceAfterReviewHarnessSaveAndScan() throws Exception {
        WorkItemEvent waiting = parkedAfterReviewSave();
        String id = waiting.workItemId();
        assertEquals(id, intake.reconcile(sources.get(source).orElseThrow(), waiting.issue(), null, "TEST-settings-scan"));
        assertEquals("POLICY_OBSERVED", store.load(id).milestone());
        assertEquals(waiting.policy(), store.load(id).policy());
        acceptOriginal(waiting);
    }

    @Test
    void originalVerifyAcceptanceBeforeAnyScan() throws Exception {
        acceptOriginal(parkedAfterReviewSave());
    }

    private void saveReviewHarness(long revision) {
        var repo = sources.get(source).orElseThrow().repository();
        var harness = new ReviewHarness("codex", model, null, "API_KEY");
        var input = new RepositoryInput("github", forge.baseUrl(), repo.workspace(), repo.slug(), true, null, account,
                null, null, harness);
        given().contentType("application/json").queryParam("revision", revision).body(input)
                .put("/api/repositories/" + repository).then().statusCode(200);
        assertEquals(harness, repositories.reviewHarness(repository).orElseThrow());
        assertTrue(sources.get(source).orElseThrow().version().repository() > revision);
    }

    /** A step parked at its verify result gate, then a repository save that changes no decision authority. */
    private WorkItemEvent parkedAfterReviewSave() throws Exception {
        String id = building(231, 2);
        String head = "1".repeat(40);
        WorkItemEvent waiting = parkStep(id, head);
        WorkGate gate = waiting.gate();
        String run = heldCommands.getFirst().runId();
        assertEquals(1, count("""
                SELECT count(*) FROM factory_run WHERE run_id=? AND kind='BUILD' AND step_index=0
                    AND status='awaiting_delivery' AND checkpoint_head=?
                """, run, head));
        assertEquals(WorkVerification.Outcome.UNVERIFIED, waiting.progress().execution().verification().outcome());
        saveReviewHarness(gate.authority().repositoryRevision());
        assertEquals(gate.policyRevision(), policies.get(repository).revision());
        return waiting;
    }

    private void acceptOriginal(WorkItemEvent waiting) throws Exception {
        WorkGate gate = waiting.gate();
        assertEquals(gate, store.load(waiting.workItemId()).gate());
        assertNotNull(gate.authority().allowedActorsSha256());
        acceptAndContinue(waiting);
    }

    @Test
    void supersededStepWaitsForFreshAcceptanceOnTheSameBuild() throws Exception {
        String id = building(232, 2);
        WorkItemEvent waiting = parkStep(id, "1".repeat(40));
        WorkGate old = waiting.gate();
        saveCeiling("assisted");
        var stale = new WorkGateResource.Acceptance(old.version(), "TEST-stale", "TEST-old note");
        String url = "/api/approvals/" + old.id() + "/accept-unverified";
        String reason = "policy_changed_requires_new_decision";
        given().contentType("application/json").body(stale).post(url).then().statusCode(409).body("reason", is(reason));
        dispatcher.drain();
        WorkItemEvent fresh = store.load(id);
        assertSameBuildWaits(waiting, fresh);
        WorkGate gate = assertFreshGate(fresh, old, reason);
        given().contentType("application/json").body(stale).post(url).then().statusCode(409).body("reason", is("gate_changed"));
        assertEquals(fresh, store.load(id));
        assertEquals(gate.itemRevision(), store.history(id).size());
        acceptAndContinue(fresh);
    }

    /** The replacement keeps the build: no acceptance, no new run, no hold. */
    private void assertSameBuildWaits(WorkItemEvent waiting, WorkItemEvent fresh) throws Exception {
        String id = fresh.workItemId();
        assertState(fresh, "verify", "waiting_approval", "verify_unverified");
        assertEquals(waiting.progress(), fresh.progress());
        assertEquals(waiting.steps(), fresh.steps());
        assertNull(fresh.progress().execution().acceptance());
        assertEquals(0, milestones(id, "VERIFY_ACCEPTED"));
        assertEquals(0, milestones(id, "STEP_COMPLETED"));
        assertEquals(1, heldCommands.size());
        String run = waiting.progress().execution().runId();
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", run));
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE run_id=? AND status='awaiting_delivery'", run));
    }

    /** The old gate is superseded with the conflict, and a new unanswered gate opens at the current revisions. */
    private WorkGate assertFreshGate(WorkItemEvent fresh, WorkGate old, String reason) throws Exception {
        String id = fresh.workItemId();
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='SUPERSEDED'", old.id()));
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE work_item_id=? AND state='OPEN'", id));
        assertTrue(store.history(id).stream().map(EventEnvelope::payload).map(WorkItemEvent.class::cast)
                .anyMatch(event -> "GATE_SUPERSEDED".equals(event.milestone()) && reason.equals(event.reason())
                        && old.id().equals(event.gate().id()) && "SUPERSEDED".equals(event.gate().state())));
        WorkGate gate = fresh.gate();
        assertNotEquals(old.id(), gate.id());
        assertEquals("OPEN", gate.state());
        assertEquals(1, gate.version());
        assertEquals(store.history(id).size(), gate.itemRevision());
        assertEquals(policies.get(repository).revision(), gate.policyRevision());
        assertEquals("policy_clamped", fresh.policy().reason());
        assertNull(gate.answerKey());
        assertNull(gate.resolver());
        assertNull(gate.channel());
        assertNull(gate.note());
        return gate;
    }

    private void acceptAndContinue(WorkItemEvent waiting) throws Exception {
        String id = waiting.workItemId();
        WorkGate gate = waiting.gate();
        String run = waiting.progress().execution().runId();
        String head = waiting.progress().execution().head();
        var answer = new WorkGateResource.Acceptance(gate.version(), "TEST-accept-" + gate.id(), "TEST-checks did not run");
        String url = "/api/approvals/" + gate.id() + "/accept-unverified";
        given().contentType("application/json").body(answer).post(url).then().statusCode(200);
        dispatcher.drain();
        int size = store.history(id).size();
        given().contentType("application/json").body(answer).post(url).then().statusCode(200);
        dispatcher.drain();
        assertEquals(size, store.history(id).size());
        assertEquals(1, milestones(id, "VERIFY_ACCEPTED"));
        assertEquals(gate.authority(), transitions.gateFromHistory(id, gate.id()).authority());
        assertEquals(1, milestones(id, "STEP_COMPLETED"));
        WorkItemEvent next = store.load(id);
        assertState(next, "build", "active", "phase_started");
        assertEquals(1, next.steps().index());
        var accepted = next.steps().completed().getFirst().execution();
        assertEquals(run, accepted.runId());
        assertEquals(waiting.progress().execution().verification(), accepted.verification());
        assertEquals(gate.id(), accepted.acceptance().gateId());
        assertEquals(answer.note(), accepted.acceptance().note());
        assertEquals(2, heldCommands.size());
        assertEquals(run, heldCommands.getLast().execution().startFromRunId());
        assertEquals(head, heldCommands.getLast().execution().startFromHead());
        assertEquals(1, count("SELECT count(*) FROM factory_run WHERE work_item_id=? AND kind='BUILD' AND step_index=0", id));
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", run));
    }

    @Test
    void acceptedUnverifiedStepsBuildOnOneChainAndDeliver() throws Exception {
        String id = building(230, 2);
        RunCommand.ExecuteWorkRun first = heldCommands.getLast();
        acceptStep(id, "1".repeat(40));
        RunCommand.ExecuteWorkRun second = heldCommands.getLast();
        assertNotEquals(first.runId(), second.runId(), "the accepted step is followed by the next step's build");
        assertState(store.load(id), "build", "active", "phase_started");
        assertEquals(first.runId(), second.execution().startFromRunId(), "the next step starts from the accepted build, not from a retry of it");
        assertEquals("1".repeat(40), second.execution().startFromHead());
        acceptStep(id, "2".repeat(40));

        assertEquals(2, heldCommands.size(), "accepting spends no build");
        WorkItemEvent item = store.load(id);
        assertEquals("deliver", item.phase());
        assertEquals(second.runId(), item.progress().execution().runId());
        assertEquals("2".repeat(40), item.progress().execution().head());
        assertNotNull(item.progress().execution().acceptance(), "delivery knows the build was accepted, not verified");
        assertFalse(item.progress().execution().verification().passed());
        assertEquals(2, item.progress().steps());
        assertEquals(1, count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=? AND run_id=?", id, second.runId()));
        assertEquals(2, milestones(id, "VERIFY_ACCEPTED"));
        assertEquals(2, milestones(id, "STEP_COMPLETED"));
    }
}
