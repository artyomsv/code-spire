package dev.codespire.runworker;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import javax.sql.DataSource;

/** One transaction around a change of a held build and what the change stands for in the runtime (artyomsv/code-spire#677). */
final class BuildTransaction {

    /** For each lock. Whoever has it uses the build, and the next pass asks again. */
    private static final Duration LOCK_WAIT = Duration.ofSeconds(1);

    /** PostgreSQL's code for a lock that was not free within {@code lock_timeout}. */
    private static final String LOCK_NOT_AVAILABLE = "55P03";

    private BuildTransaction() {
    }

    @FunctionalInterface
    interface Work {

        /** @return whether its changes stay */
        boolean run(Connection c) throws SQLException;
    }

    @FunctionalInterface
    interface Lock {
        void take(Connection c) throws SQLException;
    }

    /**
     * Commits when the work says so. In every other case, also when it throws, nothing of it stays.
     *
     * @return what the work said
     */
    static boolean committed(DataSource source, Work work) throws SQLException {
        try (Connection c = source.getConnection()) {
            c.setAutoCommit(false);
            boolean isDone = false;
            try {
                isDone = work.run(c);
            } finally {
                if (!isDone) {
                    c.rollback();
                }
            }
            if (isDone) {
                c.commit();
            }
            return isDone;
        }
    }

    /**
     * The same while this worker has the build's lock, so nobody can begin to use the build meanwhile.
     *
     * @return false also when somebody else has the lock
     */
    static boolean underTheLock(DataSource source, String heldRunId, Work work) throws SQLException {
        return under(source, c -> HeldBuildRows.lock(c, heldRunId), work);
    }

    /**
     * {@link #underTheLock} with other locks of the build, or with none. Each one is waited for a second. A row that somebody
     * else has locked counts too.
     */
    static boolean under(DataSource source, Lock lock, Work work) throws SQLException {
        try {
            return committed(source, c -> {
                HeldBuildRows.limitLockWaits(c, LOCK_WAIT);
                lock.take(c);
                return work.run(c);
            });
        } catch (SQLException failure) {
            if (LOCK_NOT_AVAILABLE.equals(failure.getSQLState())) {
                return false;
            }
            throw failure;
        }
    }
}
