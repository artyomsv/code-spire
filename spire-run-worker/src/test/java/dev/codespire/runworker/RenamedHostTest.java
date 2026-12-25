package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Host A has a new name, and nobody ran the statements that its log gives. Its daemon has the builds of the old name. */
@QuarkusTest
class RenamedHostTest extends HeldElsewhereCase {

    private static final String NEW_NAME = "docker:TEST-new-name";

    private HostWorker renamed;

    @BeforeEach
    void getsANewName() {
        renamed = hostOn(fixture.runtime, "TEST-new-name");
    }

    /** The check of a stored build under the new name, which has ended and was removed. */
    private RunCommand.ExecuteWorkRun checkedUnderTheNewName() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(build);
        fixture.runtime.passes.add(check.attemptId());
        renamed.worker.check(check);
        assertEquals(List.of(NEW_NAME), hostsOfGuests(build.runId()));
        return build;
    }

    private void removeGuests() {
        new GuestUnits(renamed.worker.builds, renamed.arm).remove();
    }

    /** Its store may have no good copy, and only the drop of a disk looks for that. */
    @Test
    void aBuildThatIsOnThisDiskStaysWhateverNameItHas() throws SQLException {
        RunCommand.ExecuteWorkRun build = checkedUnderTheNewName();

        renamed.worker.builds.recover();
        assertEquals(0, removalsOn(renamed));
        assertEquals(List.of(NEW_NAME), hostsOfGuests(build.runId()));

        fixture.runtime.isCheckpointHere = false;
        removeGuests();
        assertEquals(1, removalsOn(renamed), "without the disk it is a guest");
        assertEquals(List.of(), hostsOfGuests(build.runId()));
    }

    @Test
    void aDaemonThatDoesNotSayWhetherTheDiskIsHereKeepsTheGuest() throws SQLException {
        RunCommand.ExecuteWorkRun build = checkedUnderTheNewName();
        fixture.runtime.checkpointFails = true;

        removeGuests();

        assertEquals(0, removalsOn(renamed));
        assertEquals(List.of(NEW_NAME), hostsOfGuests(build.runId()));
    }

    /** Its publisher can be here, and what it did is read from it once the statements were run. */
    @Test
    void aPublicationUnderTheOldNameKeepsTheGuest() throws SQLException {
        RunCommand.ExecuteWorkRun build = checkedUnderTheNewName();
        isDropped(build.runId());
        assertTrue(a.stores.publications.claim(permitOf(build)));

        removeGuests();
        assertEquals(0, removalsOn(renamed));

        runs.terminal(superseded(build));
        removeGuests();
        assertEquals(1, removalsOn(renamed));
    }

    /** A worker with the old name may still be at work beside this one. */
    @Test
    void aCheckOfALivingWorkerWithTheOldNameKeepsTheGuest() throws SQLException {
        RunCommand.ExecuteWorkRun build = checkedUnderTheNewName();
        isDropped(build.runId());
        assertTrue(a.stores.verifies.claim(HeldBuildFixture.checkOf(build)).isClaimed());

        removeGuests();
        assertEquals(0, removalsOn(renamed));

        execute("UPDATE runworker.work_verify SET owner_seen_at=now()-interval '2 days' WHERE run_id=?", build.runId());
        removeGuests();
        assertEquals(1, removalsOn(renamed), "a check that nobody runs any more does not keep it for ever");
    }

    /** No other worker has the disk, so a permit that this one leaves alone stops the item. */
    @Test
    void aBuildOfTheOldNameIsStillPublished() throws SQLException {
        storeOf(renamed).answer = StoreAnswer.MISSING;
        for (RunCommand.ExecuteWorkRun build : List.of(fixture.waiting(), stored())) {
            renamed.worker.builds.publish(permitOf(build));

            assertInstanceOf(RunResult.RunFinished.class, rowOf(build).terminal());
        }
        assertEquals(List.of(), givenBackBy(renamed));
    }

    @Test
    void aBuildOfTheOldNameIsStillCheckedAndContinued() throws SQLException {
        storeOf(renamed).answer = StoreAnswer.MISSING;
        for (RunCommand.ExecuteWorkRun build : List.of(fixture.waiting(), stored())) {
            RunCommand.VerifyWork check = HeldBuildFixture.checkOf(build);
            fixture.runtime.passes.add(check.attemptId());
            renamed.gets(check);
            assertTrue(renamed.worker.checked.containsKey(check.attemptId()));

            RunCommand.ExecuteWorkRun retry = fixture.retryOf(build);
            renamed.gets(retry);
            assertEquals("ready", rowOf(retry).state());
        }
        assertEquals(List.of(), givenBackBy(renamed));
    }

    private static RunResult isAt(String place, RunCommand.ExecuteWorkRun build) {
        return new RunWorkHeldElsewhere(build.runId(), build.work().buildAttemptId(), build.runId(), place, null);
    }

    /** What this worker said of one build; the table can have rows of other cases. */
    private List<RunResult> saidOf(RunCommand.ExecuteWorkRun build) {
        return givenBackBy(renamed).stream().filter(said -> said.runId().equals(build.runId())).toList();
    }

    private RunCommand.ExecuteWorkRun reported(RunCommand.ExecuteWorkRun build) throws SQLException {
        execute("UPDATE runworker.work_run SET ready_sent_at=now() WHERE run_id=?", build.runId());
        return build;
    }

    /** The orchestrator looks for a worker with the old name, and would give no permit for ever. */
    @Test
    void itSaysThatTheBuildsOfTheOldNameAreHere() throws SQLException {
        RunCommand.ExecuteWorkRun build = reported(fixture.waiting());

        renamed.places.sweep();
        b.places.sweep();
        renamed.places.sweep();

        assertEquals(List.of(isAt(NEW_NAME, build), isAt(NEW_NAME, build)), saidOf(build),
                "at each sweep: another host reads the old name in the row and can say it again");
        assertEquals(List.of(), givenBackBy(b).stream().filter(said -> said.runId().equals(build.runId())).toList(),
                "the build is not on its disk");
        assertEquals("ready", rowOf(build).state());
    }

    /** The orchestrator would send the build again: it does not know yet that it ended. */
    @Test
    void aBuildWhoseEndIsNotSentIsNotNamed() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        execute("UPDATE runworker.work_run SET ready_sent_at=NULL WHERE run_id=?", build.runId());

        renamed.places.sweep();

        assertEquals(List.of(), saidOf(build));
    }

    /** A publisher of a stored build can be here without its disk. With the disk, this host reads it whatever the store has. */
    @Test
    void aStoredBuildOnThisDiskIsNamedAndAGuestIsNot() throws SQLException {
        RunCommand.ExecuteWorkRun build = reported(stored());
        fixture.runtime.isCheckpointHere = false;

        renamed.places.sweep();
        assertEquals(List.of(), saidOf(build));

        fixture.runtime.isCheckpointHere = true;
        renamed.places.sweep();
        assertEquals(List.of(isAt(NEW_NAME, build)), saidOf(build));
    }

    @Test
    void aDaemonThatDoesNotAnswerNamesNothing() throws SQLException {
        RunCommand.ExecuteWorkRun build = reported(fixture.waiting());
        fixture.runtime.listFails = true;

        renamed.places.sweep();
        assertEquals(List.of(), saidOf(build));

        fixture.runtime.listFails = false;
        renamed.places.sweep();
        assertEquals(List.of(isAt(NEW_NAME, build)), saidOf(build));
    }

    /** Else the command is dead-lettered, and its check never gets an answer. */
    @Test
    void aDaemonThatDoesNotSayWhetherTheBuildIsHereGivesItBack() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(build);
        fixture.runtime.listFails = true;

        RunDispatcherTest.Delivery delivery = renamed.gets(check);

        assertEquals(List.of(answerTo(check, build, HOST_A)), renamed.worker.reported);
        assertTrue(delivery.acked);
        assertNull(delivery.nacked);
    }

    /** The warning is about the whole table. */
    private void onlyTheRowsOfThisCase() throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement rows = c.createStatement()) {
            rows.executeUpdate("DELETE FROM runworker.work_run");
        }
    }

    private String warning() {
        return LoggedText.of(HeldHosts.class, renamed.hosts::warnAboutAnotherName);
    }

    /**
     * After a check under the new name a build has a guest row under both. That row must not end the warning, and the
     * statements must run as they are, in one transaction.
     */
    @Test
    void theStatementsRunWhenABuildHasAGuestRowUnderBothNames() throws SQLException {
        onlyTheRowsOfThisCase();
        RunCommand.ExecuteWorkRun usedAgain = checkedUnderTheNewName();
        RunCommand.ExecuteWorkRun other = stored();
        for (RunCommand.ExecuteWorkRun build : List.of(usedAgain, other)) {
            execute("INSERT INTO runworker.work_guest(host,run_id) VALUES ('" + HOST_A + "',?)", build.runId());
        }

        String warned = warning();
        // The tables of the orchestrator are not in this database.
        assertTrue(warned.contains("UPDATE orchestrator.factory_run SET held_host='" + NEW_NAME + "' WHERE held_host='" + HOST_A + "';"), warned);
        List<String> statements = Pattern.compile("(?:UPDATE|INSERT INTO|DELETE FROM) runworker\\.[^;]+;").matcher(warned)
                .results().map(MatchResult::group).toList();
        assertFalse(statements.isEmpty());
        try (Connection c = dataSource.getConnection(); Statement all = c.createStatement()) {
            all.execute(String.join(" ", statements));
        }

        for (RunCommand.ExecuteWorkRun build : List.of(usedAgain, other)) {
            assertEquals(NEW_NAME, text("held_on", build.runId()));
            assertEquals(List.of(NEW_NAME), hostsOfGuests(build.runId()));
        }
        assertEquals("", warning());
    }

    /** Host B made no build, but it checked and published those of host A. */
    @Test
    void theWarningNamesAHostThatOnlyUsedBuilds() throws SQLException {
        onlyTheRowsOfThisCase();
        RunCommand.ExecuteWorkRun checked = fixture.waiting();
        RunCommand.ExecuteWorkRun published = fixture.waiting();
        assertFalse(warning().contains(HOST_B));

        assertTrue(b.stores.verifies.claim(HeldBuildFixture.checkOf(checked)).isClaimed());
        assertTrue(warning().contains("WHERE ran_on='" + HOST_B + "';"), "a check");
        execute("DELETE FROM runworker.work_verify WHERE run_id=?", checked.runId());
        assertFalse(warning().contains(HOST_B));

        assertTrue(b.stores.publications.claim(permitOf(published)));
        assertTrue(warning().contains("WHERE published_on='" + HOST_B + "';"), "a publication");
        runs.terminal(superseded(published));
        assertFalse(warning().contains(HOST_B));

        execute("INSERT INTO runworker.work_guest(host,run_id) VALUES ('" + HOST_B + "',?)", published.runId());
        assertTrue(warning().contains("WHERE host='" + HOST_B + "';"), "a guest row");
    }
}
