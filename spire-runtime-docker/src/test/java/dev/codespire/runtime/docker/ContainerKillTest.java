package dev.codespire.runtime.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.NotFoundException;
import java.util.List;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A kill the daemon refuses, with no daemon: which refusals are said out loud, and which containers count as live. */
class ContainerKillTest {

    private static final String ID = "TEST-container";

    private final KillLog log = new KillLog();

    @BeforeEach
    void listen() {
        log.open();
    }

    @AfterEach
    void stopListening() {
        log.close();
    }

    private static void refusedKill(Predicate<String> isRunning) {
        new ContainerKill(id -> {
            throw new ConflictException("TEST refused");
        }, isRunning).quietly(ID);
    }

    private static boolean unreadable(String id) {
        throw new IllegalStateException("TEST daemon away");
    }

    private static boolean gone(String id) {
        throw new NotFoundException("TEST gone");
    }

    private void assertOneWarning() {
        assertEquals(1, log.said().size(), log.said().toString());
        assertTrue(log.said().getFirst().contains("may still be running"), log.said().toString());
    }

    @Test
    void aContainerThatStillRunsAfterARefusedKillIsNamed() {
        refusedKill(id -> true);

        assertOneWarning();
    }

    @Test
    void aContainerThatCannotBeInspectedAfterARefusedKillIsNamed() {
        refusedKill(ContainerKillTest::unreadable);

        assertOneWarning();
    }

    @Test
    void aContainerThatHasEndedOrIsGoneIsNotNamed() {
        refusedKill(id -> false);
        refusedKill(ContainerKillTest::gone);

        assertEquals(List.of(), log.said());
    }

    @ParameterizedTest
    @ValueSource(strings = {"agent", "publisher", "delivery-publisher", "verify", "store-upload"})
    void aRunningContainerThatACancelStopsIsLive(String role) {
        assertTrue(ContainerKill.isLiveAndStoppable(role, "running"));
        assertTrue(ContainerKill.isLiveAndStoppable(role, "paused"));
        assertFalse(ContainerKill.isLiveAndStoppable(role, "exited"));
        assertFalse(ContainerKill.isLiveAndStoppable(role, null));
    }

    /** A cancel leaves it, so counting it would repeat the watchdog's warning at every sweep. */
    @Test
    void aRunningContainerThatACancelSkipsIsNotLive() {
        assertFalse(ContainerKill.isLiveAndStoppable("init", "running"));
        assertFalse(ContainerKill.isLiveAndStoppable(null, "running"));
    }
}
