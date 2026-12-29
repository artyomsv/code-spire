package dev.codespire.orchestrator.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.readmodel.DueRetries;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

import dev.codespire.orchestrator.pipeline.PostPendingStore.Unreadable;

/** Only credential-free commands bound to this exact run can leave encrypted storage. */
@ApplicationScoped
public class HeldPosts {
    @Inject DataSource dataSource;
    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;

    void requirePost(PostRun run, String query) {
        try {
            if (heldFor(run, query).isEmpty()) throw new PostingRetry.Refused(PostingRetry.MISSING);
        } catch (Unreadable unreadable) {
            throw new PostingRetry.Refused(PostingRetry.UNREADABLE);
        }
    }

    /** Empty means missing. A malformed, substituted or credential-bearing command is never dispatched. */
    Optional<PostComments> heldFor(PostRun run) {
        return heldFor(run, HELD);
    }

    static final String HELD = """
            SELECT post FROM review_post_pending WHERE review_id = ? AND commit_sha = ? AND run_token = ?
            """;
    static final String LOCK_HELD = HELD + " FOR UPDATE";

    private Optional<PostComments> heldFor(PostRun run, String query) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(query)) {
            run.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(read(run, rs.getString(1))) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not access stored post", e);
        }
    }

    public String unavailableReason(PostingRetry.Binding binding) {
        try {
            requirePost(new PostRun(binding.reviewId(), binding.head(), binding.runToken()), HELD);
            return null;
        } catch (PostingRetry.Refused refused) {
            return refused.operatorMessage();
        }
    }

    /** Validate the failed header's hold without exposing its contents to the work-item API. */
    public boolean readable(PostRun run, String stored) {
        if (stored == null || run.token() == null) return false;
        try {
            read(run, stored);
            return true;
        } catch (Unreadable invalid) {
            return false;
        }
    }

    private PostComments read(PostRun run, String stored) {
        try {
            String json = encryption.decryptString(stored, run.reviewId());
            if (mapper.readValue(json, ActionCommand.class) instanceof PostComments post
                    && run.reviewId().equals(ReviewIds.reviewId(post.repo(), post.prId()))
                    && run.equals(PostRun.of(post)) && post.scmCredential() == null && post.findings() != null) {
                return post;
            }
        } catch (JsonProcessingException | RuntimeException invalid) {
            // Parser diagnostics can contain source. Never pass them to the operator or log.
        }
        throw new Unreadable();
    }

    String write(PostComments post) {
        try {
            return encryption.encryptString(mapper.writerFor(ActionCommand.class).writeValueAsString(post),
                    post.reviewId());
        } catch (JsonProcessingException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

}
