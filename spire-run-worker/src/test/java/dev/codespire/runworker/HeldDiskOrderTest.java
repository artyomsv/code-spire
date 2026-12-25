package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A pass over the disks may end before the last one, so the order says which one waits again. */
@QuarkusTest
class HeldDiskOrderTest extends HeldObjectCase {
    private static final int PASSES = 20;

    private void triedAt(String build, String time) throws SQLException {
        execute("UPDATE runworker.work_run SET release_checked_at=" + time + " WHERE run_id=?", build);
    }

    @Test
    void aDiskThatWasNeverTriedIsTheFirst() throws SQLException {
        UUID store = knownStore();
        for (int build = 0; build < 4; build++) {
            triedAt(stored(store).runId(), "timestamp '1970-01-01'");
        }
        String untried = stored(store).runId();

        assertEquals(untried, ofThisTest(disks.owed()).getFirst());
    }

    /** The builds of one pass have the same time after it. In a fixed order the last one could wait for ever. */
    @Test
    void disksWithTheSameTimeChangeTheirPlaces() throws SQLException {
        UUID store = knownStore();
        for (int build = 0; build < 5; build++) {
            stored(store);
        }
        Set<List<String>> orders = new HashSet<>();
        for (int pass = 0; pass < PASSES; pass++) {
            for (String build : ids) {
                triedAt(build, "timestamp '1970-01-01'");
            }
            orders.add(ofThisTest(disks.owed()));
        }

        assertTrue(orders.size() > 1, "the same order in each pass");
    }
}
