package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkArtifact;
import dev.codespire.contract.work.AgentInternet;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.AgentInternetSettings;
import dev.codespire.orchestrator.factory.RunResultSaga;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A written plan is approved with the internet setting its screen shows: the build gets that one, and a save after the
 * plan was begun refuses the approval instead of widening it.
 */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkDraftInternetIT extends WorkSpecRunFixture {

    private static final String SPEC = WorkSpecRunIT.SPEC;

    private static final AgentInternet OPEN = new AgentInternet(AgentInternet.Mode.OPEN, List.of());

    @Inject
    RunResultSaga saga;

    @Inject
    WorkDraftResource screen;

    @Inject
    AgentInternetSettings internet;

    private static RunWorkArtifact artifact(RunCommand.ExecuteWorkDraftRun command, String text) {
        return new RunWorkArtifact(command.runId(), command.draft(), text, false, Map.of("INPUT", 10L), 3, List.of());
    }

    private static String plan() {
        return "{\"schemaVersion\":2,\"specificationSha256\":\"" + WorkPreparation.digest(SPEC) + "\",\"steps\":[{\"id\":\"TEST-s1\","
                + "\"title\":\"TEST-step\",\"instruction\":\"TEST-instruction\",\"doneWhen\":\"TEST-done\"}]}";
    }

    /** The plan written and waiting for its answer. */
    private String planWaiting(int number) throws Exception {
        String id = started("plan-approve", number);
        saga.on(artifact(dispatched(), SPEC));
        draftSweep.sweep();
        saga.on(artifact(dispatched(), plan()));
        assertState(store.load(id), "plan", "waiting_approval", "plan_written");
        return id;
    }

    private void approve(String id) {
        WorkGate gate = store.load(id).gate();
        transitions.answer(gate.id(), gate.version(), "TEST-answer-" + UUID.randomUUID(), true, null, "TEST-spec-admin");
    }

    @Test
    void theBuildGetsTheSettingThatTheApproverSaw() throws Exception {
        internet.save(repository, new AgentInternetSettings.Input(0, "open", List.of()), "TEST-operator");
        String id = planWaiting(141);
        assertEquals(OPEN, screen.read(id).agentInternet());

        approve(id);

        assertEquals(OPEN, store.load(id).preparation().agentInternet());
    }

    @Test
    void aSettingSavedAfterThePlanWasBegunRefusesTheApproval() throws Exception {
        String id = planWaiting(142);
        assertNull(screen.read(id).agentInternet());
        internet.save(repository, new AgentInternetSettings.Input(0, "open", List.of()), "TEST-operator");

        approve(id);

        WorkItemEvent item = store.load(id);
        assertState(item, "plan", "awaiting_input", "draft_setup_changed");
        assertNull(item.preparation());
    }
}
