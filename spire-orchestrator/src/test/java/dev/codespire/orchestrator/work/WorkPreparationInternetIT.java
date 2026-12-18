package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.AgentInternet;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.AgentInternetSettings;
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

/** The repository's internet setting is copied into a prepared task, so that its approval covers it. */
@QuarkusTest
@TestSecurity(user = "TEST-prepared-admin", roles = "spire-admin")
class WorkPreparationInternetIT extends WorkPreparedFixture {

    @Inject
    WorkPreparationSweep sweep;

    @Inject
    BuildDefaults defaults;

    @Inject
    AgentInternetSettings internet;

    @BeforeEach
    void buildSetup() {
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/branches/main"))
                .willReturn(okJson("{\"name\":\"main\",\"commit\":{\"sha\":\"" + "d".repeat(40) + "\"}}")));
        defaults.save(repository, new BuildDefaults.Input(0, "main", "codex", model), "TEST-prepared-admin");
    }

    @Test
    void theSettingIsCopiedBoundAndLeftAloneByALaterSave() throws Exception {
        internet.save(repository, new AgentInternetSettings.Input(0, "hosts", List.of("registry.example.test")), "TEST-operator");
        String id = admit("assisted", 86);

        sweep.sweep();

        WorkPreparation prepared = store.load(id).preparation();
        assertNotNull(prepared);
        AgentInternet listed = new AgentInternet(AgentInternet.Mode.HOSTS, List.of("registry.example.test"));
        assertEquals(listed, prepared.agentInternet());
        assertNotEquals(prepared.withAgentInternet(null).binding(), prepared.binding(), "the approval covers it");
        internet.save(repository, new AgentInternetSettings.Input(1, "open", List.of()), "TEST-operator");
        assertEquals(listed, store.load(id).preparation().agentInternet());
    }
}
