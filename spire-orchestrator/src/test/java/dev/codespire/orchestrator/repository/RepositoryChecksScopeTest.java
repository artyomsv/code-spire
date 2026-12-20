package dev.codespire.orchestrator.repository;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.orchestrator.review.checks.StartReviewSetting;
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
 * V150 "Wait for" under "After checks finish" (artyomsv/code-spire#627): required checks by default, stored through
 * create and update, kept per repository and across a switch to "Immediately", and read by the checks reader.
 */
@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = {"spire-viewer", "spire-admin"})
class RepositoryChecksScopeTest extends RepositoryFixture {

    @Inject StartReviewSetting setting;

    @Test
    void requiredByDefaultAndAllRoundTripsThroughUpdate() {
        String id = given().contentType("application/json").body(repository(null, null)).post("/api/repositories")
                .then().statusCode(201).body("checksScope", equalTo("REQUIRED")).extract().path("id");
        given().contentType("application/json").body(waitingFor("AFTER_CHECKS", "all", "TEST-repo"))
                .put("/api/repositories/" + id + "?revision=1").then().statusCode(200)
                .body("checksScope", equalTo("ALL"));
        assertEquals(CheckScope.ALL, setting.checkScope(UUID.fromString(id)));
        given().contentType("application/json").body(waitingFor("AFTER_CHECKS", "REQUIRED", "TEST-repo"))
                .put("/api/repositories/" + id + "?revision=2").then().statusCode(200)
                .body("checksScope", equalTo("REQUIRED"));
        assertEquals(CheckScope.REQUIRED, setting.checkScope(UUID.fromString(id)));
    }

    /** "Immediately" and back keeps the choice, and an older client that sends no field keeps it too. */
    @Test
    void theChoiceOutlivesImmediatelyAndAnOlderClient() {
        String id = given().contentType("application/json").body(waitingFor("AFTER_CHECKS", "ALL", "TEST-repo"))
                .post("/api/repositories").then().statusCode(201).body("checksScope", equalTo("ALL")).extract().path("id");
        given().contentType("application/json").body(waitingFor("IMMEDIATELY", null, "TEST-repo"))
                .put("/api/repositories/" + id + "?revision=1").then().statusCode(200).body("checksScope", equalTo("ALL"));
        given().contentType("application/json").body(waitingFor("AFTER_CHECKS", null, "TEST-repo"))
                .put("/api/repositories/" + id + "?revision=2").then().statusCode(200).body("checksScope", equalTo("ALL"));
    }

    @Test
    void eachRepositoryKeepsItsOwnChoice() {
        String all = given().contentType("application/json").body(waitingFor("AFTER_CHECKS", "ALL", "TEST-repo"))
                .post("/api/repositories").then().statusCode(201).extract().path("id");
        String required = given().contentType("application/json").body(waitingFor("AFTER_CHECKS", null, "TEST-other"))
                .post("/api/repositories").then().statusCode(201).extract().path("id");
        assertEquals(CheckScope.ALL, setting.checkScope(UUID.fromString(all)));
        assertEquals(CheckScope.REQUIRED, setting.checkScope(UUID.fromString(required)));
    }

    @Test
    void anUnknownValueIsRefusedWithItsReason() {
        given().contentType("application/json").body(waitingFor("AFTER_CHECKS", "TEST-some", "TEST-repo"))
                .post("/api/repositories").then().statusCode(400).body(containsString("Wait for"));
    }

    @Test
    void aMissingRowWaitsForTheRequiredChecks() {
        assertEquals(CheckScope.REQUIRED, setting.checkScope(UUID.randomUUID()));
    }

    private RepositoryInput waitingFor(String startReview, String scope, String slug) {
        return new RepositoryInput("gitlab", origin, workspace, slug, true, null, null, null, null, null, null,
                null, null, startReview, null, null, null, null, null, scope);
    }
}
