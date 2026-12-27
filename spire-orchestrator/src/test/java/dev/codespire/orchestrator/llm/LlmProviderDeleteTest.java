package dev.codespire.orchestrator.llm;

import dev.codespire.orchestrator.factory.TestPoolKeys;
import io.quarkus.test.security.TestSecurity;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.when;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.is;

/** What deleting a provider does to its keys, and what keeps it from being deleted. */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class LlmProviderDeleteTest extends LlmProviderResourceFixture {

    @Inject
    dev.codespire.orchestrator.repository.RepositoryRegistry repositories;

    private static final String NAMING_WORKSPACE = "TEST-llm-provider-delete";

    /** The repository goes first: the next reset deletes every provider, and this one is still named. */
    @AfterEach
    void removeTheNamingRepository() throws Exception {
        execute("DELETE FROM repository_registration_bridge WHERE target=?", NAMING_WORKSPACE + "/TEST-repo");
        execute("DELETE FROM repository_account WHERE repository_id IN (SELECT id FROM repository WHERE workspace=?)",
                NAMING_WORKSPACE);
        execute("DELETE FROM repository WHERE workspace=?", NAMING_WORKSPACE);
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

    private String keyState(UUID key) throws Exception {
        try (java.sql.Connection c = dataSource.getConnection(); java.sql.PreparedStatement ps = c.prepareStatement(
                "SELECT erased_at IS NOT NULL AND api_key IS NULL FROM harness_credential WHERE id=?")) {
            ps.setObject(1, key);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                return !rs.next() ? "gone" : rs.getBoolean(1) ? "erased" : "live";
            }
        }
    }
}
