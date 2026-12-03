package dev.codespire.orchestrator.factory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * What the vendor last reported about each seat ({@code harness_credential.usage_*}, V126), kept beside the pool and
 * read by the usage screen. Erasing a member clears it ({@link HarnessCredentialPool#delete}).
 */
@ApplicationScoped
public class SeatUsageStore {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final TypeReference<Map<String, Double>> NUMBERS = new TypeReference<>() { };

    @Inject
    DataSource dataSource;

    /** What the vendor last reported about a seat, and when it was observed. */
    public record StoredUsage(Instant observedAt, Map<String, Double> numbers) {
    }

    /** One seat as the usage screen shows it. Carries neither the sign-in file nor the account. */
    public record SeatUsage(UUID id, String label, String type, boolean enabled, boolean identified,
                            Instant rateLimitedUntil, Instant rejectedAt, Instant lastUsedAt,
                            Instant usageObservedAt, Map<String, Double> usageNumbers) {
    }

    /**
     * Keep a seat's reported numbers. An older observation never replaces a newer one, because reports
     * from two runs can arrive out of order.
     *
     * @return whether the row changed
     */
    public boolean recordUsage(UUID id, Instant observedAt, Map<String, Double> numbers) {
        Timestamp at = Timestamp.from(observedAt);
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE harness_credential
                   SET usage_observed_at = ?, usage_numbers = CAST(? AS JSONB)
                 WHERE erased_at IS NULL AND (usage_observed_at IS NULL OR usage_observed_at <= ?) AND id = ?
                """)) {
            ps.setObject(1, at);
            ps.setObject(2, json(numbers));
            ps.setObject(3, at);
            ps.setObject(4, id);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new IllegalStateException("The harness credential " + id + " could not be updated", e);
        }
    }

    /** The seat's last report, or empty when none arrived. */
    public Optional<StoredUsage> usageOf(UUID id) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT usage_observed_at, CAST(usage_numbers AS TEXT) AS usage_numbers
                  FROM harness_credential WHERE id = ? AND usage_observed_at IS NOT NULL
                """)) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new StoredUsage(instant(rs, "usage_observed_at"),
                        numbers(rs.getString("usage_numbers")))) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The usage of harness credential " + id + " could not be read", e);
        }
    }

    public List<SeatUsage> seatUsage() {
        String sql = """
                SELECT id, label, type, enabled, account_ref IS NOT NULL AS identified, rate_limited_until,
                       rejected_at, last_used_at, usage_observed_at, CAST(usage_numbers AS TEXT) AS usage_numbers
                  FROM harness_credential
                 WHERE auth_mode = 'SUBSCRIPTION' AND erased_at IS NULL ORDER BY label
                """;
        List<SeatUsage> seats = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                seats.add(new SeatUsage(rs.getObject("id", UUID.class), rs.getString("label"),
                        rs.getString("type"), rs.getBoolean("enabled"), rs.getBoolean("identified"),
                        instant(rs, "rate_limited_until"), instant(rs, "rejected_at"),
                        instant(rs, "last_used_at"), instant(rs, "usage_observed_at"),
                        numbers(rs.getString("usage_numbers"))));
            }
            return seats;
        } catch (SQLException e) {
            throw new IllegalStateException("The seats could not be listed", e);
        }
    }

    private static String json(Map<String, Double> numbers) {
        try {
            return JSON.writeValueAsString(numbers);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A seat's usage numbers could not be written", e);
        }
    }

    private static Map<String, Double> numbers(String json) {
        if (json == null) {
            return Map.of();
        }
        try {
            return JSON.readValue(json, NUMBERS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A seat's usage numbers could not be read", e);
        }
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
