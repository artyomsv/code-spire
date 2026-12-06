package dev.codespire.orchestrator.settings;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.when;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;

/**
 * Max repository agents per review: empty means four, a whole number from 0 to 16 is stored, anything else is a 400
 * with the text the settings screen shows, and only an admin reads or changes it. Backed by a real datasource.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class ReviewMaxAgentsResourceTest {

    private static final String PATH = "/api/settings/review-max-agents";

    @Inject
    ReviewMaxAgents stored;

    /** Unset again, so no other suite's review runs with this one's cap. */
    @AfterEach
    void clear() {
        stored.set(null);
    }

    @Test
    void refusesSeventeenAndAFraction() {
        given().contentType("application/json").body(maxAgents(17)).when().put(PATH)
                .then().statusCode(400).body(equalTo(ReviewMaxAgentsResource.REFUSED));
        given().contentType("application/json").body("{\"maxAgents\":2.5}").when().put(PATH)
                .then().statusCode(400).body(equalTo(ReviewMaxAgentsResource.REFUSED));
        given().contentType("application/json").body(maxAgents(-1)).when().put(PATH).then().statusCode(400);
        when().get(PATH).then().statusCode(200).body("maxAgents", nullValue());
    }

    @Test
    void zeroAndSixteenAreStored() {
        given().contentType("application/json").body(maxAgents(0)).when().put(PATH)
                .then().statusCode(200).body("maxAgents", equalTo(0));
        given().contentType("application/json").body(maxAgents(16)).when().put(PATH)
                .then().statusCode(200).body("maxAgents", equalTo(16));
        when().get(PATH).then().statusCode(200).body("maxAgents", equalTo(16));
    }

    @Test
    void nullClears() {
        given().contentType("application/json").body(maxAgents(2)).when().put(PATH).then().statusCode(200);

        given().contentType("application/json").body(maxAgents(null)).when().put(PATH)
                .then().statusCode(200).body("maxAgents", nullValue());
        when().get(PATH).then().statusCode(200).body("maxAgents", nullValue());
    }

    @Test
    @TestSecurity(user = "test-viewer", roles = "spire-viewer")
    void aViewerCannotReadOrChangeIt() {
        when().get(PATH).then().statusCode(403);
        given().contentType("application/json").body(maxAgents(2)).when().put(PATH).then().statusCode(403);
    }

    private static Map<String, Object> maxAgents(Integer value) {
        Map<String, Object> body = new HashMap<>();
        body.put("maxAgents", value);
        return body;
    }
}
