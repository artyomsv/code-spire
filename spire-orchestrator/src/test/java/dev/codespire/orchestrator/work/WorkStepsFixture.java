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
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.RunCharges;
import dev.codespire.orchestrator.factory.RunResultSaga;
import dev.codespire.orchestrator.factory.RunLaunch;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.*;

/** The plan-step tests' setup: a generated plan of n steps, its builds and verifies, and the refusal answers. */
abstract class WorkStepsFixture extends WorkSpecRunFixture {
    static final String SPEC = WorkSpecRunIT.SPEC;

    @Inject WorkRefusalAnswers refusals;
    @Inject RunResultSaga saga;
    @Inject WorkItemRunBridge bridge;
    @Inject WorkStepTransitions stepTransitions;
    @Inject WorkDelivery delivery;
    @Inject WorkVerifyAcceptances acceptances;
    @Inject WorkGateExpiry expiry;
    @Inject FactoryRunProjection runs;
    @Inject RunCharges charges;
    @Inject WorkStepSummaries summaries;
    @Inject dev.codespire.orchestrator.factory.WorkRunAssembly assembly;

    @BeforeEach
    void stepsSetup() {
        // Verify must be able to pass, so the setup declares the fixture's check.
        defaults.save(repository, new BuildDefaults.Input(defaults.get(repository).revision(), "main", "codex", model, null, null,
                CHECKS, null, BuildDefaults.GENERATED), "TEST-spec-admin");
        twoRunsProfile();
    }

    /**
     * The fixture's profiles, plus TEST-two-runs and TEST-three-runs (autonomous, at most two or three build runs per item) and
     * TEST-build-approve (autonomous, but a build waits for a person).
     */
    void twoRunsProfile() {
        Map<String, WorkPolicyRegistry.Pin> mapping = new HashMap<>();
        // Retain the plan approval profile installed by the draft fixture for Start over.
        policies.get(repository).mappings().forEach((name, profile) ->
                mapping.put(name, new WorkPolicyRegistry.Pin(profile.id(), profile.version())));
        mapping.put("TEST-two-runs", new WorkPolicyRegistry.Pin(stepsProfile("two-runs", "auto", 2).id(), 1));
        mapping.put("TEST-three-runs", new WorkPolicyRegistry.Pin(stepsProfile("three-runs", "auto", 3).id(), 1));
        mapping.put("TEST-build-approve", new WorkPolicyRegistry.Pin(stepsProfile("build-approve", "approve", 5).id(), 1));
        policies.save(repository, new WorkPolicyRegistry.Input(policies.get(repository).revision(),
                new WorkPolicyRegistry.Pin(profiles.get("autonomous").id(), 1), mapping));
    }

    WorkPolicy.Profile stepsProfile(String name, String build, int maxRuns) {
        return profile(name, build, new WorkPolicyLimits(3600, maxRuns, 20, 7200, 2_000_000, 40, Set.of("TEST-sensitive/**")));
    }

    /** A new profile behind the item label TEST-{@code label}, with {@code limits}; every other mapping stays. */
    void relimit(String label, WorkPolicyLimits limits) {
        var policy = policies.get(repository);
        Map<String, WorkPolicyRegistry.Pin> mapping = new HashMap<>();
        policy.mappings().forEach((name, profile) -> mapping.put(name, new WorkPolicyRegistry.Pin(profile.id(), profile.version())));
        mapping.put("TEST-" + label, new WorkPolicyRegistry.Pin(profile(label + "-relimited", "auto", limits).id(), 1));
        policies.save(repository, new WorkPolicyRegistry.Input(policy.revision(),
                new WorkPolicyRegistry.Pin(profiles.get("autonomous").id(), 1), mapping));
    }

    private WorkPolicy.Profile profile(String name, String build, WorkPolicyLimits limits) {
        Map<WorkPolicy.Phase, String> modes = new EnumMap<>(WorkPolicy.Phase.class);
        for (WorkPolicy.Phase phase : WorkPolicy.Phase.values()) modes.put(phase, switch (phase) {
            case DELIVER -> "pr"; case LAND -> "auto_if_green"; case BUILD -> build; default -> "auto";
        });
        UUID id = UUID.randomUUID();
        extraProfiles.add(id);
        return policies.createVersion(new WorkPolicy.Profile(id, "TEST-" + name + "-" + id, 1,
                1_700_000_000 + Math.abs(id.hashCode() % 100_000_000), modes, limits));
    }

    String plan(int steps) {
        ObjectNode root = mapper.createObjectNode().put("schemaVersion", 2).put("specificationSha256", WorkPreparation.digest(SPEC));
        ArrayNode list = root.putArray("steps");
        for (int n = 1; n <= steps; n++)
            list.addObject().put("id", "TEST-s" + n).put("title", "TEST-step-" + n).put("instruction", "TEST-instruction-" + n).put("doneWhen", "TEST-done-" + n);
        return root.toString();
    }

    static RunWorkArtifact artifact(RunCommand.ExecuteWorkDraftRun command, String text) {
        return new RunWorkArtifact(command.runId(), command.draft(), text, false, Map.of("INPUT", 10L), 3, List.of());
    }

    /** A generated item of {@code steps} steps, written, approved, registered, and its first step dispatched. */
    String building(String profile, int number, int steps) throws Exception {
        String id = started(profile, number);
        saga.on(artifact(dispatched(), SPEC));
        draftSweep.sweep();
        saga.on(artifact(dispatched(), plan(steps)));
        assertState(store.load(id), "build", "active", "phase_started");
        dispatcher.drain();
        return id;
    }

    RunCommand.ExecuteWorkRun last() {
        return heldCommands.getLast();
    }

    /** What the run worker reports when the step's build reached {@code head}, with the step's decision. */
    RunResult.RunWorkReady ready(RunCommand.ExecuteWorkRun command, String head, String decision) {
        return new RunResult.RunWorkReady(command.runId(), command.work(), head, List.of("TEST-task.txt"), Map.of("INPUT", 1L), 9)
                .withStepSummary(new StepSummary(List.of(decision), List.of(), List.of()))
                .withStartFromHead(command.execution().startFromHead());
    }

    /** The current step's build reaches {@code head}, its verify passes, and the next step (if any) is dispatched. */
    void passStep(String id, String head, String decision) {
        saga.on(ready(last(), head, decision));
        assertEquals("verify", store.load(id).phase());
        verifier.drain();
        verifyResults.apply(passed(verifies.getLast()));
        dispatcher.drain();
    }

    void failVerify(String id, String head, String decision) {
        saga.on(ready(last(), head, decision));
        verifier.drain();
        verifyResults.apply(failed(verifies.getLast()));
        assertState(store.load(id), "verify", "waiting_approval", "verify_failed");
    }

    WorkItemTransitions.Outcome retry(String id) {
        return answer(id, true);
    }

    WorkItemTransitions.Outcome answer(String id, boolean approve) {
        WorkGate gate = store.load(id).gate();
        return transitions.answer(gate.id(), gate.version(), "TEST-answer-" + UUID.randomUUID(), approve, "TEST answer", "TEST-spec-admin");
    }

    static RunResult.RunFailed runFailed(RunCommand.ExecuteWorkRun command, String cause) {
        return new RunResult.RunFailed(command.runId(), cause, "TEST " + cause, false, null, List.of());
    }

    long milestones(String id, String milestone) {
        return store.history(id).stream().map(EventEnvelope::payload).map(WorkItemEvent.class::cast)
                .filter(event -> milestone.equals(event.milestone())).count();
    }

    List<Integer> integers(String sql, String id) throws Exception {
        List<Integer> values = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) values.add(rs.getInt(1)); }
        }
        return values;
    }

    RunResult.RunFinished refused() {
        String path = ".github/workflows/ci.yml";
        return new RunResult.RunFinished(last().runId(), null, List.of(path),
                List.of(new RunResult.BlockedChange(path, "MODIFIED")), Map.of("INPUT", 1L), false, List.of());
    }

    void deliverRefusal(WorkGate gate, int status, String reason) {
        var answer = new WorkGateResource.RefusalAnswer(gate.version(), gate.generation(), gate.refusal().attemptId(), "TEST-deliver", null);
        given().contentType("application/json").body(answer).post("/api/approvals/" + gate.id() + "/deliver-refusal")
                .then().statusCode(status).body("reason", equalTo(reason));
    }

    void retryRefusal(WorkGate gate, int status, String reason) {
        var answer = new WorkGateResource.RefusalAnswer(gate.version(), gate.generation(), gate.refusal().attemptId(), "TEST-retry", null);
        given().contentType("application/json").body(answer).post("/api/approvals/" + gate.id() + "/retry-refusal")
                .then().statusCode(status).body("reason", equalTo(reason));
    }

    List<RunCommand.PublishWorkRun> capturePermits() {
        List<RunCommand.PublishWorkRun> permits = new ArrayList<>();
        QuarkusMock.installMockForType(new WorkPublicationTransport() {
            @Override public RunLaunch.Outcome publish(RunCommand.PublishWorkRun command) {
                permits.add(command);
                return new RunLaunch.Dispatched();
            }
            @Override public void cancel(String runId) { fail("Unexpected cancellation of " + runId); }
        }, WorkPublicationTransport.class);
        return permits;
    }
}
