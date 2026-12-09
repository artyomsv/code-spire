package dev.codespire.orchestrator.dashboard;

import dev.codespire.contract.review.TokenType;
import dev.codespire.orchestrator.llm.AgentCallSlots;
import dev.codespire.orchestrator.llm.CallRefs;
import dev.codespire.orchestrator.llm.ChargeCall;
import dev.codespire.orchestrator.llm.ChargeKind;
import dev.codespire.orchestrator.llm.ChargeLine;
import dev.codespire.orchestrator.llm.ReviewSpend;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import io.restassured.path.json.JsonPath;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The dashboard read, scoped to a repository only this test writes: the module shares one database, so every
 * figure that is asserted exactly is asserted inside that scope, and every row is removed afterwards.
 */
@QuarkusTest
class DashboardResourceTest {

    private static final String PROVIDER = "github";
    private static final String SLUG = "app";
    private static final String MODEL = "TEST-DASH-MODEL";
    private static final long RATE = 1_000_000L;

    @Inject
    ReviewProjection projection;

    @Inject
    DataSource dataSource;

    private final String workspace = "TEST-dash-" + UUID.randomUUID().toString().substring(0, 8);
    private String seat;

    @BeforeEach
    void seed() {
        seat = seat();
        review(1, "author-one");
        review(2, "author-two");
        // Review 1: a first round and a re-review, two rounds.
        charge(1, CallRefs.reviewSlot("c1", 1), ChargeKind.REVIEW, null, ChargeLine.metered(TokenType.INPUT, 1_000, RATE));
        charge(1, CallRefs.reviewSlot("c1", 2), ChargeKind.RECONCILE, null,
                ChargeLine.metered(TokenType.OUTPUT, 500, RATE));
        // Review 2: one round of two agents on a seat. The agents are one round, not two.
        charge(2, AgentCallSlots.of("c9", 1, "security"), ChargeKind.REVIEW, seat,
                ChargeLine.seat(TokenType.INPUT, 2_000, 7L));
        charge(2, AgentCallSlots.of("c9", 1, "style"), ChargeKind.REVIEW, seat,
                ChargeLine.seat(TokenType.CACHED_INPUT, 3_000, 5L));
        finding(1, "src/a.ts", "BLOCKER", "RESOLVED");
        finding(1, "src/a.ts", "MINOR", null);
        finding(2, "src/b.ts", "NIT", "ACKNOWLEDGED");
    }

    @AfterEach
    void clean() {
        exec("DELETE FROM llm_charge WHERE subject_id LIKE 'review::" + workspace + "/%'");
        exec("DELETE FROM review_finding WHERE review_id LIKE 'review::" + workspace + "/%'");
        exec("DELETE FROM review_status WHERE workspace = '" + workspace + "'");
        exec("DELETE FROM harness_credential WHERE id = '" + seat + "'");
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void aRepositoryCountsItsReviewsRoundsTokensAndMoney() {
        JsonPath body = scoped("7d");

        assertEquals(2, body.getInt("totals.reviews"));
        assertEquals(3, body.getInt("totals.rounds"), "a re-review is a round; two agents of one run are one");
        assertEquals(6_500, body.getLong("totals.tokens"));
        assertEquals(1_500, body.getLong("totals.apiMillicents"), "only the API calls are spend");
        assertEquals(12, body.getLong("totals.listMillicents"), "a seat's API price is kept apart");
        assertEquals(2, body.getInt("totals.seatCalls"));
        assertEquals(List.of(1, 2), body.getList("roundsPerReview", Integer.class).stream().sorted().toList());
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void aRepositoryListsItsModelsPayersAuthorsAndPullRequests() {
        JsonPath body = scoped("7d");

        assertEquals(List.of(MODEL), body.getList("models.model"));
        assertEquals(6_500, body.getLong("models[0].tokens"));
        assertTrue(body.getList("credentials.kind").contains("seat"), "the seat is named as a seat");
        assertTrue(body.getList("credentials.label").contains("TEST-dash-seat-" + seat));
        assertEquals(List.of("author-one", "author-two"), body.getList("authors.author", String.class).stream()
                .sorted().toList());
        assertEquals(2, body.getList("pullRequests").size());
        assertEquals(1, body.getList("calendar.days").size(), "every round today is one day");
        assertEquals(3, body.getInt("calendar.days[0].rounds"));
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void findingsAreCountedBySeverityAndFile() {
        JsonPath body = scoped("7d");

        assertEquals(1, body.getInt("severities.find { it.severity == 'BLOCKER' }.resolved"));
        assertEquals(1, body.getInt("severities.find { it.severity == 'NIT' }.dismissed"));
        assertEquals("src/a.ts", body.getString("files[0].path"));
        assertEquals(1, body.getInt("files[0].blockerOrMajor"));
        assertEquals(1, body.getInt("files[0].minor"));
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void theWholeDeploymentListsTheRepositoryAndNoPullRequests() {
        JsonPath body = given().get("/api/dashboard?period=7d").then().statusCode(200).extract().jsonPath();

        assertTrue(body.getList("repositories.workspace").contains(workspace));
        assertEquals(0, body.getList("pullRequests").size(), "pull requests are listed for one repository only");
        assertEquals("DAY", body.getString("period.bucket"));
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void theLastDayIsReadByTheHour() {
        assertEquals("HOUR", scoped("24h").getString("period.bucket"));
    }

    @Test
    @TestSecurity(user = "TEST-OPERATOR", roles = "spire-admin")
    void anUnknownPeriodOrAHalfNamedRepositoryIsRefused() {
        given().get("/api/dashboard?period=1y").then().statusCode(400);
        given().get("/api/dashboard?workspace=" + workspace).then().statusCode(400);
    }

    @Test
    @TestSecurity(user = "TEST-VIEWER", roles = "spire-viewer")
    void aViewerMayRead() {
        given().get("/api/dashboard").then().statusCode(200);
    }

    @Test
    void anonymousIsRefused() {
        given().get("/api/dashboard").then().statusCode(401);
    }

    private JsonPath scoped(String period) {
        return given().queryParam("period", period).queryParam("provider", PROVIDER)
                .queryParam("workspace", workspace).queryParam("slug", SLUG)
                .get("/api/dashboard").then().statusCode(200).extract().jsonPath();
    }

    private String reviewId(int pr) {
        return "review::" + workspace + "/" + SLUG + "#" + pr;
    }

    private void charge(int pr, String slot, ChargeKind kind, String credentialRef, ChargeLine line) {
        String reviewId = reviewId(pr);
        ReviewSpend spend = new ReviewSpend(reviewId, CallRefs.of(reviewId, slot, kind), kind, credentialRef);
        projection.recordCharges(ChargeCall.forReview(spend, MODEL, List.of(line)));
    }

    private void review(int pr, String author) {
        update("INSERT INTO review_status (review_id, workspace, slug, pr_id, author, provider_type, status, title)"
                + " VALUES (?, ?, ?, ?, ?, ?, 'completed', 'TEST title')",
                reviewId(pr), workspace, SLUG, (long) pr, author, PROVIDER);
    }

    private void finding(int pr, String path, String severity, String verdict) {
        update("INSERT INTO review_finding (review_id, round, path, start_line, end_line, severity, verdict)"
                + " VALUES (?, 1, ?, 1, 1, ?, ?)", reviewId(pr), path, severity, verdict);
    }

    private String seat() {
        UUID id = UUID.randomUUID();
        exec("INSERT INTO harness_credential (id, label, type, base_url, api_key, enabled, auth_mode)"
                + " VALUES ('" + id + "', 'TEST-dash-seat-" + id + "', 'TEST', 'https://TEST.invalid', 'TEST-secret',"
                + " TRUE, 'SUBSCRIPTION')");
        return id.toString();
    }

    private void update(String sql, Object... values) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                ps.setObject(i + 1, values[i]);
            }
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("test SQL failed: " + sql, e);
        }
    }

    private void exec(String sql) {
        update(sql);
    }
}
