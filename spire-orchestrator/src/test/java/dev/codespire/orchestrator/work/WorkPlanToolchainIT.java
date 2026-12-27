package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.HarnessImageResult;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.factory.HarnessCatalogues;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The agent image of a plan the factory wrote: the approval binds it and the first step runs in it (artyomsv/code-spire#634). */
@QuarkusTest
@TestSecurity(user = "TEST-spec-admin", roles = "spire-admin")
class WorkPlanToolchainIT extends WorkPlanRunFixture {

    private static final String JAVA_IMAGE = "TEST-java-image";

    @Inject
    HarnessCatalogues catalogues;

    @BeforeEach
    void javaSetup() {
        save("test-java");
    }

    @AfterEach
    void forgetTheCatalogue() throws Exception {
        executeWith("DELETE FROM harness_catalogue");
    }

    private void save(String toolchain) {
        defaults.save(repository, new BuildDefaults.Input(defaults.get(repository).revision(), "main", "codex", model, null, null,
                List.of(), null, BuildDefaults.GENERATED, toolchain), "TEST-spec-admin");
    }

    @Test
    void theApprovedPlanBuildsInTheImageOfTheSetupAndItsDraftsDoNot() throws Exception {
        String id = planRunning("plan-approve", 151);
        RunCommand.ExecuteWorkDraftRun planRun = dispatched();
        assertEquals(factoryConfig.configuredAgentImages().get("codex"), planRun.execution().agentImage(), "a plan compiles nothing");
        saga.on(artifact(planRun, plan(2)));
        WorkDraftResource.View shown = draftResource.read(id);
        assertEquals("test-java", shown.toolchain());
        assertFalse(shown.setupChanged());

        assertEquals(200, answer(id, true, null).status());
        dispatcher.drain();

        WorkPreparation prepared = store.load(id).preparation();
        assertEquals("test-java", prepared.toolchain());
        assertEquals(JAVA_IMAGE, heldCommands.getLast().execution().agentImage());
        assertEquals(prepared.binding(), heldCommands.getLast().work().preparationBinding());
        save("");
        assertFalse(draftResource.read(id).setupChanged(), "a registered plan has its own binding, which a later save leaves alone");
    }

    /** The screen must not show the new image as what is approved: the approval is refused. */
    @Test
    void aSetupSavedAfterThePlanWasMadeIsSaidBeforeTheApproval() throws Exception {
        String id = planRunning("plan-approve", 152);
        saga.on(artifact(dispatched(), plan(1)));
        save("");

        assertTrue(draftResource.read(id).setupChanged());

        answer(id, true, null);
        assertState(store.load(id), "plan", "awaiting_input", "draft_setup_changed");
        assertNull(store.load(id).preparation());
    }

    /** The Java image runs the model and the harness's own image, which writes the specification, no longer does. */
    @Test
    void noSpecificationIsBoughtWithAModelItsImageDoesNotRun() throws Exception {
        String id = admit("plan-approve", 153);
        runs(factoryConfig.configuredAgentImages().get("codex"), "TEST-other-model");
        runs(JAVA_IMAGE, model);

        assertEquals("model_not_run_by_harness", draftSweep.start(id));

        assertState(store.load(id), "spec", "awaiting_input", "specification_to_write");
        assertTrue(draftRuns.isEmpty());
    }

    private void runs(String image, String slug) {
        catalogues.record(new HarnessImageResult.Described("TEST-request", "codex", image, HarnessImageResult.Status.OK,
                List.of(new HarnessImageResult.Model(slug, slug, "medium", List.of(), true, 1)), null, Instant.now()));
    }
}
