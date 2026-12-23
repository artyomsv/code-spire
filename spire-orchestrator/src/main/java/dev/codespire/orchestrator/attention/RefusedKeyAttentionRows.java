package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.attention.AttentionView.Severity;
import dev.codespire.orchestrator.factory.PoolHealth;
import dev.codespire.orchestrator.factory.UsableKeys;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * An API key its vendor refused, one row for each, named after the key. A check and a run both mark a refusal. A key
 * that is switched off, or whose provider is, has no row: nothing would pick it.
 *
 * <p>One refused key is one row. When no other key can pay either, the row of its provider
 * ({@link ProviderKeyAttentionRows}) or of its kind ({@link RunAttentionRows}) says so and says what stops, so the key
 * has none of its own. The AI providers page shows which key it is.
 */
final class RefusedKeyAttentionRows {

    static final String CODE = "CREDENTIAL_REJECTED";

    private static final String REFUSED = "SELECT k.label, k.type, k.rejected_at, p.id AS provider_id, p.name AS provider,"
            + " " + ProviderKeyAttentionRows.PAYS_REVIEWS + " AS pays_reviews, " + UsableKeys.AT_VENDOR_HOST
            + " AS pays_runs FROM harness_credential k JOIN llm_provider p ON p.id = k.provider_id"
            + " WHERE k.enabled AND k.rejected_at IS NOT NULL AND " + UsableKeys.OF_SWITCHED_ON_PROVIDER
            + " ORDER BY k.label";

    /**
     * @param paysReviews whether reviews use the key's provider
     * @param paysRuns    whether a harness run may use the key
     */
    private record RefusedKey(String label, String kind, Instant since, UUID providerId, String provider,
                              boolean paysReviews, boolean paysRuns) {
    }

    private RefusedKeyAttentionRows() {
    }

    static void collect(Connection c, List<AttentionView> rows) throws SQLException {
        for (RefusedKey key : refusedKeys(c)) {
            if (!saidByAWiderRow(c, key)) {
                rows.add(new AttentionView(CODE, Severity.WARNING, key.label(),
                        "The API key was rejected: check or replace it under provider " + key.provider(),
                        "/settings/ai-providers").withSince(key.since()));
            }
        }
    }

    private static boolean saidByAWiderRow(Connection c, RefusedKey key) throws SQLException {
        return key.paysReviews() && ProviderKeyAttentionRows.noneCanPay(PoolHealth.readProvider(c, key.providerId()))
                || key.paysRuns() && RunAttentionRows.hasPoolRow(c, key.kind());
    }

    private static List<RefusedKey> refusedKeys(Connection c) throws SQLException {
        List<RefusedKey> keys = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(REFUSED); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                keys.add(new RefusedKey(rs.getString("label"), rs.getString("type"), StoredTime.of(rs, "rejected_at"),
                        rs.getObject("provider_id", UUID.class), rs.getString("provider"),
                        rs.getBoolean("pays_reviews"), rs.getBoolean("pays_runs")));
            }
        }
        return keys;
    }
}
