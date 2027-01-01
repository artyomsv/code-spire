package dev.codespire.orchestrator.factory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.HarnessImageResult;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The rows of {@code harness_catalogue}: the catalogue and latest refresh failure for each agent image. {@link HarnessCatalogues} decides what counts. */
@ApplicationScoped
class HarnessCatalogueStore {

    @Inject
    DataSource dataSource;

    @Inject
    ObjectMapper mapper;

    // Apply one condition to the whole observation, including the image that supplied the list.
    private static final String RETAIN = "excluded.failed_at IS NOT NULL AND cached.status = 'OK' "
            + "AND cached.image = excluded.image";

    private static final String UPSERT = """
            INSERT INTO harness_catalogue AS cached
                (harness, image, status, models, observed_at, pinned_image, asked_at, failed_at, retry_due_at)
            VALUES (?, ?, ?, ?::jsonb, CASE WHEN ? THEN NULL ELSE now() END, ?, ?,
                    CASE WHEN ? THEN now() END, CASE WHEN ? THEN now() + interval '1 minute' END)
            ON CONFLICT (harness) DO UPDATE
               SET image = excluded.image,
                   status = CASE WHEN %1$s THEN cached.status ELSE excluded.status END,
                   models = CASE WHEN %1$s THEN cached.models ELSE excluded.models END,
                   observed_at = CASE WHEN %1$s THEN cached.observed_at ELSE excluded.observed_at END,
                   pinned_image = CASE WHEN %1$s THEN cached.pinned_image ELSE excluded.pinned_image END,
                   asked_at = excluded.asked_at,
                   failed_at = excluded.failed_at,
                   retry_count = CASE WHEN excluded.failed_at IS NULL OR cached.image <> excluded.image
                                      THEN 0 ELSE cached.retry_count END,
                   retry_due_at = CASE
                       WHEN excluded.failed_at IS NULL OR cached.image <> excluded.image THEN excluded.retry_due_at
                       WHEN cached.retry_count < 3 THEN greatest(cached.retry_due_at, excluded.retry_due_at)
                   END
             -- Replays cannot replace a row. A timed answer for the current configuration
             -- always supersedes a different reference or a row predating request times.
             WHERE excluded.asked_at IS NOT NULL
               AND (cached.image <> excluded.image
                    OR cached.asked_at IS NULL
                    OR excluded.asked_at > cached.asked_at)
            """.formatted(RETAIN);

    void keep(HarnessImage image, HarnessImageResult.Described answer) {
        boolean unavailable = answer.status() == HarnessImageResult.Status.IMAGE_UNAVAILABLE;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(UPSERT)) {
            ps.setString(1, image.key());
            ps.setString(2, answer.image());
            ps.setString(3, answer.status().name());
            ps.setString(4, mapper.writeValueAsString(answer.models()));
            ps.setBoolean(5, unavailable);
            ps.setString(6, unavailable ? null : answer.pinnedImage());
            ps.setTimestamp(7, answer.askedAt() == null ? null : Timestamp.from(answer.askedAt()));
            ps.setBoolean(8, unavailable);
            ps.setBoolean(9, unavailable);
            ps.executeUpdate();
        } catch (SQLException | JsonProcessingException failure) {
            throw new IllegalStateException("The model catalogue for " + image.key() + " could not be stored", failure);
        }
    }

    // Lock matching aliases in a stable order before computing their shared allowance. A newly
    // configured alias must not give an existing outage extra attempts or an earlier deadline.
    private static final String CLAIM = """
            WITH matching AS (
                SELECT harness, retry_count, retry_due_at FROM harness_catalogue
                 WHERE harness = ANY (?) AND image = ? AND failed_at IS NOT NULL
                 ORDER BY harness FOR UPDATE
            ), due AS (
                SELECT max(retry_count) + 1 AS attempt FROM matching
                HAVING max(retry_count) < 3 AND max(retry_due_at) <= ?
            )
            UPDATE harness_catalogue AS cached
               SET retry_count = due.attempt,
                   retry_due_at = CASE WHEN due.attempt < 3 THEN ?::timestamptz + interval '1 minute' END
              FROM matching, due
             WHERE cached.harness = matching.harness
            """;

    /** Commit the claim before contacting Kafka. A lost command still consumes one attempt. */
    boolean claimRetry(List<String> keys, String image, Instant now) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(CLAIM)) {
            ps.setArray(1, c.createArrayOf("text", keys.toArray(String[]::new)));
            ps.setString(2, image);
            ps.setTimestamp(3, Timestamp.from(now));
            ps.setTimestamp(4, Timestamp.from(now));
            return ps.executeUpdate() > 0;
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not claim a catalogue retry for " + keys, failure);
        }
    }

    /** What the run worker last read under this name, whichever image it read then; or empty. */
    Optional<HarnessCatalogues.Catalogue> find(HarnessImage image) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT image, status, models::text, observed_at, pinned_image, failed_at FROM harness_catalogue WHERE harness=?")) {
            ps.setString(1, image.key());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new HarnessCatalogues.Catalogue(image.harness(), rs.getString("image"),
                        HarnessImageResult.Status.valueOf(rs.getString("status")),
                        mapper.readValue(rs.getString("models"), new TypeReference<List<HarnessImageResult.Model>>() { }),
                        instant(rs, "observed_at"), rs.getString("pinned_image"), instant(rs, "failed_at")));
            }
        } catch (SQLException | JsonProcessingException failure) {
            throw new IllegalStateException("The model catalogue for " + image.key() + " could not be read", failure);
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
