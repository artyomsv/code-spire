package dev.codespire.orchestrator.review.restart;

import dev.codespire.orchestrator.settings.AppSettingRepository;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.http.ContentType;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code /api/settings/automatic-restart}: five values read and saved as one, each refusal a 400 with its reason. */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class AutomaticRestartResourceTest {

    private static final String PATH = "/api/settings/automatic-restart";

    @Inject AppSettingRepository settings;

    @BeforeEach
    @AfterEach
    void noSetting() {
        settings.delete(AutomaticRestartSettings.KEY);
    }

    @Test
    void theDefaultsAreShownWhenNothingIsStored() {
        given().when().get(PATH).then().statusCode(200)
                .body("skipped", equalTo(true)).body("failed", equalTo(true))
                .body("intervalMinutes", equalTo(15)).body("windowHours", equalTo(24)).body("maximum", equalTo(3))
                .body("invalidStoredValue", equalTo(false));
    }

    @Test
    void aSaveIsShownBack() {
        put(body("failed", false)).statusCode(200).body("failed", equalTo(false)).body("intervalMinutes", equalTo(30));
        given().when().get(PATH).then().statusCode(200).body("failed", equalTo(false)).body("windowHours", equalTo(12));
    }

    @Test
    void aRefusedValueIsNamedAndNothingIsStored() {
        put(body("intervalMinutes", 4)).statusCode(400).body(containsString("5 to 1440"));
        put(body("intervalMinutes", 7.5)).statusCode(400).body(containsString("5 to 1440"));
        put(body("windowHours", 169)).statusCode(400).body(containsString("1 to 168"));
        put(body("maximum", 11)).statusCode(400).body(containsString("1 to 10"));
        put(body("intervalMinutes", 721)).statusCode(400).body(containsString("must not be longer"));
        put(body("maximum", null)).statusCode(400).body(containsString(AutomaticRestartResource.INCOMPLETE));
        assertTrue(settings.get(AutomaticRestartSettings.KEY).isEmpty());
    }

    @Test
    void aDamagedRowIsFlaggedWithTheDefaultsShown() {
        settings.set(AutomaticRestartSettings.KEY, "TEST-damaged");
        given().when().get(PATH).then().statusCode(200)
                .body("invalidStoredValue", equalTo(true)).body("intervalMinutes", equalTo(15));
    }

    @Test
    @TestSecurity(user = "test-viewer", roles = "spire-viewer")
    void aViewerMayNotReadOrSave() {
        given().when().get(PATH).then().statusCode(403);
        put(body("maximum", 1)).statusCode(403);
    }

    private static ValidatableResponse put(Map<String, Object> body) {
        return given().contentType(ContentType.JSON).body(body).when().put(PATH).then();
    }

    private static Map<String, Object> body(String changed, Object value) {
        Map<String, Object> body = new HashMap<>(Map.of("skipped", true, "failed", true, "intervalMinutes", 30,
                "windowHours", 12, "maximum", 5));
        body.put(changed, value);
        return body;
    }
}
