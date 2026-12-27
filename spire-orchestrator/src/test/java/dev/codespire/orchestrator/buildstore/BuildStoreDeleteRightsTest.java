package dev.codespire.orchestrator.buildstore;

import static io.restassured.RestAssured.given;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Only an admin deletes a build store. */
@QuarkusTest
@TestSecurity(user = "test-viewer", roles = "spire-viewer")
class BuildStoreDeleteRightsTest {

    @Test
    void aViewerIsRefused() {
        given().when().delete(BuildStoreFixture.PATH + "/" + UUID.randomUUID()).then().statusCode(403);
    }
}
