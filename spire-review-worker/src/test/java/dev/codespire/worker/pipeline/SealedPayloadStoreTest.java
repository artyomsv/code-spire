package dev.codespire.worker.pipeline;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The store seals review payloads at rest and the backfill seals the rows written before it, against the test
 * database (artyomsv/code-spire#529).
 */
@QuarkusTest
class SealedPayloadStoreTest {

    private static final String JSON = "{\"summary\":\"TEST\",\"findings\":[]}";

    @Inject
    CommentIdempotencyStore store;

    @Inject
    SealedPayloadBackfill backfill;

    @Inject
    DataSource dataSource;

    private static String reviewId() {
        return "review::TEST/sealed#" + UUID.randomUUID();
    }

    private String raw(String reviewId, String key) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT posted_ref FROM comment_idempotency WHERE review_id = ? AND commit = 'abc' AND anchor_key = ?")) {
            ps.setString(1, reviewId);
            ps.setString(2, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** A row as a worker before sealing wrote it, posted {@code ageHours} ago. */
    private void plainRow(String reviewId, String key, String value, int ageHours) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO comment_idempotency (review_id, commit, anchor_key, posted_ref, posted_at) "
                        + "VALUES (?, 'abc', ?, ?, now() - make_interval(hours => ?))")) {
            ps.setString(1, reviewId);
            ps.setString(2, key);
            ps.setString(3, value);
            ps.setInt(4, ageHours);
            ps.executeUpdate();
        }
    }

    @Test
    void aPayloadIsSealedAtRestAndReadsBackAsJson() throws SQLException {
        String reviewId = reviewId();
        store.claim(reviewId, "abc", "LLM");
        store.markPosted(reviewId, "abc", "LLM", JSON);

        assertFalse(SealedPayloads.isPlain(raw(reviewId, "LLM")), "no plain JSON in the table");
        CommentIdempotencyStore.Claim.AlreadyPosted already = assertInstanceOf(
                CommentIdempotencyStore.Claim.AlreadyPosted.class,
                store.claim(reviewId, "abc", "LLM"));
        assertEquals(JSON, already.postedRef());
        assertEquals(JSON, store.postedFor(reviewId, "abc").get("LLM"));
    }

    @Test
    void aRefIsStoredInTheClear() throws SQLException {
        String reviewId = reviewId();
        store.claim(reviewId, "abc", "SUMMARY");
        store.markPosted(reviewId, "abc", "SUMMARY", "c-991");
        assertEquals("c-991", raw(reviewId, "SUMMARY"));
    }

    @Test
    void theBackfillSealsOldPlainPayloadsOnly() throws SQLException {
        String reviewId = reviewId();
        plainRow(reviewId, "LLM", JSON, 48);
        plainRow(reviewId, "LLM:reconcile", JSON, 1); // recent: an older worker may still read it
        plainRow(reviewId, "harness:rules#1", "[TEST rule note]", 48); // free text, not a payload
        plainRow(reviewId, "SUMMARY", "c-1", 48);

        backfill.run();

        assertFalse(SealedPayloads.isPlain(raw(reviewId, "LLM")), "the old payload is sealed");
        CommentIdempotencyStore.Claim.AlreadyPosted already = assertInstanceOf(
                CommentIdempotencyStore.Claim.AlreadyPosted.class,
                store.claim(reviewId, "abc", "LLM"));
        assertEquals(JSON, already.postedRef(), "and opens to the same JSON");
        assertEquals(JSON, raw(reviewId, "LLM:reconcile"));
        assertEquals("[TEST rule note]", raw(reviewId, "harness:rules#1"));
        assertEquals("c-1", raw(reviewId, "SUMMARY"));
    }

    @Test
    void anUnreadablePayloadDoesNotStopTheRefsAndFailsItsOwnRead() throws SQLException {
        String reviewId = reviewId();
        plainRow(reviewId, "LLM", "AWpPTESTnotaciphertext", 1);
        plainRow(reviewId, "SUMMARY", "c-7", 1);
        plainRow(reviewId, "LLM@notes.md:12:NEW", "c-8", 1); // an inline ref on a file named like a payload key

        assertEquals("c-7", store.postedFor(reviewId, "abc").get("SUMMARY"));
        assertEquals("c-8", store.postedFor(reviewId, "abc").get("LLM@notes.md:12:NEW"));
        assertFalse(store.postedFor(reviewId, "abc").containsKey("LLM"));
        assertThrows(IllegalStateException.class, () -> store.payload(reviewId, "abc", "LLM"));
    }

    @Test
    void aPlainPayloadWrittenBeforeSealingStillReads() throws SQLException {
        String reviewId = reviewId();
        plainRow(reviewId, "harness:declined#2", "[]", 1);
        CommentIdempotencyStore.Claim.AlreadyPosted already = assertInstanceOf(
                CommentIdempotencyStore.Claim.AlreadyPosted.class,
                store.claim(reviewId, "abc", "harness:declined#2"));
        assertEquals("[]", already.postedRef());
        assertTrue(store.postedFor(reviewId, "abc").containsValue("[]"));
    }
}
