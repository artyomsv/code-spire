package dev.codespire.contract.image;

import java.util.Objects;
import java.util.UUID;

/**
 * One image registry as it travels on a command of a run.
 *
 * @param connection an {@link ImageRegistryConnection} as JSON, encrypted for {@link #aadForRun}. It names the same id and
 *                   revision inside
 */
public record SealedImageRegistry(UUID id, long revision, String connection) {

    public SealedImageRegistry {
        Objects.requireNonNull(id, "id");
        if (revision < 1) {
            throw new IllegalArgumentException("an image registry's revision starts at 1");
        }
        if (connection == null || connection.isBlank()) {
            throw new IllegalArgumentException("an image registry needs its encrypted connection");
        }
    }

    /** The encrypted form of one run's command never opens on another run's. */
    public static String aadForRun(String runId) {
        return "run-registry:" + runId;
    }

    @Override
    public String toString() {
        return "SealedImageRegistry[id=" + id + ", revision=" + revision + ", connection=***]";
    }
}
