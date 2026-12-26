package dev.codespire.orchestrator.work;

import static dev.codespire.orchestrator.work.GuideDatabase.LOST;
import static dev.codespire.orchestrator.work.GuideDatabase.LOST_WORKER;
import static dev.codespire.orchestrator.work.GuideDatabase.OTHER;
import static dev.codespire.orchestrator.work.GuideDatabase.OTHER_WORKER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * deploy/README.md, "A host that will never come back" and "Back to one host": each statement is run as {@code psql} does
 * (artyomsv/code-spire#680).
 */
@QuarkusTest
class GuideLostHostIT {

    @Inject
    DataSource dataSource;

    private GuideDatabase guide;
    private String look;
    private String repair;
    private String list;
    private String end;

    @BeforeEach
    void readsTheGuide() throws Exception {
        List<String> blocks = lostHost();
        assertEquals(4, blocks.size(), "look, repair, list and end");
        look = blocks.get(0);
        repair = blocks.get(1);
        list = blocks.get(2);
        end = blocks.get(3);
        guide = new GuideDatabase(dataSource);
        guide.open();
    }

    @AfterEach
    void removesItsRows() throws SQLException {
        guide.close();
    }

    static List<String> lostHost() throws Exception {
        return GuideText.of("deploy/README.md").part("**A host that will never come back.**", "#### Back to one host").blocks(LOST);
    }

    @Test
    void theListHasEachRunThatNobodyHasAnyMore() throws SQLException {
        String held = guide.claimed("held", "running");
        guide.hold(held, LOST_WORKER);
        String silent = guide.claimed("silent", "running");
        guide.lease(silent, "11 minutes");
        // Its container was kept for a person, so its lease says nothing of a worker.
        String kept = guide.claimed("kept", "running");
        guide.lease(kept, "0 seconds");
        guide.execute("UPDATE runworker.run_lease SET preserved_at=now() WHERE run_id=?", kept);
        // A worker names no review and no reply in its status, and this one died before its lease.
        String reply = guide.claimed("reply", "queued");
        // The broker took the command, and its answer came too late.
        String uncertain = guide.claimed("uncertain", "dispatch_uncertain");

        assertEquals(List.of(held, kept, reply, silent, uncertain), listed());
    }

    @Test
    void theListLeavesOutEachRunThatSomebodyHasOrWillTake() throws SQLException {
        guide.lease(guide.claimed("at-work", "running"), "0 seconds");
        // The first worker died before the claim, and the second one has the run at work.
        String goesOn = guide.claimed("goes-on", "running");
        guide.hold(goesOn, LOST_WORKER);
        guide.lease(goesOn, "0 seconds");
        // Its lease has ended, and the worker still sends its result.
        guide.hold(guide.claimed("result-on-its-way", "running"), OTHER_WORKER);
        guide.claim(guide.run("just-taken", "running"), "0 seconds");
        guide.run("in-the-line", "queued");
        // A worker lists a command before it claims it. When it dies between the two, the broker gives the command to another one.
        guide.hold(guide.run("listed-and-not-claimed", "queued"), LOST_WORKER);
        guide.claim(guide.build("waits-for-a-person", OTHER), "20 minutes");

        assertEquals(List.of(), listed());
    }

    @Test
    void aRunOnTheListIsEndedOnce() throws SQLException {
        for (String status : List.of("queued", "running", "dispatch_uncertain")) {
            String dead = guide.claimed("dead-" + status, status);

            assertEquals(List.of(1), guide.psql(ending(dead)), status);
            assertEquals("failed SANDBOX_LOST", guide.text("SELECT status || ' ' || failure_cause FROM factory_run WHERE run_id=?", dead));
            assertEquals(List.of(0), guide.psql(ending(dead)), "it has ended");
        }
    }

    @Test
    void aRunThatIsNotOnTheListIsNotEnded() throws SQLException {
        String waiting = guide.run("in-the-line", "queued");
        String atWork = guide.claimed("at-work", "running");
        guide.lease(atWork, "0 seconds");

        assertEquals(List.of(0), guide.psql(ending(waiting)));
        assertEquals(List.of(0), guide.psql(ending(atWork)));
        assertEquals("queued", guide.text("SELECT status FROM factory_run WHERE run_id=?", waiting));
        assertEquals("running", guide.text("SELECT status FROM factory_run WHERE run_id=?", atWork));
    }

    @Test
    void nothingIsEndedWithoutTheList() throws SQLException {
        String dead = guide.claimed("dead", "running");
        SQLException refused = assertThrows(SQLException.class, () -> guide.psql(end.replace("<run>", dead)));
        assertTrue(refused.getMessage().contains("dead_run"), refused.getMessage());
    }

    @Test
    void theRepairTakesOnlyTheBuildsOfTheLostHost() throws SQLException {
        String onDisk = guide.build("on-disk", LOST);
        String stored = guide.build("stored", LOST);
        guide.execute("UPDATE runworker.work_run SET store_id=gen_random_uuid(),object_key='TEST-key',data_key='x',stored_at=now(),stored_bytes=1"
                + " WHERE run_id=?", stored);
        String ofTheOther = guide.build("other", OTHER);
        guide.execute("INSERT INTO runworker.work_guest(host,run_id) VALUES (?,?)", LOST, ofTheOther);
        guide.check(onDisk, LOST);
        guide.check(ofTheOther, OTHER);
        assertEquals(List.of(onDisk, stored), guide.rows(look).stream().sorted().toList());

        assertEquals(List.of(1, 1, 1, 1, 2), guide.psql(repair));
        assertEquals(List.of(stored), guide.rows(look));
        assertEquals("true false", guide.text("SELECT (handoff_dropped_at IS NOT NULL) || ' ' || (released_at IS NOT NULL)"
                + " FROM runworker.work_run WHERE run_id=?", stored));
        assertEquals("false false", guide.text("SELECT (handoff_dropped_at IS NOT NULL) || ' ' || (released_at IS NOT NULL)"
                + " FROM runworker.work_run WHERE run_id=?", ofTheOther));
        assertEquals(OTHER, guide.text("SELECT held_host FROM factory_run WHERE run_id=?", ofTheOther));
        assertEquals(OTHER, guide.text("SELECT string_agg(ran_on,' ') FROM runworker.work_verify WHERE cleaned_at IS NULL"), "a use that is still open");
    }

    @Test
    void aHostThatWasAliveIsNotRepaired() throws SQLException {
        guide.build("on-disk", LOST);
        guide.execute("UPDATE runworker.run_host SET seen_at=now()-interval '119 minutes' WHERE host=?", LOST);

        SQLException refused = assertThrows(SQLException.class, () -> guide.psql(repair));

        assertTrue(refused.getMessage().contains("alive in the last two hours"), refused.getMessage());
        assertEquals("0", guide.text("SELECT count(*) FROM runworker.work_run WHERE released_at IS NOT NULL"));
    }

    @Test
    void theWayBackAsksForTheGuestsOfThatHostOnly() throws Exception {
        List<String> blocks = GuideText.of("deploy/README.md")
                .part("#### Back to one host", "#### A broker, a database or an identity provider of your own").blocks(LOST);
        assertEquals(1, blocks.size(), "the question for the guests");
        String guest = guide.build("guest", OTHER);
        guide.execute("INSERT INTO runworker.work_guest(host,run_id) VALUES (?,?)", LOST, guest);

        assertEquals(List.of(guest), guide.rows(blocks.getFirst().replace("<second>", LOST)));
        assertEquals(List.of(), guide.rows(blocks.getFirst().replace("<second>", OTHER)));
    }

    /** Only the runs of this test: other tests leave some behind. */
    private List<String> listed() throws SQLException {
        return guide.rows(list).stream().filter(run -> run.startsWith("TEST-guide-")).sorted().toList();
    }

    /** Both blocks in one session, as the guide says. */
    private String ending(String run) {
        return list + "\n" + end.replace("<run>", run);
    }
}
