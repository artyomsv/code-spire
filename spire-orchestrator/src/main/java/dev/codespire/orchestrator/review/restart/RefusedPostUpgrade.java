package dev.codespire.orchestrator.review.restart;

import dev.codespire.encryption.EncryptionService;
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

/**
 * Restarts the reviews that a forge refused for good before a refused review restarted by itself
 * (artyomsv/code-spire#721). Their worker sent too many comments at once, and nothing would ever start them again.
 *
 * <p>Only a review whose stored error is the refusal of the review itself is taken: every try looks for an earlier post
 * first, so such a refusal on the last try means that no review is on the forge. Any other posting failure waits for a
 * person. A round that has a restart, also an ended one, is left alone, so every start may do this.
 *
 * <p>For one release only. Remove it in the release after.
 */
@ApplicationScoped
public class RefusedPostUpgrade {

    private static final Logger LOG = Logger.getLogger(RefusedPostUpgrade.class);

    /** When the review failed is read from its history: other changes of the row move its {@code updated_at}. */
    private static final String FAILED_WHILE_POSTING = """
            SELECT s.review_id, s.run_round, s.error_detail FROM review_status s
             WHERE s.status = 'failed' AND s.error_detail IS NOT NULL AND s.note LIKE 'Failed at post-comments after %'
               AND EXISTS (SELECT 1 FROM event_log e WHERE e.stream_id = s.review_id
                              AND e.event_type = 'ReviewFailedTerminally' AND e.recorded_at > now() - interval '7 days')
            """;

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    @Inject
    ReviewRestarts restarts;

    /** Never stops the start: a review that is not taken waits for a person, as before. */
    void onStart(@Observes StartupEvent started) {
        try {
            refused().forEach(this::restart);
        } catch (SQLException | RuntimeException failure) {
            LOG.warnf(failure, "The reviews that a forge refused before this version could not be restarted");
        }
    }

    private void restart(Refused refused) {
        String reviewId = refused.reviewId();
        try {
            if (restarts.scheduleEndedRound(reviewId, refused.round())) {
                LOG.infof("review %s: the forge refused it before this version; its restart is scheduled", reviewId);
            }
        } catch (RuntimeException failure) {
            LOG.warnf(failure, "review %s: its restart could not be scheduled; it waits for a person", reviewId);
        }
    }

    List<Refused> refused() throws SQLException {
        List<Refused> reviews = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(FAILED_WHILE_POSTING);
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                String reviewId = rows.getString("review_id");
                if (isRefusedReview(errorOf(reviewId, rows.getString("error_detail")))) {
                    reviews.add(new Refused(reviewId, rows.getInt("run_round")));
                }
            }
        }
        return reviews;
    }

    /** A review and the round whose post was refused; 0 for a row from before rounds were kept, which matches none. */
    record Refused(String reviewId, int round) {
    }

    /** Empty when it cannot be read: an unknown cause is no refusal. */
    private String errorOf(String reviewId, String stored) {
        try {
            return encryption.decryptString(stored, reviewId);
        } catch (RuntimeException unreadable) {
            return "";
        }
    }

    /** The words of the forge client that sends a review in one request, and the forge's own for its limit. */
    static boolean isRefusedReview(String error) {
        return error.contains(" API POST ") && (error.contains("/reviews failed with HTTP 429")
                || error.contains("/reviews failed with HTTP 403") && error.contains("rate limit"));
    }
}
