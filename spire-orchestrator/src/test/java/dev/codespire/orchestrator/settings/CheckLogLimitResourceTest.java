package dev.codespire.orchestrator.settings;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.restassured.RestAssured.given;
import static io.restassured.RestAssured.when;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The CI log limit: empty means 16384 KiB, 16 to 16384 is stored and used at once, anything else is refused. */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class CheckLogLimitResourceTest {

    private static final String PATH = "/api/settings/check-log-limit";

    @Inject
    CheckLogLimit stored;

    @Inject
    AppSettingRepository settings;

    @AfterEach
    void clear() {
        stored.set(null);
    }

    private static io.restassured.response.ValidatableResponse put(String value) {
        return given().contentType("application/json").body("{\"limitKib\":" + value + "}").when().put(PATH).then();
    }

    @Test
    void unsetReadsAsNullAndRepairsUseTheDefault() {
        when().get(PATH).then().statusCode(200).body("limitKib", nullValue()).body("invalidStoredValue", equalTo(false));
        assertEquals(16384, stored.current());
    }

    @ParameterizedTest
    @ValueSource(ints = {16, 256, 1024, 4096, 16384})
    void aLimitIsStoredAndUsedAtOnceAndNullClearsIt(int kib) {
        put(Integer.toString(kib)).statusCode(200).body("limitKib", equalTo(kib));
        assertEquals(kib, stored.current());
        put("null").statusCode(200).body("limitKib", nullValue());
        assertEquals(16384, stored.current());
    }

    @ParameterizedTest
    @ValueSource(strings = {"15", "16385", "0", "-1", "300.5"})
    void anythingElseIsRefusedAndNotStored(String value) {
        put(value).statusCode(400).body(equalTo(
                "CI log limit must be a whole number of KiB from 16 to 16384, or empty for 16384."));
        when().get(PATH).then().statusCode(200).body("limitKib", nullValue());
    }

    @Test
    void anInvalidStoredValueIsFlaggedAndTheDefaultIsUsed() {
        settings.set(CheckLogLimit.KEY, "TEST-abc");
        when().get(PATH).then().statusCode(200).body("limitKib", nullValue()).body("invalidStoredValue", equalTo(true));
        assertEquals(16384, stored.current());
        put("null").statusCode(200).body("invalidStoredValue", equalTo(false));
    }

    @Test
    @TestSecurity(user = "test-viewer", roles = "spire-viewer")
    void aViewerCannotReadOrChangeIt() {
        when().get(PATH).then().statusCode(403);
        put("1024").statusCode(403);
    }
}
