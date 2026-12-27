package dev.codespire.orchestrator.work;

import static dev.codespire.orchestrator.work.GuideDatabase.LOST;
import static dev.codespire.orchestrator.work.GuideDatabase.OTHER;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The statements that the documents give to an operator, read from the documents and run as {@code psql} does: one after the
 * other, and without the search path of the service. A trigger function that names its tables without a schema fails there
 * and nowhere else, so every other test passed while the guide did not work (artyomsv/code-spire#680).
 *
 * <p>{@link GuideLostHostIT} has the part for a host that is gone, and {@link GuideHiddenItemsIT} the one of docs/HISTORY.md.
 */
@QuarkusTest
class GuideStatementsIT {

    @Inject
    DataSource dataSource;

    private GuideText readme;
    private GuideDatabase guide;

    @BeforeEach
    void readsTheGuide() throws Exception {
        readme = GuideText.of("deploy/README.md");
        guide = new GuideDatabase(dataSource);
        guide.open();
    }

    @AfterEach
    void removesItsRows() throws SQLException {
        guide.close();
    }

    /** A block that is new must be run by a test here too. */
    @Test
    void everyWritingBlockOfTheGuideIsRunHereOrInGuideLostHostIT() throws Exception {
        List<String> lostHost = GuideLostHostIT.lostHost();
        List<String> writing = readme.blocks(LOST).stream()
                .filter(block -> GuideText.statements(block).stream().anyMatch(GuideDatabase::isWrite)).toList();
        assertEquals(List.of(hostNames().getFirst(), hostNames().get(2), lostHost.get(1), lostHost.get(3)), writing);
    }

    @Test
    void aHostGetsItsNewName() throws SQLException {
        String build = guide.build("renamed", LOST);
        guide.execute("UPDATE runworker.work_run SET published_on=?,given_back_on=? WHERE run_id=?", LOST, LOST, build);
        guide.check(build, LOST);
        guide.execute("INSERT INTO runworker.work_guest(host,run_id) VALUES (?,?)", LOST, build);

        assertEquals(List.of(1, 1, 1, 1, 1, 1, 1), guide.psql(hostNames().getFirst().replace("<old>", LOST).replace("<new>", OTHER)));

        assertEquals(OTHER, guide.text("SELECT held_host FROM factory_run WHERE run_id=?", build));
    }

    /** One of a worker of v0.6.1, of which only a volume is left. Any host closes one whose disk was dropped. */
    @Test
    void aBuildWithoutAHostIsListedAndGetsOne() throws SQLException {
        String unnamed = guide.build("unnamed", null);
        guide.execute("UPDATE runworker.work_run SET store_id=gen_random_uuid(),object_key='TEST-key',data_key='x',stored_at=now(),stored_bytes=1,"
                + "handoff_dropped_at=now() WHERE run_id=?", guide.build("dropped", null));
        guide.execute("UPDATE runworker.work_run SET unit_spec='x' WHERE run_id<>?", guide.build("without-a-unit", null));
        assertEquals(List.of(unnamed), guide.rows(hostNames().get(1)));
        String naming = hostNames().get(2).replace("<host>", LOST).replace("<run_id>", unnamed);
        assertEquals(List.of(1), guide.psql(naming));
        assertEquals(List.of(0), guide.psql(naming), "it has a host");
        assertEquals(LOST, guide.text("SELECT held_on FROM runworker.work_run WHERE run_id=?", unnamed));
    }

    /** The statements for a new name, the list of the builds without a host, and the one that gives such a build a host. */
    private List<String> hostNames() {
        return readme.part("### The name of the host", "### Several run workers").blocks(LOST);
    }
}
