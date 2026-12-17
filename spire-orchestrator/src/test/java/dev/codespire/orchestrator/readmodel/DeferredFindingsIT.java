package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.Severity;
import dev.codespire.orchestrator.readmodel.DeferredFindings.DeferredFinding;
import dev.codespire.orchestrator.readmodel.DeferredFindings.Round;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The findings a round did not post (V147, severity ladder), against a real Postgres. */
@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = {"spire-viewer", "spire-admin"})
class DeferredFindingsIT {

    private static final String REVIEW = "review::TEST-WS/TEST-deferred#147";

    @Inject DeferredFindings deferred;
    @Inject DataSource dataSource;

    private static Finding finding(int line, Severity severity) {
        return new Finding("src/TEST-A.java", new LineRange(line, line), severity, "TEST quoted source " + line, null);
    }

    /** Review Focus 4: a redelivered result replaces its own round and leaves the others. */
    @Test
    void aRedeliveryReplacesItsRound() {
        deferred.replaceRound(new Round(REVIEW, 2, "TEST-two"), List.of(finding(1, Severity.MINOR)));
        Round third = new Round(REVIEW, 3, "TEST-three");
        deferred.replaceRound(third, List.of(finding(5, Severity.MAJOR), finding(6, Severity.MINOR)));
        deferred.replaceRound(third, List.of(finding(5, Severity.MAJOR), finding(6, Severity.MINOR)));

        assertEquals(List.of(
                new DeferredFinding(3, "TEST-three", "src/TEST-A.java", 5, Severity.MAJOR, "TEST quoted source 5"),
                new DeferredFinding(3, "TEST-three", "src/TEST-A.java", 6, Severity.MINOR, "TEST quoted source 6"),
                new DeferredFinding(2, "TEST-two", "src/TEST-A.java", 1, Severity.MINOR, "TEST quoted source 1")),
                deferred.of(REVIEW));
    }

    @Test
    void theMessageIsEncryptedAtRest() throws SQLException {
        deferred.replaceRound(new Round(REVIEW, 4, "TEST-four"), List.of(finding(9, Severity.MAJOR)));

        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT message FROM review_deferred_finding WHERE review_id = ?")) {
            ps.setString(1, REVIEW);
            try (ResultSet rows = ps.executeQuery()) {
                assertTrue(rows.next());
                assertFalse(rows.getString(1).contains("quoted source"), "stored in plain text");
            }
        }
    }

    @Test
    void anUnknownRoundStoresNothing() {
        deferred.replaceRound(new Round(REVIEW, 0, "TEST"), List.of(finding(1, Severity.MAJOR)));

        assertEquals(List.of(), deferred.of(REVIEW));
    }

    @AfterEach
    void cleanUp() throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "DELETE FROM review_deferred_finding WHERE review_id = ?")) {
            ps.setString(1, REVIEW);
            ps.executeUpdate();
        }
    }
}
