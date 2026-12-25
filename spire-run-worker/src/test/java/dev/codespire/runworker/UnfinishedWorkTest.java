package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What a recovery takes up, and in which order (artyomsv/code-spire#679): a publication can take many minutes. */
@QuarkusTest
class UnfinishedWorkTest extends HeldBuildCase {

    /** More than a pass reads of one kind. */
    private static final int MANY = 21;

    /** Every living worker's builds are in that list too, and each of them is older. */
    @Test
    void manyBuildsDoNotHideAPublication() throws SQLException {
        RunCommand.ExecuteWorkRun left = leftWhilePublishing();
        for (int i = 0; i < MANY; i++) {
            oldBuild();
        }

        assertTrue(runs.unfinished().stream().anyMatch(held -> held.execution().runId().equals(left.runId())));
    }

    /** Neither its place in the list nor a result that waits for the end of the pass may hold the report up. */
    @Test
    void aDeadBuildIsReportedBeforeAPublicationIsWaitedFor() throws SQLException {
        RunCommand.ExecuteWorkRun left = leftWhilePublishing();
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '9 days' WHERE run_id=?", left.runId());
        RunCommand.ExecuteWorkRun dead = oldBuild();
        List<RunResult> reportedBefore = new ArrayList<>();
        fixture.runtime.duringPublication = () -> reportedBefore.addAll(fixture.reported);

        fixture.builds.recover();

        assertEquals(1, reportedBefore.stream().filter(result -> result instanceof RunResult.RunFailed
                && result.runId().equals(dead.runId())).count());
        assertInstanceOf(RunResult.RunFinished.class, rowOf(left).terminal());
    }

    /** As a worker leaves it that is gone. */
    private RunCommand.ExecuteWorkRun leftWhilePublishing() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        assertTrue(publications.claim(permitOf(held)));
        leases.preserve(held.runId());
        return held;
    }

    private RunCommand.ExecuteWorkRun oldBuild() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.command();
        assertTrue(runs.claim(build).isClaimed());
        runs.saveUnit(build.runId(), HeldBuildFixture.unit(build.runId()));
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '2 days' WHERE run_id=?", build.runId());
        return build;
    }
}
