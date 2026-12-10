package dev.codespire.orchestrator.repository;

/**
 * "Only Major and above block from round" (V134, round-aware re-review): the round of a pull request's review from
 * which only open findings at Major and above block approval. {@link #NEVER} keeps the repository's "Block approval
 * at" in every round.
 */
public final class MajorBlocksFromRound {

    /** Every repository's threshold unless it chooses another (the operator's decision, 2026-12-10). */
    public static final int DEFAULT = 3;

    /** Never raise the blocking level. */
    public static final int NEVER = 0;

    private MajorBlocksFromRound() {
    }

    /** The stored threshold of a repository; empty when the row is missing. A failed read throws. */
    static java.util.OptionalInt read(javax.sql.DataSource dataSource, java.util.UUID repositoryId) {
        try (java.sql.Connection connection = dataSource.getConnection();
             java.sql.PreparedStatement statement = connection.prepareStatement(
                     "SELECT major_blocks_from_round FROM repository WHERE id=?")) {
            statement.setObject(1, repositoryId);
            try (java.sql.ResultSet rows = statement.executeQuery()) {
                return rows.next() ? java.util.OptionalInt.of(rows.getInt(1)) : java.util.OptionalInt.empty();
            }
        } catch (java.sql.SQLException failure) {
            throw new IllegalStateException("Cannot read the round threshold of repository " + repositoryId, failure);
        }
    }

    /** The value as stored: null is {@link #DEFAULT}; 0 or 2 to 6 are themselves; anything else is refused. */
    public static int parse(Integer value) {
        if (value == null) {
            return DEFAULT;
        }
        if (value == NEVER || (value >= 2 && value <= 6)) {
            return value;
        }
        throw new IllegalArgumentException("Only Major and above block from round: choose 0 (never) or 2 to 6, not "
                + value);
    }
}
