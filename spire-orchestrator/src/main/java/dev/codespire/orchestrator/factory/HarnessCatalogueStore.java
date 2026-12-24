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
import java.util.List;
import java.util.Optional;

/** The rows of {@code harness_catalogue}: the last answer about each agent image. {@link HarnessCatalogues} decides what counts. */
@ApplicationScoped
class HarnessCatalogueStore {

    @Inject
    DataSource dataSource;

    @Inject
    ObjectMapper mapper;

    void keep(HarnessImage image, HarnessImageResult.Described answer) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                INSERT INTO harness_catalogue (harness, image, status, models, observed_at, pinned_image, asked_at)
                VALUES (?, ?, ?, ?::jsonb, now(), ?, ?)
                ON CONFLICT (harness) DO UPDATE
                   SET image=excluded.image, status=excluded.status, models=excluded.models, observed_at=now(),
                       pinned_image=excluded.pinned_image, asked_at=excluded.asked_at
                 -- The answer to the NEWEST question wins, not the last one to arrive: the channel
                 -- replays from its oldest record, and an older answer must not roll the list and its
                 -- pin back (review of PR #168). An answer with no time predates times, so it can only
                 -- be a replay and replaces nothing. A row about an image no longer configured is stale
                 -- whatever its time, so any timed current answer replaces it.
                 WHERE excluded.asked_at IS NOT NULL
                   AND (harness_catalogue.image <> excluded.image
                        OR harness_catalogue.asked_at IS NULL
                        OR excluded.asked_at >= harness_catalogue.asked_at)
                """)) {
            ps.setString(1, image.key());
            ps.setString(2, answer.image());
            ps.setString(3, answer.status().name());
            ps.setString(4, mapper.writeValueAsString(answer.models()));
            ps.setString(5, answer.pinnedImage());
            ps.setTimestamp(6, answer.askedAt() == null ? null : Timestamp.from(answer.askedAt()));
            ps.executeUpdate();
        } catch (SQLException | JsonProcessingException failure) {
            throw new IllegalStateException("The model catalogue for " + image.key() + " could not be stored", failure);
        }
    }

    /** What the run worker last read under this name, whichever image it read then; or empty. */
    Optional<HarnessCatalogues.Catalogue> find(HarnessImage image) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT image, status, models::text, observed_at, pinned_image FROM harness_catalogue WHERE harness=?")) {
            ps.setString(1, image.key());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                return Optional.of(new HarnessCatalogues.Catalogue(image.harness(), rs.getString("image"),
                        HarnessImageResult.Status.valueOf(rs.getString("status")),
                        mapper.readValue(rs.getString("models"), new TypeReference<List<HarnessImageResult.Model>>() { }),
                        rs.getTimestamp("observed_at").toInstant(), rs.getString("pinned_image")));
            }
        } catch (SQLException | JsonProcessingException failure) {
            throw new IllegalStateException("The model catalogue for " + image.key() + " could not be read", failure);
        }
    }
}
