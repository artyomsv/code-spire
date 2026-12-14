package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.orchestrator.review.checks.ChecksReader;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;

/**
 * A review waiting for its checks whose last read of them failed (review waits for CI, V121): the reviewer account's
 * token lacks "Checks: read" or "Commit statuses: read", or the forge had a fault. Raised on the first failed read, so the operator is
 * not left with a review that waits 60 minutes and then never approves. Not dismissable: the next read that answers,
 * or the wait ending, clears it.
 */
final class ChecksUnreadableAttentionRows {

    static final String CODE = "REVIEW_CHECKS_UNREADABLE";

    /** The forge's answer to a token it does not accept at all. */
    private static final String NOT_ACCEPTED = "HTTP 401";
    /** The forge's answers to a token that may not read the checks. */
    private static final Set<String> REFUSED = Set.of("HTTP 403", "HTTP 404");

    private ChecksUnreadableAttentionRows() {
    }

    /** What to do about {@code failure}: a fault passes by itself, and a token that works is left alone. */
    static String adviceFor(String failure) {
        if (ChecksReader.NO_READER.equals(failure)) {
            return "Select an enabled Reviewer account under Settings → Repositories.";
        }
        if (NOT_ACCEPTED.equals(failure)) {
            return "The forge did not accept the reviewer account's token. Replace it under Settings → Accounts.";
        }
        return REFUSED.contains(failure)
                ? "Give the reviewer account Checks: read and Commit statuses: read."
                : "This looks like a fault at the forge, not a missing permission. The checks are read again every 5 minutes.";
    }

    static void collect(Connection connection, List<AttentionView> rows) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT s.workspace, s.slug, s.pr_id, w.read_failure, s.updated_at
                  FROM review_checks_wait w JOIN review_status s ON s.review_id = w.review_id
                 WHERE w.read_failure IS NOT NULL AND w.state = 'waiting' AND s.archived_at IS NULL
                 ORDER BY s.updated_at DESC
                """); ResultSet results = statement.executeQuery()) {
            while (results.next()) {
                String workspace = results.getString("workspace");
                String slug = results.getString("slug");
                long pr = results.getLong("pr_id");
                String failure = results.getString("read_failure");
                rows.add(new AttentionView(CODE, AttentionView.Severity.WARNING, workspace + "/" + slug + "#" + pr,
                        "Checks on " + workspace + "/" + slug + " could not be read (" + failure
                                + "): the review waits and will not approve. " + adviceFor(failure), "/r/" + workspace + "/" + slug + "/" + pr)
                        .withSince(StoredTime.of(results, "updated_at")));
            }
        }
    }
}
