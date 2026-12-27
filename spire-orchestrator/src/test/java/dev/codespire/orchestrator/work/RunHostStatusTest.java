package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.event.RunWorkerStatus;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The host that a run worker names in its status. */
@QuarkusTest
class RunHostStatusTest {

    @Inject DataSource dataSource;
    @Inject RunWorkerStatusConsumer statuses;

    @BeforeEach
    @AfterEach
    void forgetTheWorkers() throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("DELETE FROM run_worker")) {
            ps.executeUpdate();
        }
    }

    private void says(long sequence, String host) {
        statuses.keep(new RunWorkerStatus("TEST-one", "TEST", 2, sequence, Instant.EPOCH, List.of(), List.of(), false, host));
    }

    /** One entry for each worker; null for a worker without a host. */
    private List<String> hosts() throws SQLException {
        List<String> hosts = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("SELECT host FROM run_worker");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                hosts.add(rs.getString(1));
            }
        }
        return hosts;
    }

    @Test
    void theLastStatusNamesTheHost() throws SQLException {
        says(1, "test:TEST-a");
        assertEquals(List.of("test:TEST-a"), hosts());

        says(2, "test:TEST-b");
        assertEquals(List.of("test:TEST-b"), hosts());
    }

    @Test
    void anOlderWorkerNamesNone() throws SQLException {
        says(1, null);

        assertEquals(Arrays.asList((String) null), hosts());
    }

    /** The last one is an arm, which is a place of a build and no host. */
    @ParameterizedTest
    @ValueSource(strings = {"", " ", "test:", "test:TEST a", "test:TEST'a", "TEST:TEST-a", "test:TEST-a\nTEST", "test"})
    void aStatusWithABrokenHostIsDroppedAndTheNextOneIsKept(String broken) throws SQLException {
        says(1, broken);
        assertEquals(List.of(), hosts());

        says(2, "test:TEST-a");
        assertEquals(List.of("test:TEST-a"), hosts());
    }
}
