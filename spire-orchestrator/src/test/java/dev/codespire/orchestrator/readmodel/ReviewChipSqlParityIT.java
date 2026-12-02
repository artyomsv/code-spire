package dev.codespire.orchestrator.readmodel;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The chip rule exists twice, as Java and as the SQL the page filters by. A degraded flag on a status that is not
 * {@code completed} is the case one form once got wrong, so every status is tried with both flag values.
 */
@QuarkusTest
class ReviewChipSqlParityIT {

    @Inject
    DataSource dataSource;

    @Test
    void theSqlRuleAgreesWithTheJavaRuleOnEveryStatus() throws Exception {
        List<String> statuses = new ArrayList<>(ReviewChip.KNOWN_STATUSES);
        statuses.add("CANARY-unknown");
        for (String status : statuses) {
            for (boolean degraded : new boolean[] {false, true}) {
                assertEquals(ReviewChip.of(status, degraded).id(), sqlChip(status, degraded),
                        status + (degraded ? ", degraded" : ""));
            }
        }
    }

    private String sqlChip(String status, boolean degraded) throws Exception {
        String sql = "SELECT " + ReviewChip.SQL + " FROM (VALUES (?, ?)) rs(status, degraded)";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, status);
            ps.setBoolean(2, degraded);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }
}
