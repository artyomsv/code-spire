package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.BuildDefaults;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The build setup's agent image is copied into a prepared task, so that its approval covers it. */
@QuarkusTest
@TestSecurity(user = "TEST-prepared-admin", roles = "spire-admin")
class WorkPreparationToolchainIT extends WorkPreparedFixture {

    @Inject
    WorkPreparationSweep sweep;

    @Inject
    BuildDefaults defaults;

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
}
