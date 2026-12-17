package dev.codespire.orchestrator.repository;

import dev.codespire.contract.review.ReviewRound;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * A repository's severity ladder, read in one go so its three settings never come from different saves.
 *
 * @param majorBlocksFrom "Only Major and above block from round" (V134)
 * @param blockersFrom    "Only Blockers block from round" (V146)
 * @param documentsBlock  "Documents can block approval" (V146)
 */
public record SeverityLadder(int majorBlocksFrom, int blockersFrom, boolean documentsBlock) {

    /** The columns {@link #of} reads, in its order. */
    public static final String COLUMNS = "major_blocks_from_round, blockers_from_round, documents_may_block";

    /** Round {@code number} of a pull request in this repository. */
    public ReviewRound round(int number) {
        return new ReviewRound(number, majorBlocksFrom, blockersFrom, documentsBlock);
    }

    /** The ladder in the three {@link #COLUMNS} from column {@code first} on. */
    public static SeverityLadder of(ResultSet rows, int first) throws SQLException {
        return new SeverityLadder(rows.getInt(first), rows.getInt(first + 1), rows.getBoolean(first + 2));
    }

    /** A repository's stored ladder; empty when the row is missing. A failed read throws. */
    static Optional<SeverityLadder> read(DataSource dataSource, UUID repositoryId) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT " + COLUMNS + " FROM repository WHERE id=?")) {
            statement.setObject(1, repositoryId);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? Optional.of(of(rows, 1)) : Optional.empty();
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot read the severity ladder of repository " + repositoryId, failure);
        }
    }
}
