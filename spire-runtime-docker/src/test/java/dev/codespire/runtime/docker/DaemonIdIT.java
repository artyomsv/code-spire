package dev.codespire.runtime.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;
import org.junit.jupiter.api.Test;

/** A real daemon is asked for its id. It starts no container. */
class DaemonIdIT {

    private final DockerRunRuntime runtime = new DockerRunRuntime();

    /** The rows of the builds name this id, so it must be the daemon's own, and the same one each time. */
    @Test
    void theDaemonNamesItself() {
        Optional<String> id = runtime.daemonId();

        assertEquals(Optional.of(runtime.client().infoCmd().exec().getId()), id);
        assertEquals(id, runtime.daemonId());
    }
}
