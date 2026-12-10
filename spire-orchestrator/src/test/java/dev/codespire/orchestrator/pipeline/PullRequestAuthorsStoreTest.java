package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.scm.Author;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The stored author a revival's allowlist check reads, against the real schema: the stable id, never the handle. */
@QuarkusTest
class PullRequestAuthorsStoreTest {

    @Inject PullRequestAuthors authors;
    @Inject DataSource dataSource;

    private final String workspace = "TEST-" + UUID.randomUUID();
    private final String reviewId = "github:" + workspace + "/TEST-repo#7";

    @AfterEach
    void remove() throws SQLException {
        execute("DELETE FROM review_status WHERE workspace = ?", workspace);
    }

    @Test
    void theStoredAuthorIsTheStableIdWithItsHandle() throws SQLException {
        seed("TEST-id-41", "TEST-handle");
        Author author = authors.storedAuthor(reviewId);
        assertEquals("TEST-id-41", author.providerUserId());
        assertEquals("TEST-handle", author.username());
    }

    /** A row recorded with no id ({@code author_id} defaults to empty) has no author an allowlist can name. */
    @Test
    void aRowWithNoStoredIdHasNoAuthor() throws SQLException {
        seed("", "TEST-handle");
        assertNull(authors.storedAuthor(reviewId));
    }

    @Test
    void noRowHasNoAuthor() {
        assertNull(authors.storedAuthor(reviewId));
    }

    private void seed(String authorId, String handle) throws SQLException {
        execute("INSERT INTO review_status (review_id, workspace, slug, pr_id, status, author_id, author)"
                + " VALUES (?, ?, 'TEST-repo', 7, 'skipped', ?, ?)", reviewId, workspace, authorId, handle);
    }

    private void execute(String sql, Object... parameters) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) ps.setObject(i + 1, parameters[i]);
            ps.executeUpdate();
        }
    }
}
