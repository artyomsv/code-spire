package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunWorkArtifact;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.RunResultSaga;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.*;

/** The plan run's setup and helpers, shared by the plan run tests and the plan review tests. */
abstract class WorkPlanRunFixture extends WorkSpecRunFixture {
    static final String SPEC = WorkSpecRunIT.SPEC;
    static final String SPEC_SHA = WorkPreparation.digest(SPEC);

    @Inject RunResultSaga saga;
    @Inject WorkSourceEffects effects;
    @Inject WorkGateResource gates;
    @Inject WorkDraftResource draftResource;

    static RunWorkArtifact artifact(RunCommand.ExecuteWorkDraftRun command, String text) {
        return new RunWorkArtifact(command.runId(), command.draft(), text, false, Map.of("INPUT", 10L), 3, List.of());
    }

    /** A schema-version-2 plan of the given step titles, bound to the TEST specification. */
    String plan(String digest, List<String> titles) {
        ObjectNode root = mapper.createObjectNode().put("schemaVersion", 2).put("specificationSha256", digest);
        ArrayNode steps = root.putArray("steps");
        for (int n = 0; n < titles.size(); n++)
            steps.addObject().put("id", "TEST-s" + (n + 1)).put("title", titles.get(n)).put("instruction", "TEST-instruction-" + (n + 1))
                    .put("doneWhen", "TEST-done-" + (n + 1));
        return root.toString();
    }

    String plan(int steps) {
        List<String> titles = new ArrayList<>();
        for (int n = 1; n <= steps; n++) titles.add("TEST-step-" + n);
        return plan(SPEC_SHA, titles);
    }

    long milestones(String id, String milestone) {
        return store.history(id).stream().map(EventEnvelope::payload).map(WorkItemEvent.class::cast)
                .filter(event -> milestone.equals(event.milestone())).count();
    }

    WorkItemTransitions.Outcome answer(String id, boolean approve, String note) {
        WorkGate gate = store.load(id).gate();
        return transitions.answer(gate.id(), gate.version(), "TEST-answer-" + UUID.randomUUID(), approve, note, "TEST-spec-admin");
    }

    Response revise(String id, String note) {
        WorkGate gate = store.load(id).gate();
        return gates.revise(gate.id(), new WorkGateResource.Revision(gate.version(), "TEST-revise-" + UUID.randomUUID(), note));
    }

    /** The specification written and approved (by its gate under spec approve), then the plan run started by the sweep. */
    String planRunning(String profile, int number) throws Exception {
        String id = started(profile, number);
        saga.on(artifact(dispatched(), SPEC));
        if ("spec-approve".equals(profile)) assertEquals(200, answer(id, true, null).status());
        assertState(store.load(id), "plan", "awaiting_input", "plan_to_write");
        draftSweep.sweep();
        assertState(store.load(id), "plan", "active", "phase_started");
        return id;
    }

    List<String> postedComments(int number) throws Exception {
        List<String> bodies = new ArrayList<>();
        for (LoggedRequest request : forge.findAll(postRequestedFor(urlEqualTo(issuePath(number) + "/comments"))))
            bodies.add(mapper.readTree(request.getBodyAsString()).path("body").asText());
        return bodies;
    }

    /** The posted plan comment; the specification comment of the same item may be posted beside it. */
    String planComment(int number) throws Exception {
        return postedComments(number).stream().filter(body -> body.startsWith(WorkDraftComments.PLAN_HEAD)).findFirst()
                .orElseThrow(() -> new AssertionError("no plan comment was posted"));
    }

}
