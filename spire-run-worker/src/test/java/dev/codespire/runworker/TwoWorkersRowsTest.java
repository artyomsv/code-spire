package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Which rows a worker may still change: not one that has ended, and not one that is another worker's or nobody's. */
@QuarkusTest
class TwoWorkersRowsTest extends TwoWorkersCase {
    private RunCommand.VerifyWork check;

    @BeforeEach
    void aCheckOfTheFirstWorker() {
        check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        assertTrue(verifies.isMine(check.attemptId()), "it names its owner");
    }

    private boolean finishes() {
        return verifies.finish(new RunVerification.RunWorkVerified(check.runId(), check.work(), VerifyOutcomes.refused(check)));
    }

    /** Its result is stored and may be sent already. */
    @Test
    void anEndedCheckIsNotEndedAgain() {
        assertTrue(finishes());
        assertFalse(verifies.isMine(check.attemptId()));
        assertFalse(finishes(), "the first result stands");

        ownerIsDead(check.runId());

        assertFalse(lists(other.verifies, check));
        assertFalse(other.verifies.takeOver(check.attemptId()));
    }

    /** Its last owner is stopping, and its heartbeat may still go on for a while. */
    @Test
    void aCheckThatWasGivenUpIsNotKeptAlive() {
        verifies.giveUp(check.attemptId());

        leases.heartbeat();

        assertFalse(verifies.isMine(check.attemptId()));
        assertTrue(lists(other.verifies, check));
    }

    /** Else the rows of a dead worker would stay alive for as long as any other one lives. */
    @Test
    void aHeartbeatIsForTheOwnRowsOnly() throws SQLException {
        assertTrue(leases.take(check.runId()));
        ownerIsDead(check.runId());
        change("UPDATE runworker.run_lease SET heartbeat_at=now()-interval '2 days' WHERE run_id=?", check.runId());

        other.leases.heartbeat();

        assertTrue(isOld("work_verify", "owner_seen_at"));
        assertTrue(isOld("run_lease", "heartbeat_at"));
    }

    /** The table keeps every check, so each heartbeat would write more rows than the last one. */
    @Test
    void aHeartbeatDoesNotWriteAnEndedCheck() throws SQLException {
        assertTrue(finishes());
        ownerIsDead(check.runId());

        leases.heartbeat();

        assertTrue(isOld("work_verify", "owner_seen_at"));
    }

    private boolean isOld(String table, String column) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker." + table + " WHERE run_id=? AND " + column + " < now() - interval '1 day'")) {
            ps.setString(1, check.runId());
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        }
    }
}
