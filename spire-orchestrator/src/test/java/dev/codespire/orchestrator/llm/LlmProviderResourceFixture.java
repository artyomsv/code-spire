package dev.codespire.orchestrator.llm;

import dev.codespire.orchestrator.factory.TestPoolKeys;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;

import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

/** A stand-in vendor, three catalogued models and no provider, before each test of /api/llm-providers. */
abstract class LlmProviderResourceFixture {

    static WireMockServer llm; // stands in for the LLM provider; baseUrl points here

    @Inject
    LlmProviderRegistry registry;

    @Inject
    LlmModelRegistry models;

    @Inject
    javax.sql.DataSource dataSource;

    @BeforeAll
    static void startLlm() {
        llm = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        llm.start();
    }

    @AfterAll
    static void stopLlm() {
        llm.stop();
    }

    @BeforeEach
    void reset() {
        TestPoolKeys.eraseAll(dataSource);
        registry.list().forEach(v -> registry.delete(UUID.fromString(v.id())));
        clearDefaultModel();
        // The default model must be catalogued and priced (LlmProviderModelGuardTest) — idempotent, since
        // this runs before every test in the class and the model name is unique.
        ensureCatalogued("openai", "TEST-MODEL");
        ensureCatalogued("anthropic", "claude-sonnet-4");
        ensureCatalogued("gemini", "gemini-2.5-pro");
        llm.resetAll();
        llm.stubFor(get(urlEqualTo("/models"))
                .willReturn(aResponse().withHeader("Content-Type", "application/json")
                        .withBody("{ \"data\": [] }")));
    }

    void ensureCatalogued(String type, String name) {
        if (models.list().stream().noneMatch(m -> m.name().equals(name))) {
            models.create(new LlmModelInput(type, name, name, "UNMETERED", Map.of(),
                    null, null, null, null, true, java.util.List.of()));
        }
    }

    static Map<String, Object> body(Object apiKey) {
        var m = new java.util.HashMap<String, Object>();
        m.put("name", "OpenAI");
        m.put("type", "openai");
        m.put("baseUrl", llm.baseUrl()); // validator appends /models -> hits the stub
        if (apiKey != null) {
            m.put("apiKey", apiKey);
        }
        return m;
    }

    void clearDefaultModel() {
        try {
            execute("DELETE FROM app_setting WHERE key=?", LlmDefaultModel.KEY);
        } catch (Exception e) {
            throw new IllegalStateException("could not clear the default model", e);
        }
    }

    void execute(String sql, Object... parameters) throws Exception {
        try (java.sql.Connection c = dataSource.getConnection(); var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) ps.setObject(i + 1, parameters[i]);
            ps.executeUpdate();
        }
    }
}
