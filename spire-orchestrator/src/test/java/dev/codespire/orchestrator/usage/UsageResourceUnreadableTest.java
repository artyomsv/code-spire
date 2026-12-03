package dev.codespire.orchestrator.usage;

import dev.codespire.orchestrator.caps.SpendWindow;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** A ledger that cannot be read is reported as such: null figures, never 0. */
@QuarkusTest
class UsageResourceUnreadableTest {

    /** A window whose every read fails. */
    static final class UnreadableWindow extends SpendWindow {
        @Override
        public Optional<Usage> since(Instant from) {
            return Optional.empty();
        }

        @Override
        public Optional<Integer> seatCallsSince(Instant from) {
            return Optional.empty();
        }

        @Override
        public Optional<Integer> unknownCostApiCallsSince(Instant from) {
            return Optional.empty();
        }

        @Override
        public Optional<Instant> oldestChargeAt(Instant from) {
            return Optional.empty();
        }
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void anUnreadableLedgerIsReported() {
        QuarkusMock.installMockForType(new UnreadableWindow(), SpendWindow.class);

        io.restassured.path.json.JsonPath body = given().get("/api/usage").then().statusCode(200)
                .extract().jsonPath();
        assertEquals(false, body.getBoolean("caps.ledgerReadable"));
        assertNull(body.get("caps.calls.used"));
        assertNull(body.get("spend.api.millicents"));
        assertNull(body.get("spend.seats.calls"));
        assertNull(body.get("caps.returnsNotBefore"));
    }
}
