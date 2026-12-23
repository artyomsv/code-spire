package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;

/**
 * ROADMAP M0 exit criterion 2, the half that reaches the operator: a run the push gate refused
 * "raises an attention row naming the paths".
 */
@QuarkusTest
@TestSecurity(user = "op", roles = {"spire-viewer", "spire-admin"})
class RunAttentionTest {

    private static final String CODE = "RUN_PUSH_GATE_REFUSED";

    @Inject
    FactoryRunProjection projection;

    private String run() {
        String runId = "run::github:TEST-acme/app:att-" + UUID.randomUUID() + ":1";
        projection.queued(new FactoryRunProjection.QueuedRun(runId, "codex", "gpt-5.6", "main", "abc1234", "spire/x", "spire-bot", null), null, null);
        projection.apply(new RunResult.RunStarted(runId, "container-1"));
        return runId;
    }

    @Test
    void aRefusedRunRaisesARowNamingTheBlockedPathsUntilAcknowledged() {
        String runId = run();
        projection.apply(new RunResult.RunFinished(runId, null,
                List.of(".github/workflows/ci.yml", "src/App.java"),
                List.of(new RunResult.BlockedChange(".github/workflows/ci.yml", "DELETED")),
                null, false, List.of()));

        given().when().get("/api/attention")
                .then().statusCode(200)
                .body("code", hasItem(CODE))
                .body("find { it.subject == '" + runId + "' }.message", containsString(".github/workflows/ci.yml"))
                // The sentence an operator actually reads has to carry the kind. Deleting a
                // workflow and editing one call for different responses, and this row is the
                // only place either is reported today.
                .body("find { it.subject == '" + runId + "' }.message", containsString("(deleted)"))
                .body("find { it.subject == '" + runId + "' }.message", not(containsString("src/App.java")));

        // The panel's contract: fixing the cause removes the row. Nothing un-refuses a run, so the
        // operator's acknowledgement is the fix — and it clears THIS run's row only.
        given().when().post("/api/runs/" + runId + "/attention-ack")
                .then().statusCode(204);
        given().when().get("/api/attention")
                .then().statusCode(200)
                .body("subject", not(hasItem(runId)));
    }

    @Test
    void aSucceededRunRaisesNothing() {
        String runId = run();
        projection.apply(new RunResult.RunFinished(runId, "refs/heads/spire/x", List.of("src/App.java"),
                List.of(), null, false, List.of()));

        given().when().get("/api/attention")
                .then().statusCode(200)
                .body("subject", not(hasItem(runId)));
    }

    /**
     * An unacknowledged dispatch is surfaced, and the row goes away when it is resolved (FR-F10).
     *
     * <p>Not dismissable, unlike the gate-refusal row above. That one describes something already
     * over; this one describes a run that may be executing right now, so silencing it would leave
     * that untracked. The panel's contract — fixing the cause removes the row — is met by resolving
     * the dispatch.
     */
    @Test
    void anUncertainDispatchRaisesARowUntilItIsResolved() {
        String runId = "run::github:TEST-acme/app:att-" + UUID.randomUUID() + ":1";
        projection.queued(new FactoryRunProjection.QueuedRun(runId, "codex", "gpt-5.6", "main",
                "abc1234", "spire/x", "spire-bot", null), null, null);
        projection.dispatchUncertain(runId, "TEST-no ack");

        given().when().get("/api/attention")
                .then().statusCode(200)
                .body("subject", hasItem(runId))
                .body("find { it.subject == '" + runId + "' }.message",
                        containsString("never acknowledged"));

        given().contentType("application/json").body("{\"neverRan\":true}")
                .when().post("/api/runs/" + runId + "/dispatch-resolution")
                .then().statusCode(204);

        given().when().get("/api/attention")
                .then().statusCode(200)
                .body("subject", not(hasItem(runId)));
    }

    /**
     * The other way the row clears, and the one that happens without anybody being asked: the record
     * did land after all, and the run's own start says so.
     */
    @Test
    void aRunThatStartsAfterAllClearsItsOwnRow() {
        String runId = "run::github:TEST-acme/app:att-" + UUID.randomUUID() + ":1";
        projection.queued(new FactoryRunProjection.QueuedRun(runId, "codex", "gpt-5.6", "main",
                "abc1234", "spire/x", "spire-bot", null), null, null);
        projection.dispatchUncertain(runId, "TEST-no ack");

        projection.apply(new RunResult.RunStarted(runId, "container-1"));

        given().when().get("/api/attention")
                .then().statusCode(200)
                .body("subject", not(hasItem(runId)));
    }

    @Test
    void acknowledgingAnUnknownRunIs404() {
        given().when().post("/api/runs/run::github:TEST-none/x:y:1/attention-ack")
                .then().statusCode(404);
    }

    @Inject
    HarnessCredentialPool pool;

    @Inject
    DataSource dataSource;

    private final List<UUID> ours = new ArrayList<>();
    private final List<UUID> displaced = new ArrayList<>();

    /** Other suites' enabled codex seats would make a free seat of ours meaningless; set them aside. */
    @BeforeEach
    void setOtherSeatsAside() throws SQLException {
        try (Connection c = dataSource.getConnection();
                PreparedStatement ps = c.prepareStatement("""
                        SELECT id FROM harness_credential
                         WHERE enabled AND auth_mode = 'SUBSCRIPTION' AND type = 'codex'
                        """);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                displaced.add(rs.getObject(1, UUID.class));
            }
        }
        for (UUID id : displaced) {
            setEnabled(id, false);
        }
    }

    @AfterEach
    void removeOurSeatsAndRestoreTheOthers() throws SQLException {
        try {
            for (UUID id : ours) {
                pool.remove(id);
                pool.delete(id);
            }
        } finally {
            for (UUID id : displaced) {
                setEnabled(id, true);
            }
        }
    }

    private void setEnabled(UUID id, boolean enabled) throws SQLException {
        try (Connection c = dataSource.getConnection();
                PreparedStatement ps = c.prepareStatement("UPDATE harness_credential SET enabled = ? WHERE id = ?")) {
            ps.setBoolean(1, enabled);
            ps.setObject(2, id);
            ps.executeUpdate();
        }
    }

    private UUID seat() throws SQLException {
        String body = "{\"auth_mode\":\"TEST\",\"tokens\":{\"account_id\":\"TEST-account-" + UUID.randomUUID() + "\"}}";
        try (Connection c = dataSource.getConnection()) {
            UUID id = pool.addSubscription(c, "TEST-attention-seat-" + UUID.randomUUID(), "codex", body);
            ours.add(id);
            return id;
        }
    }

    @Test
    void everySeatRestingRaisesOneRow() throws SQLException {
        Instant earlier = Instant.now().plus(30, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS);
        TestPoolKeys.markRateLimited(seat(), earlier);
        TestPoolKeys.markRateLimited(seat(), earlier.plus(2, ChronoUnit.HOURS));

        given().when().get("/api/attention")
                .then().statusCode(200)
                .body("findAll { it.code == 'SEATS_RESTING' && it.subject == 'codex' }.size()", is(1))
                .body("find { it.code == 'SEATS_RESTING' && it.subject == 'codex' }.action", is("/usage"))
                .body("find { it.code == 'SEATS_RESTING' && it.subject == 'codex' }.message",
                        is(SeatSentences.seatsRestingAttention("codex", earlier)));
    }

    @Test
    void oneSeatFreeRaisesNothing() throws SQLException {
        TestPoolKeys.markRateLimited(seat(), Instant.now().plus(1, ChronoUnit.HOURS));
        seat();

        given().when().get("/api/attention")
                .then().statusCode(200)
                .body("code", not(hasItem("SEATS_RESTING")));
    }

    @Test
    void theRowClearsWhenTheRestEnds() throws SQLException {
        UUID only = seat();
        TestPoolKeys.markRateLimited(only, Instant.now().plus(1, ChronoUnit.HOURS));
        given().when().get("/api/attention").then().body("code", hasItem("SEATS_RESTING"));

        try (Connection c = dataSource.getConnection();
                PreparedStatement ps = c.prepareStatement("""
                        UPDATE harness_credential SET rate_limited_until = now() - interval '1 second' WHERE id = ?
                        """)) {
            ps.setObject(1, only);
            ps.executeUpdate();
        }

        given().when().get("/api/attention")
                .then().statusCode(200)
                .body("code", not(hasItem("SEATS_RESTING")));
    }
}
