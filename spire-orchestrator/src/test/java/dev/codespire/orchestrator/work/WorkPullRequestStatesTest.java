package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.orchestrator.work.WorkPullRequestStates.Read;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/** A database that fails must not stop the watch, and its message must not reach the log. */
class WorkPullRequestStatesTest {
    private static final String ROW = "Failing row contains (TEST-private-branch)";
    private final Logger logger = Logger.getLogger(WorkPullRequestStates.class.getName());
    private final List<LogRecord> logged = new ArrayList<>();
    private final WorkPullRequestStates states = new WorkPullRequestStates();
    private int asked;
    private final Handler handler = new Handler() {
        @Override public void publish(LogRecord record) { logged.add(record); }
        @Override public void flush() { }
        @Override public void close() { }
    };

    @BeforeEach
    void failingDatabase() {
        logger.addHandler(handler);
        states.dataSource = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{DataSource.class}, (proxy, method, arguments) -> {
            asked++;
            throw new SQLException(ROW);
        });
    }

    @AfterEach
    void removeHandler() {
        logger.removeHandler(handler);
    }

    private static Read read(Instant began) {
        return new Read(901, new LandState("open", false, null, null, "a".repeat(40), "TEST-private-branch", "main", "b".repeat(40), true,
                "clean", null, null), began);
    }

    private void onlyTheKindOfFailureIsLogged() {
        assertEquals(1, logged.size());
        for (Throwable shown = logged.getFirst().getThrown(); shown != null; shown = shown.getCause())
            assertFalse(shown.getMessage().contains("TEST-private-branch"), shown.getMessage());
    }

    @Test
    void aClockThatFailsGivesNoTimeAndThenNothingIsStored() {
        assertNull(states.now());
        onlyTheKindOfFailureIsLogged();
        states.record("TEST-item", read(null));
        assertEquals(1, asked, "without a time, no read is stored");
    }

    @Test
    void aFailedStoreIsLoggedWithoutTheRow() {
        states.record("TEST-item", read(Instant.EPOCH));
        onlyTheKindOfFailureIsLogged();
    }
}
