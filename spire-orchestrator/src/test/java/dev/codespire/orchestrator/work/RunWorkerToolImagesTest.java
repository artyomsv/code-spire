package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunWorkerStatus;
import dev.codespire.contract.event.ToolImages;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** How the run workers at work make the images of checks, from their statuses. */
@QuarkusTest
class RunWorkerToolImagesTest {

    @Inject
    DataSource dataSource;

    @Inject
    RunWorkerStatusConsumer statuses;

    @Inject
    RunWorkers workers;

    private long sequence;

    @BeforeEach
    @AfterEach
    void forgetTheWorkers() throws SQLException {
        execute("DELETE FROM run_worker");
    }

    private void execute(String sql) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.executeUpdate();
        }
    }

    private RunWorkerStatus status(int slots, boolean isStopped, ToolImages toolImages) {
        return new RunWorkerStatus("TEST-one", "TEST", slots, ++sequence, Instant.EPOCH, List.of(), List.of(), isStopped, null, toolImages);
    }

    @Test
    void eachWorkerAtWorkIsHeard() {
        statuses.keep(status(1, false, ToolImages.LOCAL));
        statuses.keep(new RunWorkerStatus("TEST-two", "TEST", 1, 1, Instant.EPOCH, List.of(), List.of(), false, null,
                ToolImages.REGISTRY_REQUIRED));

        assertEquals(Set.of(ToolImages.LOCAL, ToolImages.REGISTRY_REQUIRED), workers.toolImagesAtWork());
    }

    /** The newest status decides, also when it is from an older version. */
    @Test
    void anOlderWorkerCannotMakeAnImage() {
        statuses.keep(status(1, false, ToolImages.LOCAL));
        statuses.keep(status(1, false, null));

        assertEquals(Set.of(), workers.toolImagesAtWork());
    }

    @Test
    void aWorkerThatTakesNoBuildIsNotAtWork() throws SQLException {
        statuses.keep(status(0, false, ToolImages.LOCAL));
        assertEquals(Set.of(), workers.toolImagesAtWork(), "it has no slots");

        statuses.keep(status(1, true, ToolImages.LOCAL));
        assertEquals(Set.of(), workers.toolImagesAtWork(), "it stopped");

        statuses.keep(status(1, false, ToolImages.LOCAL));
        assertEquals(Set.of(ToolImages.LOCAL), workers.toolImagesAtWork());

        execute("UPDATE run_worker SET seen_at=now()-interval '2 minutes'");
        assertEquals(Set.of(), workers.toolImagesAtWork(), "it is silent");
    }
}
