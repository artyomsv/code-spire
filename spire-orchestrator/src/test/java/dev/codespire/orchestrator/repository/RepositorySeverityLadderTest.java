package dev.codespire.orchestrator.repository;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * V146 "Only Blockers block from round" and "Documents can block approval": round 4 and off by default, stored through
 * create and update, kept by an update that omits them, and refused out of range.
 */
@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = {"spire-viewer", "spire-admin"})
class RepositorySeverityLadderTest extends RepositoryFixture {

    @Inject RepositoryRegistry registry;

    @Test
    void createDefaultsToRoundFourWithoutDocuments() {
        given().contentType("application/json").body(repository(null, null)).post("/api/repositories")
                .then().statusCode(201).body("blockersFromRound", equalTo(4)).body("documentsMayBlock", equalTo(false));
    }

    @Test
    void updateStoresBothAndWithoutTheFieldsKeepsThem() {
        String id = given().contentType("application/json").body(ladder(6, true)).post("/api/repositories")
                .then().statusCode(201).body("blockersFromRound", equalTo(6)).body("documentsMayBlock", equalTo(true))
                .extract().path("id");
        given().contentType("application/json").body(repository(null, null))
                .put("/api/repositories/" + id + "?revision=1").then().statusCode(200)
                .body("blockersFromRound", equalTo(6)).body("documentsMayBlock", equalTo(true));
        given().contentType("application/json").body(ladder(0, false))
                .put("/api/repositories/" + id + "?revision=2").then().statusCode(200)
                .body("blockersFromRound", equalTo(0)).body("documentsMayBlock", equalTo(false));

        assertEquals(Optional.of(new SeverityLadder(2, 0, false)), registry.ladderOf(UUID.fromString(id)));
    }

    @Test
    void roundsOneAndTwentyOneAre400() {
        for (int round : new int[] {1, 21}) {
            given().contentType("application/json").body(ladder(round, false)).post("/api/repositories")
                    .then().statusCode(400)
                    .body(containsString("Only Blockers block from round: choose 0 (never) or 2 to 20, not " + round));
        }
    }

    private RepositoryInput ladder(Integer blockersFromRound, Boolean documentsMayBlock) {
        return new RepositoryInput("gitlab", origin, workspace, "TEST-repo", true, null, null, null, null, null, null,
                null, null, null, null, null, null, blockersFromRound, documentsMayBlock);
    }
}
