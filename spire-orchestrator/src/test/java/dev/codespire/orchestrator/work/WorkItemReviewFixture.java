package dev.codespire.orchestrator.work;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.readmodel.DeferredFindings;
import dev.codespire.orchestrator.readmodel.PullRequestFindings;
import dev.codespire.orchestrator.readmodel.ReviewThreadView;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;

/** What the tests of an item's review share (artyomsv/code-spire#624): a review that asks for changes, and its threads. */
abstract class WorkItemReviewFixture extends WorkReviewFixFixture {

    static final String PULL = "https://forge.example.test/TEST-pull/901";
    static final String BLOCKER_TEXT = "TEST blocker\nTEST second line";

    @Inject WorkItemReviewResource reviewOfItem;
    @Inject ReviewThreadView threads;
    @Inject DeferredFindings deferred;

    static Finding at(int line, Severity severity, String message) {
        return new Finding("TEST-file", new LineRange(line, line), severity, message, null);
    }

    void postedAsThread(String threadRef, int line) {
        threads.markFindingThread(review, new ThreadRef(threadRef), "TEST-file", line);
    }

    /** The review's round is the count of these rows in its stream. */
    void postedRound(long number) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "INSERT INTO event_log (event_id, stream_id, sequence, event_type, payload, occurred_at)"
                        + " VALUES (?, ?, ?, 'ReviewCompleted', ?, now())")) {
            ps.setObject(1, UUID.randomUUID());
            ps.setString(2, review);
            ps.setLong(3, 9000 + number);
            ps.setBytes(4, "{}".getBytes(StandardCharsets.UTF_8));
            ps.executeUpdate();
        }
    }

    PullRequestFindings.Summary summary(String id) {
        return reviewOfItem.get(id).review();
    }

    /** A review that asks for changes: a minor finding on line 3 and a blocker on line 9, each in its own thread. */
    String reviewedOnce() throws Exception {
        String id = delivered(61);
        reviewedAt(id, HEAD, at(3, Severity.MINOR, "TEST lesser"), at(9, Severity.BLOCKER, BLOCKER_TEXT));
        postedAsThread("9001", 3);
        postedAsThread("9002", 9);
        postedRound(1);
        reviews.recordPostedVerdict(review, HEAD, ReviewVerdict.REQUEST_CHANGES, "TEST-review-ref", PULL + "#TEST-review");
        return id;
    }

    @Override
    @AfterEach
    void cleanWork() throws Exception {
        if (review != null) {
            execute("DELETE FROM event_log WHERE stream_id=?", review);
            execute("DELETE FROM review_thread WHERE review_id=?", review);
            execute("DELETE FROM review_deferred_finding WHERE review_id=?", review);
        }
        super.cleanWork();
    }
}
