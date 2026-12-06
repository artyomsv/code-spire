package dev.codespire.orchestrator.repository;

import dev.codespire.contract.review.ReviewDepth;
import dev.codespire.orchestrator.review.agents.ReviewAgentSettings;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * V130 "Review depth" and "When an agent fails": Economy and Post what finished by default, stored through create and
 * update, kept by an update that omits them, and read back by the saga's reader (review agents increment 2b).
 */
@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = {"spire-viewer", "spire-admin"})
class RepositoryReviewAgentsTest extends RepositoryFixture {

    @Inject ReviewAgentSettings settings;

    @Test
    void createDefaultsToEconomyAndPostWhatFinished() {
        String id = given().contentType("application/json").body(repository(null, null)).post("/api/repositories")
                .then().statusCode(201).body("reviewDepth", equalTo("ECONOMY"))
                .body("agentFailure", equalTo("POST_WHAT_FINISHED")).extract().path("id");

        assertEquals(ReviewAgentSettings.Shape.DEFAULT, settings.of(UUID.fromString(id)));
    }

    @Test
    void updateStoresBothAndWithoutTheFieldsKeepsThem() {
        String id = given().contentType("application/json").body(agents("thorough", "fail_review"))
                .post("/api/repositories").then().statusCode(201).body("reviewDepth", equalTo("THOROUGH")).extract().path("id");
        given().contentType("application/json").body(agents("STANDARD", null))
                .put("/api/repositories/" + id + "?revision=1").then().statusCode(200)
                .body("reviewDepth", equalTo("STANDARD")).body("agentFailure", equalTo("FAIL_REVIEW"));
        // An older client sends neither field: the update keeps what is stored, as "Start review" does.
        given().contentType("application/json").body(repository(null, null))
                .put("/api/repositories/" + id + "?revision=2").then().statusCode(200)
                .body("reviewDepth", equalTo("STANDARD")).body("agentFailure", equalTo("FAIL_REVIEW"));

        assertEquals(new ReviewAgentSettings.Shape(ReviewDepth.STANDARD, AgentFailurePolicy.FAIL_REVIEW),
                settings.of(UUID.fromString(id)));
    }

    @Test
    void anUnknownDepthIs400() {
        given().contentType("application/json").body(agents("TEST-deep", null)).post("/api/repositories")
                .then().statusCode(400).body(containsString("Review depth: choose ECONOMY, STANDARD or THOROUGH, not TEST-deep"));
    }

    @Test
    void anUnknownFailurePolicyIs400() {
        given().contentType("application/json").body(agents(null, "TEST-shrug")).post("/api/repositories")
                .then().statusCode(400)
                .body(containsString("When an agent fails: choose POST_WHAT_FINISHED or FAIL_REVIEW, not TEST-shrug"));
    }

    private RepositoryInput agents(String depth, String failure) {
        return new RepositoryInput("gitlab", origin, workspace, "TEST-repo", true, null, null, null, null, null, null,
                null, null, null, depth, failure);
    }
}
