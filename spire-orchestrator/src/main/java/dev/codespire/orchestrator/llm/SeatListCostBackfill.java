package dev.codespire.orchestrator.llm;

import dev.codespire.contract.review.TokenType;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Prices the seat charges that carry no list cost: those recorded before V124, and any whose model had no rate when it
 * ran. Each line is filled once, at the rates known then, and is never repriced; a line still without a rate is asked
 * about again at the next start. Only the list cost is written, so no real total can move.
 */
@ApplicationScoped
public class SeatListCostBackfill {

    private static final Logger LOG = Logger.getLogger(SeatListCostBackfill.class);

    @Inject
    DataSource dataSource;

    @Inject
    LlmModelPricer pricer;

    void onStart(@Observes StartupEvent started) {
        fill();
    }

    private record UnlistedLine(UUID id, String model, TokenType type, int tokens) {
    }

    /** @return how many lines were filled; a fault is logged, because a display price must never stop the service */
    int fill() {
        try (Connection c = dataSource.getConnection()) {
            int filled = 0;
            for (UnlistedLine line : unlisted(c)) {
                Long listCost = pricer.listCost(line.model(), line.type(), line.tokens());
                if (listCost != null) {
                    filled += write(c, line.id(), listCost);
                }
            }
            if (filled > 0) {
                LOG.infof("Filled the API list price of %d seat charge lines", filled);
            }
            return filled;
        } catch (SQLException | RuntimeException e) {
            LOG.warn("Could not fill the list price of earlier seat charges; the next start tries again", e);
            return 0;
        }
    }

    private static List<UnlistedLine> unlisted(Connection c) throws SQLException {
        // TOTAL has no split to price, and an UNKNOWN line reported no tokens.
        String sql = """
                SELECT id, model, token_type, tokens FROM llm_charge
                 WHERE paid_by = 'SUBSCRIPTION' AND list_cost_millicents IS NULL
                   AND pricing_mode = 'UNMETERED' AND token_type <> 'TOTAL'
                """;
        List<UnlistedLine> lines = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                lines.add(new UnlistedLine(rs.getObject("id", UUID.class), rs.getString("model"),
                        TokenType.valueOf(rs.getString("token_type")), rs.getInt("tokens")));
            }
        }
        return lines;
    }

    private static int write(Connection c, UUID id, long listCost) throws SQLException {
        // Guarded again: another orchestrator starting now may have filled it at its own rates.
        try (PreparedStatement ps = c.prepareStatement("UPDATE llm_charge SET list_cost_millicents = ?"
                + " WHERE id = ? AND list_cost_millicents IS NULL")) {
            ps.setLong(1, listCost);
            ps.setObject(2, id);
            return ps.executeUpdate();
        }
    }
}
