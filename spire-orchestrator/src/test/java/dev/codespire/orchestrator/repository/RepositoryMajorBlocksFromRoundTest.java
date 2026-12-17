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
 * V134 "Only Major and above block from round": round 2 by default, stored through create and update, kept by an update
 * that omits it, refused outside 0 and 2 to 6, and read back by the saga's reader (round-aware re-review, slice 1).
 */
@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = {"spire-viewer", "spire-admin"})
class RepositoryMajorBlocksFromRoundTest extends RepositoryFixture {

    @Inject RepositoryRegistry registry;

    @Test
    void createDefaultsToRoundTwo() {
        String id = given().contentType("application/json").body(repository(null, null)).post("/api/repositories")
                .then().statusCode(201).body("majorBlocksFromRound", equalTo(2)).extract().path("id");

        assertEquals(Optional.of(new SeverityLadder(2, 4, false)), registry.ladderOf(UUID.fromString(id)));
    }

    @Test
    void updateStoresNeverAndWithoutTheFieldKeepsIt() {
        String id = given().contentType("application/json").body(threshold(5)).post("/api/repositories")
                .then().statusCode(201).body("majorBlocksFromRound", equalTo(5)).extract().path("id");
        given().contentType("application/json").body(threshold(0))
                .put("/api/repositories/" + id + "?revision=1").then().statusCode(200)
                .body("majorBlocksFromRound", equalTo(0));
        // An older client sends no field: the update keeps what is stored, as "Review depth" does.
        given().contentType("application/json").body(repository(null, null))
                .put("/api/repositories/" + id + "?revision=2").then().statusCode(200)
                .body("majorBlocksFromRound", equalTo(0));

        assertEquals(Optional.of(new SeverityLadder(0, 4, false)), registry.ladderOf(UUID.fromString(id)));
    }

    @Test
    void roundSevenIs400() {
        given().contentType("application/json").body(threshold(7)).post("/api/repositories")
                .then().statusCode(400)
                .body(containsString("Only Major and above block from round: choose 0 (never) or 2 to 6, not 7"));
    }

    @Test
    void anUnknownRepositoryHasNoLadder() {
        assertEquals(Optional.empty(), registry.ladderOf(UUID.randomUUID()));
    }

    private RepositoryInput threshold(Integer round) {
        return new RepositoryInput("gitlab", origin, workspace, "TEST-repo", true, null, null, null, null, null, null,
                null, null, null, null, null, round);
    }
}
