package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/**
 * An open pull request the round limit holds (round-aware re-review slice 4, spec §6, V138): the bot opens no new
 * finding but a Blocker and posts Comments, so a person decides. Raised once per pull request, from the first hold
 * since the last reset. Not dismissable: Re-run as full review or a retarget clears it, and a merged or closed pull
 * request drops out.
 */
final class RoundLimitAttentionRows {

    static final String CODE = "REVIEW_ROUND_LIMIT";

    private RoundLimitAttentionRows() {
    }

    static void collect(Connection connection, List<AttentionView> rows) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT workspace, slug, pr_id, round_limit_raised_at
                  FROM review_status
                 WHERE round_limit_raised_at IS NOT NULL AND pr_state = 'OPEN' AND archived_at IS NULL
                 ORDER BY round_limit_raised_at DESC
                """); ResultSet results = statement.executeQuery()) {
            while (results.next()) {
                String workspace = results.getString("workspace");
                String slug = results.getString("slug");
                long pr = results.getLong("pr_id");
                String subject = workspace + "/" + slug + "#" + pr;
                rows.add(new AttentionView(CODE, AttentionView.Severity.WARNING, subject,
                        subject + " reached the round limit: the bot opens no new finding but a Blocker. Read the"
                                + " held-back findings in its last review, then merge, fix, or Re-run as full review.",
                        "/r/" + workspace + "/" + slug + "/" + pr)
                        .withSince(StoredTime.of(results, "round_limit_raised_at")));
            }
        }
    }
}
