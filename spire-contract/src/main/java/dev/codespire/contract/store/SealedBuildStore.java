package dev.codespire.contract.store;

import java.util.Objects;
import java.util.UUID;

/**
 * One build store as it travels: on a command of a run, and in {@link BuildStoresCurrent}.
 *
 * @param connection a {@link BuildStoreConnection} as JSON, encrypted for the place it is in: {@link #aadForRun} on a
 *                   command, {@link #aadForList} in the list. It names the same id and revision inside
 */
public record SealedBuildStore(UUID id, long revision, String connection) {

    public SealedBuildStore {
        Objects.requireNonNull(id, "id");
        if (revision < 1) {
            throw new IllegalArgumentException("a build store's revision starts at 1");
        }
        if (connection == null || connection.isBlank()) {
            throw new IllegalArgumentException("a build store needs its encrypted connection");
        }
    }

    /** On a command: the encrypted form of one run's command never opens on another run's. */
    public static String aadForRun(String runId) {
        return "run-store:" + runId;
    }

    /** In the list of all stores. */
    public static String aadForList(UUID storeId) {
        return "build-store:" + storeId;
    }

    @Override
    public String toString() {
        return "SealedBuildStore[id=" + id + ", revision=" + revision + ", connection=***]";
    }
}
