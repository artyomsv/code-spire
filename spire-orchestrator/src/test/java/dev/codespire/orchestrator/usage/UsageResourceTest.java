package dev.codespire.orchestrator.usage;

import dev.codespire.contract.review.TokenType;
import dev.codespire.orchestrator.caps.CapPolicy;
import dev.codespire.orchestrator.llm.CallRefs;
import dev.codespire.orchestrator.llm.ChargeCall;
import dev.codespire.orchestrator.llm.ChargeKind;
import dev.codespire.orchestrator.llm.ChargeLine;
import dev.codespire.orchestrator.llm.RunSpend;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.settings.AppSettingRepository;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The usage read. The module shares one database, so every figure is asserted as a DELTA around charges this
 * test writes, and every row it adds is removed afterwards.
 */
@QuarkusTest
class UsageResourceTest {

    private static final String SECRET = "TEST-secret";
    private static final String ACCOUNT = "TEST-account-ref";
    private static final String RUN_PREFIX = "run::github:TEST-acme/app:usage-";

    @Inject
    ReviewProjection projection;

    @Inject
    DataSource dataSource;

    @Inject
    AppSettingRepository settings;

    @AfterEach
    void clean() {
        exec("DELETE FROM llm_charge WHERE subject_id LIKE '" + RUN_PREFIX + "%'");
        exec("DELETE FROM harness_credential WHERE label LIKE 'TEST-usage-%'");
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void capsCountApiWorkOnly() {
        int before = callsUsed();
        charge(null);
        charge(seat());

        assertEquals(before + 1, callsUsed(), "the API call counts against the cap, the seat's does not");
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void aSeatChargeIsInTheSeatCount() {
        int seatsBefore = given().get("/api/usage").path("spend.seats.calls");
        int apiBefore = given().get("/api/usage").path("spend.api.calls");
        charge(null);
        charge(seat());

        assertEquals(seatsBefore + 1, (int) given().get("/api/usage").path("spend.seats.calls"));
        assertEquals(apiBefore + 1, (int) given().get("/api/usage").path("spend.api.calls"));
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void noCapIsNull() {
        settings.delete(CapPolicy.KEY_CALLS);

        assertNull(given().get("/api/usage").path("caps.calls.cap"));
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void theAnswerHoldsNoSecret() {
        seat();

        String body = given().get("/api/usage").then().statusCode(200)
                .body(containsString("TEST-usage-"))
                .body(not(containsString("api_key"))).body(not(containsString("apiKey")))
                .body(not(containsString("account"))).body(not(containsString(SECRET)))
                .body(not(containsString(ACCOUNT)))
                .extract().asString();
        assertEquals(-1, body.indexOf(SECRET));
    }

    @Test
    @TestSecurity(user = "TEST-VIEWER", roles = "spire-viewer")
    void aViewerMayRead() {
        given().get("/api/usage").then().statusCode(200);
    }

    @Test
    void anonymousIsRefused() {
        given().get("/api/usage").then().statusCode(401);
    }

    private int callsUsed() {
        return given().get("/api/usage").then().statusCode(200).extract().path("caps.calls.used");
    }

    private void charge(String credentialRef) {
        String runId = RUN_PREFIX + UUID.randomUUID() + ":1";
        projection.recordCharges(ChargeCall.forRun(new RunSpend(runId, CallRefs.forRun(runId, "agent"),
                ChargeKind.BUILD, credentialRef), "TEST-RUN-MODEL",
                List.of(ChargeLine.metered(TokenType.INPUT, 1_000, 1L))));
    }

    /** A disabled seat that carries a stored secret and an account, neither of which may reach the answer. */
    private String seat() {
        UUID id = UUID.randomUUID();
        exec("INSERT INTO harness_credential (id, label, type, base_url, api_key, enabled, auth_mode, account_ref)"
                + " VALUES ('" + id + "', 'TEST-usage-" + id + "', 'TEST', 'https://TEST.invalid', '" + SECRET
                + "', FALSE, 'SUBSCRIPTION', '" + ACCOUNT + "')");
        return id.toString();
    }

    private void exec(String sql) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("test SQL failed: " + sql, e);
        }
    }
}
