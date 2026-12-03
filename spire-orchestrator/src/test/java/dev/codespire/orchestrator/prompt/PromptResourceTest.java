package dev.codespire.orchestrator.prompt;

import io.quarkus.test.security.TestSecurity;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.is;

@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class PromptResourceTest {

    @Test
    void listReturnsTheThreeCallsAndTheFourLensAdditions() {
        given().when().get("/api/prompts")
                .then().statusCode(200).body("size()", is(7))
                .body("kind", hasItems("review", "reconcile", "followup", "lens-security", "lens-correctness",
                        "lens-rules", "lens-tests"));
    }

    /** A lens addition is plain lines: a body is refused with a 400 and nothing is stored. */
    @Test
    void putRefusesALensAdditionWithABody() {
        given().contentType("application/json")
                .body("{\"system\":\"- TEST check\",\"body\":\"TEST body\"}")
                .when().put("/api/prompts/lens-rules")
                .then().statusCode(400).body(containsString("A lens addition has no body."));
        given().when().get("/api/prompts/lens-rules").then().statusCode(200).body("customized", is(false));
    }

    @Test
    void aLensAdditionSavesAndShowsItsLockedBase() {
        given().contentType("application/json")
                .body("{\"system\":\"- TEST check\",\"body\":\"\"}")
                .when().put("/api/prompts/lens-security")
                .then().statusCode(200).body("customized", is(true))
                .body("lockedSuffixPreview", containsString("Security lens:"));
        given().when().delete("/api/prompts/lens-security").then().statusCode(204);
    }

    @Test
    void putRejectsMissingRequiredVariable() {
        given().contentType("application/json")
                .body("{\"system\":\"s\",\"body\":\"no diff here\"}")
                .when().put("/api/prompts/review")
                .then().statusCode(400).body(containsString("diff"));
    }

    /** The REVIEW preview at a repository scope shows that scope's lens addition under its lens. */
    @Test
    void aReviewPreviewShowsTheScopesLensAdditions() {
        given().contentType("application/json").body("{\"system\":\"- TEST-preview-rule\",\"body\":\"\"}")
                .when().put("/api/prompts/lens-rules?scope=acme/preview-test").then().statusCode(200);
        try {
            given().contentType("application/json").body("{\"system\":\"TEST persona\",\"body\":\"{{diff}}\"}")
                    .when().post("/api/prompts/review/preview?scope=acme/preview-test")
                    .then().statusCode(200).body("system", containsString("- TEST-preview-rule"));
        } finally {
            given().when().delete("/api/prompts/lens-rules?scope=acme/preview-test").then().statusCode(204);
        }
    }

    @Test
    void putThenResetRoundTrips() {
        given().contentType("application/json")
                .body("{\"system\":\"custom\",\"body\":\"review {{diff}}\"}")
                .when().put("/api/prompts/review")
                .then().statusCode(200).body("customized", is(true));

        given().when().delete("/api/prompts/review").then().statusCode(204);
        given().when().get("/api/prompts/review").then().statusCode(200).body("customized", is(false));
    }

    @Test
    void previewAnnotatesSlots() {
        given().contentType("application/json")
                .body("{\"system\":\"s\",\"body\":\"review {{diff}}\"}")
                .when().post("/api/prompts/review/preview")
                .then().statusCode(200).body("user", containsString("«diff"));
    }

    @Test
    void unknownKindIs404() {
        given().when().get("/api/prompts/bogus").then().statusCode(404);
    }
}
