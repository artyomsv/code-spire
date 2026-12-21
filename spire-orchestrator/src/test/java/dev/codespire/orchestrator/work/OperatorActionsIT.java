package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkArtifact;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.factory.RunLaunch;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.test.junit.QuarkusMock;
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
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class OperatorActionsIT extends WorkSpecRunFixture {
    private static final String ACTION = "Require individual jobs in the ruleset and check a fresh pull request.";
    private static final String OMITTED = "Skipped .github/workflows/ci.yml comment";

    @Inject WorkDraftResource drafts;
    @Inject WorkSourceEffects effects;
    @Inject RunResultSaga saga;
    @Inject WorkDelivery delivery;
    @Inject FactoryRunProjection runs;

    @Test
    void approvalCarriesManualWorkToThePullRequestWithoutRunningIt() throws Exception {
        defaults.save(repository, new BuildDefaults.Input(defaults.get(repository).revision(), "main", "codex", model, null, null,
                CHECKS, null, BuildDefaults.GENERATED), "TEST-spec-admin");
        String id = started("plan-approve", 781);
        write(dispatched(), WorkSpecRunIT.SPEC);
        draftSweep.sweep();
        RunCommand.ExecuteWorkDraftRun draft = dispatched();
        ObjectNode root = mapper.createObjectNode().put("schemaVersion", 2)
                .put("specificationSha256", WorkPreparation.digest(WorkSpecRunIT.SPEC));
        root.putArray("steps").add(PlanRulesTest.step(1));
        root.putArray("operatorActions").add(ACTION);
        write(draft, root.toString());
        assertEquals(List.of(ACTION), drafts.read(id).plan().operatorActions());
        assertTrue(effects.dispatch(WorkSourceEffects.draftId(draft.draft().attemptId())));
        forge.verify(postRequestedFor(urlEqualTo(issuePath(781) + "/comments"))
                .withRequestBody(containing("Operator actions")).withRequestBody(containing(ACTION)));
        WorkGate gate = store.load(id).gate();
        assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-approve", true, null, "TEST-spec-admin").status());
        WorkItemEvent item = store.load(id);
        assertEquals(1, item.steps().total());
        assertEquals(List.of(ACTION), transitions.observe(item).artifacts().operatorActions());
        buildAndDeliver(id);
    }

    private void write(RunCommand.ExecuteWorkDraftRun draft, String text) {
        assertTrue(draft.execution().prompt().contains("TEST-sensitive/**"));
        assertTrue(draft.execution().prompt().contains(".github/workflows/**"));
        saga.on(new RunWorkArtifact(draft.runId(), draft.draft(), text, false, Map.of("INPUT", 10L), 3, List.of()));
    }

    private void buildAndDeliver(String id) {
        dispatcher.drain();
        RunCommand.ExecuteWorkRun run = heldCommands.getLast();
        assertFalse(run.execution().prompt().contains(ACTION));
        assertTrue(run.execution().prompt().contains("TEST-sensitive/**"));
        saga.on(new RunResult.RunWorkReady(run.runId(), run.work(), "b".repeat(40), List.of("TEST-result"), Map.of("INPUT", 7L), 9)
                .withStepSummary(new StepSummary(List.of(), List.of(), List.of(OMITTED))));
        UUID attempt = verifyPassed(id);
        dispatcher.drain();
        verifier.drain();
        assertEquals(1, heldCommands.size());
        assertEquals(1, verifies.size());
        assertEquals(1, store.load(id).progress().steps());
        assertEquals(1, store.load(id).progress().runs());
        publish(attempt, run.runId());
    }

    private void publish(UUID attempt, String runId) {
        QuarkusMock.installMockForType(new WorkPublicationTransport() {
            @Override public RunLaunch.Outcome publish(RunCommand.PublishWorkRun command) {
                assertEquals(runId, command.runId());
                return new RunLaunch.Dispatched();
            }
            @Override public void cancel(String id) { fail("Unexpected cancellation"); }
        }, WorkPublicationTransport.class);
        String pulls = "/repos/" + scope + "/pulls";
        forge.stubFor(get(urlPathEqualTo(pulls)).willReturn(okJson("[]")));
        forge.stubFor(post(urlPathEqualTo(pulls)).willReturn(okJson(
                "{\"number\":901,\"html_url\":\"https://example.invalid/TEST-pull/901\",\"draft\":false}")));
        delivery.advance(attempt);
        String branch = runs.find(runId).orElseThrow().branch();
        saga.on(new RunResult.RunFinished(runId, "refs/heads/" + branch, List.of("TEST-result"), List.of(), Map.of("INPUT", 7L), false, List.of()));
        delivery.advance(attempt);
        forge.verify(1, postRequestedFor(urlPathEqualTo(pulls)).withRequestBody(containing("1. TEST-step-1"))
                .withRequestBody(containing(OMITTED)).withRequestBody(containing("Outstanding operator actions"))
                .withRequestBody(containing(ACTION)));
    }
}
