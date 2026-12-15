package dev.codespire.orchestrator.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/**
 * A review's post while it is not yet on the forge (V142). The saga {@link #hold holds} each {@code PostComments} it
 * sends, with no forge credential; {@code CommentsPosted} or a terminal failure ends it ({@link #done}). A due retry of a
 * post failure sends the held post again ({@link #heldFor}) instead of reviewing the head again: a harness review's run
 * has already answered, and its round never starts a second run, so a retry from the diff waited for ever
 * (stukans/monorepo PR 2036, 2026-12-15).
 *
 * <p>Fail-soft both ways: a post that could not be held, or a held post that cannot be read, leaves the retry to start
 * from the diff, as before V142. Stored encrypted with AAD = reviewId, as every stored finding is (ADR-014).
 */
@ApplicationScoped
public class PostPendingStore {

    private static final Logger LOG = Logger.getLogger(PostPendingStore.class);

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    /**
     * {@code post}, held first in {@code store}; a saga built by a unit test has no store, and holds nothing. The saga
     * sends what this returns, so the held post and the sent one are the same.
     */
    static PostComments holding(PostPendingStore store, PostComments post) {
        if (store != null) {
            store.hold(post);
        }
        return post;
    }

    /** {@link #done} through {@code store}, which a saga built by a unit test does not have. */
    static void release(PostPendingStore store, String reviewId) {
        if (store != null) {
            store.done(reviewId);
        }
    }

    /** Holds {@code post} as the review's post, replacing an earlier one; a post with no run token is not held. */
    public void hold(PostComments post) {
        if (post.runToken() == null) {
            return;
        }
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     INSERT INTO review_post_pending (review_id, commit_sha, run_token, post) VALUES (?, ?, ?, ?)
                     ON CONFLICT (review_id) DO UPDATE SET commit_sha = EXCLUDED.commit_sha,
                         run_token = EXCLUDED.run_token, post = EXCLUDED.post, created_at = now()
                     """)) {
            ps.setString(1, post.reviewId());
            ps.setString(2, post.commit());
            ps.setString(3, post.runToken());
            ps.setString(4, write(post.withScmCredential(null)));
            ps.executeUpdate();
        } catch (SQLException | RuntimeException e) {
            // The post is still sent; only its retry falls back to starting from the diff.
            LOG.warnf(e, "Could not hold the post of %s; a retry of it starts from the diff", post.reviewId());
        }
    }

    /** The held post of this very run, with no forge credential, or empty when there is none or it cannot be read. */
    public Optional<PostComments> heldFor(String reviewId, String commit, String runToken) {
        if (runToken == null) {
            return Optional.empty();
        }
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT post FROM review_post_pending WHERE review_id = ? AND commit_sha = ? AND run_token = ?
                     """)) {
            ps.setString(1, reviewId);
            ps.setString(2, commit);
            ps.setString(3, runToken);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? read(reviewId, rs.getString(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            LOG.warnf(e, "Could not read the held post of %s; its retry starts from the diff", reviewId);
            return Optional.empty();
        }
    }

    /** The review's post is on the forge, or the review ended: nothing is held for it any more. */
    public void done(String reviewId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM review_post_pending WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            ps.executeUpdate();
        } catch (SQLException e) {
            // A leftover row is replaced by the review's next post and matches no later run's token.
            LOG.warnf(e, "Could not remove the held post of %s", reviewId);
        }
    }

    private String write(PostComments post) {
        try {
            // As the bus writes it, so the type name and every component read back as sent.
            return encryption.encryptString(mapper.writerFor(ActionCommand.class).writeValueAsString(post),
                    post.reviewId());
        } catch (JsonProcessingException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private Optional<PostComments> read(String reviewId, String stored) {
        try {
            ActionCommand command = mapper.readValue(encryption.decryptString(stored, reviewId), ActionCommand.class);
            return Optional.of((PostComments) command);
        } catch (JsonProcessingException | RuntimeException e) { // a row that is not a post is a ClassCastException
            LOG.errorf(e, "The held post of %s could not be read; its retry starts from the diff", reviewId);
            return Optional.empty();
        }
    }
}
