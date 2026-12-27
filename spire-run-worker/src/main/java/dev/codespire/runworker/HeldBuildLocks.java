package dev.codespire.runworker;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** The database locks of one held build, in the order in which everybody takes them. */
final class HeldBuildLocks {

    private static final String SHARED = "SELECT pg_advisory_xact_lock_shared(hashtextextended(?, 0))";

    private static final String ALONE = "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))";

    private HeldBuildLocks() {
    }

    /**
     * For a claim that begins to use the build on this host, in the order in which it takes them: first the ones of the host,
     * and {@link HeldBuildRows#lock} last, or a user and a removal here could wait for each other. Users share those of the
     * host. Only a removal on this host has them alone.
     */
    static List<BuildTransaction.Lock> forUse(RunHost host, String heldRunId) {
        List<BuildTransaction.Lock> locks = new ArrayList<>();
        if (hasOwnRemovals(host)) {
            locks.addAll(onHost(SHARED, host, heldRunId));
        }
        locks.add(c -> HeldBuildRows.lock(c, heldRunId));
        return List.copyOf(locks);
    }

    /**
     * For a removal on this host, which holds them while the runtime works: that can take minutes, or for ever. So on an arm
     * whose hosts share their builds they keep out the users of this host only, and no other host waits for the runtime of
     * this one.
     */
    static List<BuildTransaction.Lock> forRemoval(RunHost host, String heldRunId) {
        return hasOwnRemovals(host) ? aloneOnHost(host, heldRunId) : List.of(c -> HeldBuildRows.lock(c, heldRunId));
    }

    static List<BuildTransaction.Lock> aloneOnHost(RunHost host, String heldRunId) {
        return onHost(ALONE, host, heldRunId);
    }

    /** Each lock is waited for as long as the transaction says. */
    static void take(Connection c, List<BuildTransaction.Lock> locks) throws SQLException {
        for (BuildTransaction.Lock lock : locks) {
            lock.take(c);
        }
    }

    /**
     * Takes all of them within one time. The database counts the wait for each lock from zero, so each one gets only what is
     * left. The last limit stays set for the rest of the transaction.
     */
    static void takeWithin(Connection c, List<BuildTransaction.Lock> locks, WaitLimit wait) throws SQLException {
        for (BuildTransaction.Lock lock : locks) {
            HeldBuildRows.limitLockWaits(c, wait.left());
            lock.take(c);
        }
    }

    /** Where each unit is known by its one host alone, one lock is enough. */
    private static boolean hasOwnRemovals(RunHost host) {
        return host.armOfDropped() != null;
    }

    /**
     * One build on one host: by the name of the host, and then by what its daemon calls itself. The second one is for two workers
     * that have two names on one daemon, and the first one also counts when only one of two could ask the daemon. Always in this
     * order. Without an answer of the daemon there is only the first one.
     */
    private static List<BuildTransaction.Lock> onHost(String lock, RunHost host, String heldRunId) {
        BuildTransaction.Lock name = c -> take(c, lock, "held-build-on:" + host.id() + " " + heldRunId);
        if (host.daemon() == null) {
            return List.of(name);
        }
        return List.of(name, c -> take(c, lock, "held-build-in:" + host.daemon() + " " + heldRunId));
    }

    private static void take(Connection c, String lock, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(lock)) {
            ps.setString(1, key);
            ps.executeQuery().close();
        }
    }
}
