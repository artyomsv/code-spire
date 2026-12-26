package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.codespire.contract.event.RunWorkerStatus;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A list of partitions that cannot be one. The messaging library reads -1 as "no partition given". */
@QuarkusTest
class RunWorkerStatusPartitionsTest {

    private static final String TOPIC = "cs.run-worker-status";

    @Inject DataSource dataSource;
    @Inject RunWorkerStatusConsumer statuses;

    @BeforeEach
    @AfterEach
    void forgetTheWorkers() throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("DELETE FROM run_worker")) {
            ps.executeUpdate();
        }
    }

    private List<SlotCount.Worker> workers() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            return SlotRows.workers(c).all();
        }
    }

    private static byte[] status(String field) {
        return ("{\"workerId\":\"TEST-one\",\"arm\":\"DOCKER\",\"buildSlots\":2,\"sequence\":1,\"at\":\"1970-01-01T00:00:00Z\"" + field + "}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private void arrives(String field) {
        try (RunWorkerStatusDeserializer deserializer = new RunWorkerStatusDeserializer()) {
            statuses.keep(deserializer.deserialize(TOPIC, status(field)));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"[-1]", "[0,-1]", "[-2147483648]", "[1.5]", "[1.0]", "[1e0]", "[\"1\"]", "[true]", "[null]", "[[1]]",
        "[100000]", "[4294967296]", "[18446744073709551617]", "1", "\"1\"", "{}", "false"})
    void aStatusWithSuchAListIsDroppedAndTheNextOneIsKept(String partitions) throws SQLException {
        arrives(",\"partitions\":" + partitions);
        assertEquals(List.of(), workers());

        arrives(",\"partitions\":[0,99999]");
        assertEquals(List.of(0, 99_999), workers().getFirst().partitions());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ",\"partitions\":null"})
    void aWorkerThatNamesNoListIsAnOlderOne(String field) throws SQLException {
        arrives(field);

        assertNull(workers().getFirst().partitions());
    }

    /** The table keeps what the channel gives, so the check is not in the reading of the text only. */
    @Test
    void theNumbersAreLookedAtBeforeTheyAreKept() throws SQLException {
        for (Integer broken : Arrays.asList(-1, RunWorkerStatusConsumer.HIGHEST_PARTITION + 1)) {
            statuses.keep(new RunWorkerStatus("TEST-one", "DOCKER", 2, 1, Instant.EPOCH, List.of(broken), List.of(), false));
        }

        assertEquals(List.of(), workers());
    }
}
