package dev.codespire.orchestrator.usage;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;

/** Who may read the forge API usage: a viewer or an admin, and nobody else. */
@QuarkusTest
class ForgeApiUsageAccessTest {

    private static final String PATH = "/api/usage/forge-api";

    @Test
    void aCallerWithNoIdentityIsRefused() {
        given().get(PATH).then().statusCode(401);
    }

    @Test
    @TestSecurity(user = "TEST-nobody", roles = "TEST-other-role")
    void aCallerWithNeitherRoleIsRefused() {
        given().get(PATH).then().statusCode(403);
    }

    @Test
    @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void aViewerIsAnswered() {
        given().get(PATH).then().statusCode(200);
    }

    @Test
    @TestSecurity(user = "TEST-admin", roles = "spire-admin")
    void anAdminIsAnswered() {
        given().get(PATH + "?period=7d").then().statusCode(200);
    }

    @Test
    @TestSecurity(user = "TEST-viewer", roles = "spire-viewer")
    void anUnknownPeriodIsRefusedWithoutEchoingIt() {
        given().get(PATH + "?period=TEST-pasted-secret").then().statusCode(400)
                .body(containsString("24h"), not(containsString("TEST-pasted-secret")));
    }
}
