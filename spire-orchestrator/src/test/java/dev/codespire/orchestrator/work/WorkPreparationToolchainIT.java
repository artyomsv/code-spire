package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.HarnessImageResult;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.factory.HarnessCatalogues;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The build setup's agent image is copied into a prepared task, so that its approval covers it. */
@QuarkusTest
@TestSecurity(user = "TEST-prepared-admin", roles = "spire-admin")
class WorkPreparationToolchainIT extends WorkPreparedFixture {

    @Inject
    WorkPreparationSweep sweep;

    @Inject
    BuildDefaults defaults;

    @Inject
    WorkPreparationResource registration;

    @Inject
    HarnessCatalogues catalogues;

    @BeforeEach
    void buildSetup() {
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/main"))
                .willReturn(okJson("{\"name\":\"main\",\"commit\":{\"sha\":\"" + "d".repeat(40) + "\"}}")));
        save("test-java");
    }

    private void save(String toolchain) {
        defaults.save(repository, new BuildDefaults.Input(defaults.get(repository).revision(), "main", "codex", model, null, null,
                List.of(), null, null, toolchain), "TEST-prepared-admin");
    }

    @Test
    void theImageIsCopiedBoundAndLeftAloneByALaterSave() throws Exception {
        String id = admit("assisted", 88);

        sweep.sweep();

        WorkPreparation prepared = store.load(id).preparation();
        assertNotNull(prepared);
        assertEquals("test-java", prepared.toolchain());
        assertNotEquals(prepared.withToolchain(null).binding(), prepared.binding(), "the approval covers it");
        save("");
        assertNull(defaults.get(repository).toolchain());
        assertEquals("test-java", store.load(id).preparation().toolchain());
    }

    /** A hand registration types its own model, so nothing checked it against the setup's image before a person approves it. */
    @Test
    void aTypedModelThatTheImageDoesNotRunOpensNoApproval() throws Exception {
        String id = admit("assisted", 89);
        javaImageRuns("TEST-other-model");

        Response refused = assertThrows(WebApplicationException.class, () -> registration.register(id, typed(id))).getResponse();

        assertEquals(400, refused.getStatus());
        assertEquals(Map.of("reason", "model_not_run_by_harness"), refused.getEntity());
        assertNull(store.load(id).preparation());

        javaImageRuns(model);
        assertEquals(200, registration.register(id, typed(id)).getStatus());
        assertEquals("test-java", store.load(id).preparation().toolchain());
    }

    private WorkPreparationResource.Input typed(String id) {
        WorkPreparation prepared = preparation("TEST-prepared-admin");
        return new WorkPreparationResource.Input(store.history(id).size(), prepared.specification(), prepared.plan(),
                prepared.baseBranch(), prepared.baseCommit(), prepared.harness(), prepared.model());
    }

    private void javaImageRuns(String slug) {
        catalogues.record(new HarnessImageResult.Described("TEST-request", "codex", "TEST-java-image", HarnessImageResult.Status.OK,
                List.of(new HarnessImageResult.Model(slug, slug, "medium", List.of(), true, 1)), null, Instant.now()));
    }

    @AfterEach
    void forgetTheCatalogue() throws Exception {
        executeWith("DELETE FROM harness_catalogue");
    }
}
