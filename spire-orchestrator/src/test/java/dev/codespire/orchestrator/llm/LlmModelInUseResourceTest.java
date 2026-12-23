package dev.codespire.orchestrator.llm;

import io.quarkus.test.security.TestSecurity;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/** A model that the default provider reviews with cannot be deleted or renamed, and the answer says why. */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class LlmModelInUseResourceTest extends LlmModelResourceFixture {

    /** Every test here ends with a default provider that has a key. The next suite must not start with it. */
    @AfterEach
    void leaveNoProvider() {
        clean();
    }

    /**
     * The hazard this ordering fixes. A sibling test class that leaves a provider behind used to make
     * clean() throw, so whether this class passed depended on which class ran first. Creating the
     * collision explicitly here means a revert of clean()'s provider-first ordering fails on purpose
     * rather than waiting for an unlucky class order in CI.
     */
    @Test
    void cleanSucceedsEvenWhenAProviderStillReferencesACataloguedModel() {
        registry.create(new LlmModelInput("openai", "TEST-CLEAN-COLLISION", "TEST clean collision",
                "METERED", Map.of("INPUT", 200_000L, "OUTPUT", 400_000L),
                null, null, null, Map.of(), true, java.util.List.of()));
        providers.create(new LlmProviderInput("TEST provider", "openai", "http://example.invalid",
                "sk-test", 0.2, null, true, true, "TEST-CLEAN-COLLISION"));

        assertDoesNotThrow(this::clean);
    }

    /**
     * Before this task the registry's in-use guard threw IllegalStateException straight past the
     * resource, so the API answered 500 for a condition the caller can act on. It must answer 409 with
     * the message intact — the message already names the model and how many providers use it.
     */
    @Test
    void deletingAModelInUseByAProviderAnswersConflictNotServerError() {
        registry.create(new LlmModelInput("openai", "TEST-IN-USE", "TEST in use",
                "METERED", Map.of("INPUT", 200_000L, "OUTPUT", 400_000L),
                null, null, null, Map.of(), true, java.util.List.of()));
        String modelId = registry.list().stream()
                .filter(m -> m.name().equals("TEST-IN-USE")).findFirst().orElseThrow().id();
        providers.create(new LlmProviderInput("TEST provider", "openai", "http://example.invalid",
                "sk-test", 0.2, null, true, true, "TEST-IN-USE"));

        given().when().delete("/api/llm-models/" + modelId)
                .then().statusCode(409).body(containsString("TEST-IN-USE"));
    }

    /**
     * Companion to the delete test above, for the rename guard update() gained after it. Before
     * this fix, update() had no catch for the registry's in-use IllegalStateException (unlike
     * delete(), which already had one) — the guard's message never reached the client, and a
     * caller saw a bodiless 500 instead of the actionable refusal the registry produced. Asserting
     * the body, not just the status, is the point: a status-only check cannot tell a mapped 409
     * from an unmapped one wearing the right number by coincidence.
     */
    @Test
    void renamingAModelInUseByAProviderAnswersConflictNotServerError() {
        registry.create(new LlmModelInput("openai", "TEST-RENAME-CONFLICT", "TEST rename conflict",
                "METERED", Map.of("INPUT", 200_000L, "OUTPUT", 400_000L),
                null, null, null, Map.of(), true, java.util.List.of()));
        String modelId = registry.list().stream()
                .filter(m -> m.name().equals("TEST-RENAME-CONFLICT")).findFirst().orElseThrow().id();
        providers.create(new LlmProviderInput("TEST-RENAME-CONFLICT-PROVIDER", "openai",
                "http://example.invalid", "sk-test", 0.2, null, true, true, "TEST-RENAME-CONFLICT"));

        given().contentType(ContentType.JSON)
                .body(Map.of("type", "openai", "name", "TEST-RENAME-CONFLICT-NEW",
                        "label", "TEST rename conflict", "pricingMode", "METERED",
                        "rates", Map.of("INPUT", 200_000, "OUTPUT", 400_000)))
                .when().put("/api/llm-models/" + modelId)
                .then().statusCode(409)
                .body(containsString("TEST-RENAME-CONFLICT"))
                .body(containsString("Choose another model there first"));
    }
}
