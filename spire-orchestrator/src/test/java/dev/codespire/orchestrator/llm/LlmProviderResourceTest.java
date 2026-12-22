package dev.codespire.orchestrator.llm;

import dev.codespire.orchestrator.factory.TestPoolKeys;
import io.quarkus.test.security.TestSecurity;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.when;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

/**
 * The /api/llm-providers REST layer: create validates the key against the provider
 * (a WireMock /models stub), the key is never returned, an unsupported type or a
 * rejected key is a 400, and the default can be switched.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class LlmProviderResourceTest {

    private static WireMockServer llm; // stands in for the LLM provider; baseUrl points here

    @Inject
    LlmProviderRegistry registry;

    @Inject
    LlmModelRegistry models;

    @Inject
    dev.codespire.orchestrator.repository.RepositoryRegistry repositories;

    @Inject
    javax.sql.DataSource dataSource;

    private static final String NAMING_WORKSPACE = "TEST-llm-provider-delete";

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

    private void ensureCatalogued(String type, String name) {
        if (models.list().stream().noneMatch(m -> m.name().equals(name))) {
            models.create(new LlmModelInput(type, name, name, "UNMETERED", Map.of(),
                    null, null, null, null, true, java.util.List.of()));
        }
    }

    private static Map<String, Object> body(Object apiKey) {
        var m = new java.util.HashMap<String, Object>();
        m.put("name", "OpenAI");
        m.put("type", "openai");
        m.put("baseUrl", llm.baseUrl()); // validator appends /models -> hits the stub
        if (apiKey != null) {
            m.put("apiKey", apiKey);
        }
        return m;
    }

    @Test
    void createsValidatesTheKeyAndFirstIsDefault() throws Exception {
        given().contentType("application/json").body(body("sk-good"))
                .when().post("/api/llm-providers")
                .then().statusCode(201)
                .body("usableKeys", is(1))
                .body("isDefault", is(true))     // no default yet, so it becomes one
                .body("apiKey", nullValue())     // key never returned
                .body("id", notNullValue());
        assertTrue(defaultModel().isEmpty(), "the first provider becomes the default with no model; the operator picks one");
    }

    @Test
    void rejectsAKeyTheProviderDoesNotAccept() {
        llm.stubFor(get(urlEqualTo("/models")).willReturn(aResponse().withStatus(401)));
        given().contentType("application/json").body(body("sk-bad"))
                .when().post("/api/llm-providers").then().statusCode(400);
    }

    @Test
    void rejectsAnUnsupportedType() {
        var b = body("sk-good");
        b.put("type", "cohere"); // not a supported provider type
        given().contentType("application/json").body(b)
                .when().post("/api/llm-providers").then().statusCode(400);
    }

    @Test
    void createsAnAnthropicProviderValidatingItsKey() {
        var b = body("sk-ant");
        b.put("type", "anthropic");
        given().contentType("application/json").body(b)
                .when().post("/api/llm-providers")
                .then().statusCode(201).body("type", is("anthropic")).body("apiKey", nullValue());
    }

    @Test
    void createsAGeminiProviderValidatingItsKey() {
        var b = body("gk-1");
        b.put("type", "gemini");
        given().contentType("application/json").body(b)
                .when().post("/api/llm-providers")
                .then().statusCode(201).body("type", is("gemini")).body("apiKey", nullValue());
    }

    @Test
    void requiresAKeyOnCreate() {
        given().contentType("application/json").body(body(null))
                .when().post("/api/llm-providers").then().statusCode(400);
    }

    @Test
    void listNeverReturnsTheKey() {
        given().contentType("application/json").body(body("sk-secret"))
                .when().post("/api/llm-providers").then().statusCode(201);
        when().get("/api/llm-providers")
                .then().statusCode(200)
                .body("[0].usableKeys", is(1))
                .body("[0].apiKey", nullValue())
                .body(not(containsString("sk-secret")));
    }

    /** The keys' migration makes providers that are not the default, so "the first row" is not "no default". */
    @Test
    void aProviderCreatedWhileNoneIsTheDefaultBecomesIt() throws Exception {
        execute("INSERT INTO llm_provider (id, name, type, base_url, enabled, is_default)"
                + " VALUES (?, 'TEST-made-by-migration', 'openai', ?, TRUE, FALSE)", UUID.randomUUID(), llm.baseUrl());

        given().contentType("application/json").body(body("TEST-key"))
                .when().post("/api/llm-providers").then().statusCode(201).body("isDefault", is(true));
        given().contentType("application/json").body(body("TEST-key"))
                .when().post("/api/llm-providers").then().statusCode(201).body("isDefault", is(false));
    }

    @Test
    void setDefaultSwitchesTheDefault() throws Exception {
        String first = given().contentType("application/json").body(body("sk-1"))
                .when().post("/api/llm-providers").then().statusCode(201)
                .extract().path("id");
        String second = given().contentType("application/json").body(body("sk-2"))
                .when().post("/api/llm-providers").then().statusCode(201)
                .extract().path("id");

        // first is the default; switch to second
        given().contentType("application/json").body(Map.of("model", "TEST-MODEL"))
                .when().put("/api/llm-providers/" + second + "/default")
                .then().statusCode(200).body("isDefault", is(true));
        assertEquals(Optional.of("TEST-MODEL"), defaultModel(), "the model is written with the default provider");
        when().get("/api/llm-providers/" + first)
                .then().statusCode(200).body("isDefault", is(false));
    }

    @Test
    void defaultWithoutAModelIs400() {
        String id = given().contentType("application/json").body(body("sk-1"))
                .when().post("/api/llm-providers").then().statusCode(201).extract().path("id");

        given().contentType("application/json").body(Map.of())
                .when().put("/api/llm-providers/" + id + "/default")
                .then().statusCode(400).body(containsString("model is required"));
    }

    /** Replacing an enabled default through create needs the new default's model in the same request. */
    @Test
    void createWithIsDefaultWhileADefaultExistsNeedsAModel() throws Exception {
        given().contentType("application/json").body(body("sk-1"))
                .when().post("/api/llm-providers").then().statusCode(201);
        Map<String, Object> withoutModel = body("sk-2");
        withoutModel.put("isDefault", true);

        given().contentType("application/json").body(withoutModel)
                .when().post("/api/llm-providers").then().statusCode(400).body(containsString("defaultModel"));

        Map<String, Object> withModel = body("sk-3");
        withModel.put("isDefault", true);
        withModel.put("defaultModel", "TEST-MODEL");
        given().contentType("application/json").body(withModel)
                .when().post("/api/llm-providers").then().statusCode(201).body("isDefault", is(true));
        assertEquals(Optional.of("TEST-MODEL"), defaultModel());
    }

    /** A provider's vendor is fixed: the models chosen for it are of that vendor. */
    @Test
    void providerTypeCannotChangeIs400() {
        String id = given().contentType("application/json").body(body("sk-1"))
                .when().post("/api/llm-providers").then().statusCode(201).extract().path("id");
        Map<String, Object> other = body(null);
        other.put("type", "anthropic");

        given().contentType("application/json").body(other)
                .when().put("/api/llm-providers/" + id)
                .then().statusCode(400).body(containsString("Provider type cannot change"));
    }

    @Test
    void anUpdateKeepsTheProvidersKeys() {
        String id = given().contentType("application/json").body(body("sk-keep"))
                .when().post("/api/llm-providers").then().statusCode(201).extract().path("id");
        given().contentType("application/json").body(body(null))
                .when().put("/api/llm-providers/" + id)
                .then().statusCode(200).body("usableKeys", is(1));
    }

    /** Refused, not ignored: the caller would believe that the key was replaced. Nothing else is written either. */
    @Test
    void anUpdateWithAKeyIsSentToTheKeysOwnPath() {
        String id = given().contentType("application/json").body(body("TEST-key"))
                .when().post("/api/llm-providers").then().statusCode(201).extract().path("id");
        Map<String, Object> withKey = body("TEST-other-key");
        withKey.put("name", "TEST-renamed");

        given().contentType("application/json").body(withKey)
                .when().put("/api/llm-providers/" + id)
                .then().statusCode(400)
                .body(equalTo("Update the key itself: PUT /api/llm-providers/" + id + "/keys/{keyId}"));

        when().get("/api/llm-providers/" + id).then().body("name", is("OpenAI"));
    }

    /** A switched-off provider's keys are not usable, whatever state they are in themselves. */
    @Test
    void aSwitchedOffProviderHasNoUsableKeys() {
        Map<String, Object> off = body("TEST-key");
        off.put("enabled", false);

        given().contentType("application/json").body(off)
                .when().post("/api/llm-providers").then().statusCode(201).body("usableKeys", is(0));
    }

    /** Its keys go with it: one no run used is deleted, one picked lately is erased and keeps its name for history. */
    @Test
    void deletingAProviderDeletesOrErasesItsSwitchedOffKeys() throws Exception {
        String id = given().contentType("application/json").body(body("TEST-key"))
                .when().post("/api/llm-providers").then().statusCode(201).extract().path("id");
        UUID provider = UUID.fromString(id);
        UUID unused = TestPoolKeys.addTo(provider, "TEST-unused-" + UUID.randomUUID(), "TEST-key");
        UUID used = TestPoolKeys.addTo(provider, "TEST-used-" + UUID.randomUUID(), "TEST-key");
        execute("UPDATE harness_credential SET last_used_at = now() WHERE id = ?", used);
        execute("UPDATE harness_credential SET enabled = FALSE WHERE provider_id = ?", provider);

        given().when().delete("/api/llm-providers/" + id).then().statusCode(204);

        when().get("/api/llm-providers/" + id).then().statusCode(404);
        assertEquals("gone", keyState(unused));
        assertEquals("erased", keyState(used));
    }

    private String keyState(UUID key) throws Exception {
        try (java.sql.Connection c = dataSource.getConnection(); java.sql.PreparedStatement ps = c.prepareStatement(
                "SELECT erased_at IS NOT NULL AND api_key IS NULL FROM harness_credential WHERE id=?")) {
            ps.setObject(1, key);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                return !rs.next() ? "gone" : rs.getBoolean(1) ? "erased" : "live";
            }
        }
    }

    /**
     * A provider a repository reviews with cannot be deleted: the answer names the repository, so the
     * operator knows what to change first, and the provider row is left exactly as it was.
     */
    @Test
    void deletingAProviderARepositoryNamesIsRefusedAndNamesTheRepository() throws Exception {
        String id = given().contentType("application/json").body(body("sk-named"))
                .when().post("/api/llm-providers").then().statusCode(201).extract().path("id");
        UUID repository = repositories.create(new dev.codespire.orchestrator.repository.RepositoryInput(
                "github", "https://github.example.invalid", NAMING_WORKSPACE, "TEST-repo", true, null, null)).id();
        execute("UPDATE repository SET review_llm_provider_id=?, review_llm_model='TEST-MODEL' WHERE id=?", UUID.fromString(id), repository);

        given().when().delete("/api/llm-providers/" + id)
                .then().statusCode(409).body(org.hamcrest.Matchers.containsString(NAMING_WORKSPACE + "/TEST-repo"));
        when().get("/api/llm-providers/" + id).then().statusCode(200).body("usableKeys", is(1));
    }

    /** A switched-on key may be picked at this moment. The refusal keeps every key, the switched-off ones included. */
    @Test
    void deletingAProviderWithASwitchedOnKeyIsRefusedAndKeepsEveryKey() throws Exception {
        String id = given().contentType("application/json").body(body("TEST-key"))
                .when().post("/api/llm-providers").then().statusCode(201).extract().path("id");
        UUID provider = UUID.fromString(id);
        UUID off = TestPoolKeys.addTo(provider, "TEST-off-" + UUID.randomUUID(), "TEST-key");
        // First in the order the delete takes them, so it is gone already when the switched-on key refuses.
        UUID first = new UUID(0L, 1L);
        execute("DELETE FROM harness_credential WHERE id = ?", first);
        execute("UPDATE harness_credential SET enabled = FALSE, id = ? WHERE id = ?", first, off);

        given().when().delete("/api/llm-providers/" + id)
                .then().statusCode(409).body(equalTo("provider_has_active_keys"));

        when().get("/api/llm-providers/" + id).then().statusCode(200).body("usableKeys", is(1));
        assertEquals("live", keyState(first));
        execute("DELETE FROM harness_credential WHERE id = ?", first);
    }

    /** The repository goes first: the next reset deletes every provider, and this one is still named. */
    @AfterEach
    void removeTheNamingRepository() throws Exception {
        execute("DELETE FROM repository_registration_bridge WHERE target=?", NAMING_WORKSPACE + "/TEST-repo");
        execute("DELETE FROM repository_account WHERE repository_id IN (SELECT id FROM repository WHERE workspace=?)",
                NAMING_WORKSPACE);
        execute("DELETE FROM repository WHERE workspace=?", NAMING_WORKSPACE);
    }

    private Optional<String> defaultModel() throws Exception {
        try (java.sql.Connection c = dataSource.getConnection();
             java.sql.PreparedStatement ps = c.prepareStatement("SELECT value FROM app_setting WHERE key=?")) {
            ps.setString(1, LlmDefaultModel.KEY);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getString(1)) : Optional.empty();
            }
        }
    }

    private void clearDefaultModel() {
        try {
            execute("DELETE FROM app_setting WHERE key=?", LlmDefaultModel.KEY);
        } catch (Exception e) {
            throw new IllegalStateException("could not clear the default model", e);
        }
    }

    private void execute(String sql, Object... parameters) throws Exception {
        try (java.sql.Connection c = dataSource.getConnection(); var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) ps.setObject(i + 1, parameters[i]);
            ps.executeUpdate();
        }
    }

    @Test
    void rejectsAPrivateBaseUrlIsRelaxedInTest() {
        // %test sets allow-insecure-provider-urls=true, so localhost passes — the
        // create succeeds against the WireMock (guard behavior itself is covered by
        // ProviderUrlValidationTest).
        given().contentType("application/json").body(body("sk-good"))
                .when().post("/api/llm-providers").then().statusCode(equalTo(201));
    }
}
